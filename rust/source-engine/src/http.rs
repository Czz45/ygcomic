//! 网络层 —— 可插拔 HttpFetcher。默认用 ureq 阻塞实现。

use encoding_rs::{GBK, UTF_8};

/// 单个响应最大读取字节数（8MB）。防止恶意/异常书源返回超大响应撑爆 native 内存，
/// 这类 OOM 在 Android JNI 层不可 catch，表现为"检测跑到一半闪退"。超限直接当失败处理。
const MAX_RESPONSE_BYTES: u64 = 8 * 1024 * 1024;

/// 带上限地读取响应体，返回 None 表示超限（调用方当网络错误处理）。
fn read_limited<R: std::io::Read>(reader: R) -> std::io::Result<Option<Vec<u8>>> {
    use std::io::Read;
    let mut buf = Vec::new();
    let n = reader.take(MAX_RESPONSE_BYTES + 1).read_to_end(&mut buf)?;
    if n as u64 > MAX_RESPONSE_BYTES {
        Ok(None)
    } else {
        Ok(Some(buf))
    }
}

/// 抽象网络接口，便于测试 mock 与将来换实现
pub trait Fetcher {
    /// GET 一个 URL，返回解码后的文本。charset 为空时自动探测。
    fn get(&self, url: &str, header_json: &str, charset: &str) -> Result<String, String>;

    /// 同 get，但额外返回重定向后的最终 URL（legado 用 res.url 作封面相对路径的 base）。
    /// 默认退化为 (get 结果, 原 url)，保证只实现 get 的 mock 不受影响。
    fn get_with_base(&self, url: &str, header_json: &str, charset: &str) -> Result<(String, String), String> {
        let text = self.get(url, header_json, charset)?;
        Ok((text, url.to_string()))
    }

    /// 按 method 发起请求（GET/POST）。默认退化为 GET，
    /// 保证只实现了 get 的 mock / rule.rs 里的 @js fetchText 不受影响。
    fn request(
        &self,
        url: &str,
        header_json: &str,
        method: &str,
        body: &str,
        charset: &str,
    ) -> Result<String, String> {
        let _ = (method, body);
        self.get(url, header_json, charset)
    }

    /// 同 request，但额外返回重定向后的最终 URL（详情/搜索/目录相对路径拼接的 base）。
    fn request_with_base(
        &self,
        url: &str,
        header_json: &str,
        method: &str,
        body: &str,
        charset: &str,
    ) -> Result<(String, String), String> {
        if method.trim().is_empty() || method.trim().eq_ignore_ascii_case("get") {
            if body.trim().is_empty() {
                return self.get_with_base(url, header_json, charset);
            }
        }
        let text = self.request(url, header_json, method, body, charset)?;
        Ok((text, url.to_string()))
    }
}

pub struct UreqFetcher {
    pub timeout_secs: u64,
    /// 仅用于开发机原生测试：显式代理地址（如 127.0.0.1:17891）。
    /// 生产（Android JNI）从不设置，保持直连，零影响。
    pub proxy: Option<String>,
}

impl Default for UreqFetcher {
    fn default() -> Self {
        // 电脑上的书源探针走本机代理：api::search/detail/toc 内部用的是 default fetcher，
        // 之前它们不认 YG_PROXY，外网源在 PC 上必 DNS/连接失败。Android 端没有这个环境变量，不受影响。
        let proxy = std::env::var("YG_PROXY").ok().filter(|p| !p.trim().is_empty());
        let timeout_secs = std::env::var("YG_TIMEOUT_SECS")
            .ok()
            .and_then(|s| s.parse::<u64>().ok())
            .filter(|&t| t > 0)
            .unwrap_or(20);
        Self { timeout_secs, proxy }
    }
}

impl UreqFetcher {
    /// 构造一个走指定 HTTP 代理的 fetcher，仅用于 Windows 原生逐源测试。
    pub fn with_proxy(proxy: &str) -> Self {
        Self { timeout_secs: 20, proxy: Some(proxy.to_string()) }
    }

    /// 构造带超时/代理/UA 的 ureq Agent（GET/POST 共用）
    fn agent(&self) -> ureq::Agent {
        let mut builder = ureq::AgentBuilder::new()
            .timeout(std::time::Duration::from_secs(self.timeout_secs))
            // 只信任代码里显式配置的 header，忽略环境变量代理（避免 HTTP_PROXY 把本地/私有地址也劫持）
            .try_proxy_from_env(false)
            .user_agent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36");
        if let Some(p) = &self.proxy {
            let proxy_url = if p.contains("://") { p.clone() } else { format!("http://{}", p) };
            if let Ok(px) = ureq::Proxy::new(&proxy_url) {
                builder = builder.proxy(px);
            }
        }
        builder.build()
    }
}

/// 把 header JSON 的键值塞进请求（ureq 的 get/post 都返回同一个 Request 类型）
fn set_headers(mut req: ureq::Request, header_json: &str) -> ureq::Request {
    // P0⑤: 默认浏览器首部（过 Cloudflare/WAF 的 Accept 校验，对齐 legado/hadc188）。
    // 先设默认，再让书源 header_json 覆盖同名头——ureq 的 header 大小写不敏感，set 会替换。
    req = req
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
        .set("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        .set("Upgrade-Insecure-Requests", "1");
    if !header_json.trim().is_empty() {
        if let Ok(serde_json::Value::Object(m)) = serde_json::from_str(header_json) {
            for (k, v) in m {
                // 书源里手写 `Connection: Close` 的不少（酷我就写了）。ureq 复用连接池时
                // 带着 Close 去读大响应，服务端会提前断开，报 "response body closed before all
                // bytes were read"（1575 章的目录 JSON 直接读半截）。这类连接级头一律用库的默认策略。
                let key = k.to_ascii_lowercase();
                if key == "connection" || key == "accept-encoding" || key == "content-length" {
                    continue;
                }
                let val = match &v {
                    serde_json::Value::String(s) => s.clone(),
                    serde_json::Value::Null => continue,
                    other => other.to_string(),
                };
                req = req.set(&k, &val);
            }
        }
    }
    req
}

/// 读取响应字节并按 charset 解码：优先显式 charset，再探测 GBK，UTF-8 失败回退 GBK
fn decode_bytes(buf: &[u8], charset: &str) -> String {
    let cs = charset.to_lowercase();
    if cs.contains("gbk") || cs.contains("gb2312") || cs.contains("gb18030") {
        let (cow, _, _) = GBK.decode(buf);
        cow.into_owned()
    } else if detect_gbk(buf) {
        let (cow, _, _) = GBK.decode(buf);
        cow.into_owned()
    } else {
        match UTF_8.decode(buf) {
            (cow, _, had_errors) => {
                if had_errors {
                    let (g, _, _) = GBK.decode(buf);
                    g.into_owned()
                } else {
                    cow.into_owned()
                }
            }
        }
    }
}

impl Fetcher for UreqFetcher {
    fn get(&self, url: &str, header_json: &str, charset: &str) -> Result<String, String> {
        self.get_with_base(url, header_json, charset).map(|(t, _)| t)
    }

    fn get_with_base(&self, url: &str, header_json: &str, charset: &str) -> Result<(String, String), String> {
        let mut last = String::new();
        for attempt in 0..2 {
            let agent = self.agent();
            let req = set_headers(agent.get(url), header_json);
            match req.call() {
                Ok(resp) => {
                    let final_url = resp.get_url().to_string();
                    match read_limited(resp.into_reader()) {
                        Ok(Some(buf)) => return Ok((decode_bytes(&buf, charset), final_url)),
                        Ok(None) => {
                            return Err(format!("response too large (>{} bytes)", MAX_RESPONSE_BYTES))
                        }
                        Err(e) => last = format!("read error: {e}"),
                    }
                }
                Err(e) => return Err(format!("http error: {e}")),
            }
            // 大响应读到一半被服务端掐断（酷我目录就是），换条新连接再读一次
            if attempt == 0 {
                std::thread::sleep(std::time::Duration::from_millis(400));
            }
        }
        Err(last)
    }

    fn request(
        &self,
        url: &str,
        header_json: &str,
        method: &str,
        body: &str,
        charset: &str,
    ) -> Result<String, String> {
        self.request_with_base(url, header_json, method, body, charset)
            .map(|(t, _)| t)
    }

    fn request_with_base(
        &self,
        url: &str,
        header_json: &str,
        method: &str,
        body: &str,
        charset: &str,
    ) -> Result<(String, String), String> {
        let agent = self.agent();
        let m_upper = method.trim().to_ascii_uppercase();
        let is_get = m_upper.is_empty() || m_upper == "GET";
        let req = if m_upper == "POST" {
            agent.post(url)
        } else if is_get {
            agent.get(url)
        } else {
            agent.request(&m_upper, url)
        };
        let req = set_headers(req, header_json);
        let resp = if !is_get {
            req.send_string(body).map_err(|e| format!("http error: {e}"))?
        } else {
            req.call().map_err(|e| format!("http error: {e}"))?
        };
        let final_url = resp.get_url().to_string();
        let buf = read_limited(resp.into_reader())
            .map_err(|e| format!("read error: {e}"))?
            .ok_or_else(|| format!("response too large (>{} bytes)", MAX_RESPONSE_BYTES))?;
        Ok((decode_bytes(&buf, charset), final_url))
    }
}

/// 简单 GBK 探测：UTF-8 校验失败且含高位字节则判 GBK
fn detect_gbk(buf: &[u8]) -> bool {
    std::str::from_utf8(buf).is_err()
}

/// 相对路径 → 绝对 URL（保留尾部 `,{...}` 请求选项，不把选项 JSON 拼进路径里编码）
pub fn abs_url(base: &str, href: &str) -> String {
    let raw = href.trim();
    if raw.is_empty() {
        return String::new();
    }
    // 拆出 Legado 请求选项后缀（如 `/book/1,{"method":"POST"}`），只对 URL 部分做绝对化
    let (url_part, suffix) = match raw.find(",{") {
        Some(idx) if !raw[idx + 1..].trim_start_matches('{').trim().is_empty() => {
            (&raw[..idx], &raw[idx..])
        }
        _ => (raw, ""),
    };
    let mut fixed_buf = String::new();
    let mut href = url_part.trim();
    // Legado JS 常见拼接漏冒号（https//host/...、http:/host/...），原样 join 会被当成相对路径
    // 拼出 `https://basehttps//host/...` 的畸形地址。
    if let Some(rest) = href.strip_prefix("https//") {
        fixed_buf = format!("https://{rest}");
        href = fixed_buf.as_str();
    } else if let Some(rest) = href.strip_prefix("http//") {
        fixed_buf = format!("http://{rest}");
        href = fixed_buf.as_str();
    } else if href.starts_with("https:/") && !href.starts_with("https://") {
        fixed_buf = href.replacen("https:/", "https://", 1);
        href = fixed_buf.as_str();
    } else if href.starts_with("http:/") && !href.starts_with("http://") {
        fixed_buf = href.replacen("http:/", "http://", 1);
        href = fixed_buf.as_str();
    }
    let joined = if href.starts_with("http://") || href.starts_with("https://") || href.starts_with("data:") || href.starts_with("javascript:") {
        href.to_string()
    } else if let Ok(b) = url::Url::parse(base) {
        if let Ok(u) = b.join(href) {
            u.to_string()
        } else if href.starts_with("//") {
            format!("https:{href}")
        } else {
            b.to_string()
        }
    } else if href.starts_with("//") {
        format!("https:{href}")
    } else {
        href.to_string()
    };
    if suffix.is_empty() {
        joined
    } else {
        format!("{joined}{suffix}")
    }
}

/// 从书源 URL 模板里拆出请求选项 `,{"method":"post","body":"...","charset":"..."}`。
/// 返回 (去掉选项的 URL 模板, method, body, charset)。
/// legado 书源里单引号/双引号 JSON 都出现过，这里统一把单引号转双引号再解析。
/// body 里的 {{key}} 用 urlencode、{{page}} 用页码替换（URL 部分仍交给 build_url 处理）。
pub fn split_request_options(template: &str, key: &str, page: i64) -> (String, String, String, String) {
    let (url, method, body, charset, _headers) = split_request_full(template, key, page);
    (url, method, body, charset)
}

/// 完整版请求选项拆分：额外带出 `headers`（书源自带的外部头，如企鹅的 Q-GUID）。
/// 返回 (URL, method, body, charset, headers_json)。
pub fn split_request_full(
    template: &str,
    key: &str,
    page: i64,
) -> (String, String, String, String, String) {
    let mut url_part = template.to_string();
    let mut method = String::new();
    let mut body = String::new();
    let mut charset = String::new();
    let mut headers = String::new();
    if let Some(idx) = template.find(",{") {
        url_part = template[..idx].to_string();
        let opt_src = template[idx + 1..].replace('\'', "\"");
        if let Ok(serde_json::Value::Object(m)) = serde_json::from_str(&opt_src) {
            if let Some(s) = m.get("method").and_then(|v| v.as_str()) {
                method = s.trim().to_lowercase();
            }
            if let Some(s) = m.get("charset").and_then(|v| v.as_str()) {
                charset = s.to_string();
            }
            if let Some(v) = m.get("body") {
                let raw_body = match v {
                    serde_json::Value::String(s) => s.clone(),
                    other => other.to_string(),
                };
                // body 里的 {{key}} 必须按源 charset 编码：GBK 站用 GBK 字节 percent-encode
                body = raw_body
                    .replace("{{key}}", &urlencode_for_charset(key, &charset))
                    .replace("{{page}}", &page.to_string());
            }
            let mut hmap = match m.get("headers") {
                Some(serde_json::Value::Object(h)) => h.clone(),
                _ => serde_json::Map::new(),
            };
            // Legado 书源也常见 `,{Cookie:"...",Referer:"..."}` 顶层直接写 header 的简写
            for hk in ["Cookie", "cookie", "User-Agent", "user-agent", "Referer", "referer", "Origin", "origin", "X-Requested-With"] {
                if let Some(v) = m.get(hk).and_then(|x| x.as_str()) {
                    let canon = match hk {
                        "cookie" => "Cookie",
                        "user-agent" => "User-Agent",
                        "referer" => "Referer",
                        "origin" => "Origin",
                        other => other,
                    };
                    hmap.insert(canon.to_string(), serde_json::Value::String(v.to_string()));
                }
            }
            if !hmap.is_empty() {
                headers = serde_json::Value::Object(hmap).to_string();
            }
        }
    }
    (url_part.trim().to_string(), method, body, charset, headers)
}

/// 合并两份 header JSON（书源 header + 请求串里的 headers），后者覆盖前者。
/// 书源里单引号写法的 JSON 也认（先转双引号再解析）。
fn insert_header_ci(out: &mut serde_json::Map<String, serde_json::Value>, k: String, v: serde_json::Value) {
    if let Some(existing) = out.keys().find(|ek| ek.eq_ignore_ascii_case(&k)).cloned() {
        if existing != k {
            out.remove(&existing);
        }
    }
    out.insert(k, v);
}

fn has_header_ci(out: &serde_json::Map<String, serde_json::Value>, name: &str) -> bool {
    out.keys().any(|k| k.eq_ignore_ascii_case(name))
}

pub fn merge_headers(base: &str, extra: &str) -> String {
    let mut out = serde_json::Map::new();
    for src in [base, extra] {
        if src.trim().is_empty() {
            continue;
        }
        let normalized = src.replace('\'', "\"");
        let parsed = serde_json::from_str::<serde_json::Value>(src)
            .or_else(|_| serde_json::from_str::<serde_json::Value>(&normalized));
        if let Ok(serde_json::Value::Object(m)) = parsed {
            for (k, v) in m {
                insert_header_ci(&mut out, k, v);
            }
        }
    }
    serde_json::Value::Object(out).to_string()
}

/// Legado URL 末尾 `,{...}` 里的键名可能是裸标识符或单引号字符串，serde_json 解析不了时交给 Boa 兜底。
fn parse_options_map(opt_body: &str, key: &str, page: i64, base_url: &str) -> serde_json::Map<String, serde_json::Value> {
    if let Ok(serde_json::Value::Object(m)) = serde_json::from_str::<serde_json::Value>(opt_body) {
        return m;
    }
    let relaxed = opt_body.replace('\'', "\"");
    if let Ok(serde_json::Value::Object(m)) = serde_json::from_str::<serde_json::Value>(&relaxed) {
        return m;
    }
    let expr = format!("try {{ JSON.stringify(({})) }} catch(e) {{ '' }}", opt_body);
    let s = crate::js::eval_url(&expr, "", key, page, base_url, base_url);
    if let Ok(serde_json::Value::Object(m)) = serde_json::from_str::<serde_json::Value>(&s) {
        return m;
    }
    serde_json::Map::new()
}

/// 统一解析 Legado 请求参数（页面/接口 URL 专用，图片 URL 不要调这个剥 `,{...}`）：
/// 剥离 `,{...}`、全量透传 headers、解析 method/body/charset、求值 URL 内 JS、补 POST 默认 Content-Type。
/// 返回 `(url, method, body, charset, merged_header_json)`。
pub fn prepare_request(
    base_url: &str,
    raw_url: &str,
    default_header: &str,
    method_hint: &str,
    body_hint: &str,
    charset_hint: &str,
    key: &str,
    page: i64,
) -> (String, String, String, String, String) {
    let mut url_part = raw_url.trim().to_string();
    let mut options = serde_json::Map::new();
    if let Some(idx) = url_part.find(",{") {
        let candidate = url_part[idx + 1..].trim_end().to_string();
        if candidate.ends_with('}') {
            let m = parse_options_map(&candidate, key, page, base_url);
            if !m.is_empty() {
                options = m;
                url_part = url_part[..idx].trim_end().to_string();
            }
        }
    }

    let opt_method = options.get("method").and_then(|v| v.as_str()).unwrap_or("");
    let method = if !method_hint.trim().is_empty() { method_hint.trim() } else if !opt_method.trim().is_empty() { opt_method.trim() } else { "GET" }
        .to_ascii_lowercase();

    let charset = if !charset_hint.trim().is_empty() {
        charset_hint.trim().to_string()
    } else {
        options
            .get("charset")
            .or_else(|| options.get("encoding"))
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string()
    };

    let opt_body = match options.get("body") {
        Some(serde_json::Value::String(s)) => s.clone(),
        Some(other) if !other.is_null() => other.to_string(),
        _ => String::new(),
    };
    let mut body = if !body_hint.is_empty() { body_hint.to_string() } else { opt_body };
    if !body.is_empty() {
        body = body
            .replace("{{key}}", &urlencode_for_charset(key, &charset))
            .replace("{{page}}", &page.to_string());
    }

    const RESERVED: &[&str] = &[
        "method", "body", "charset", "encoding", "headers", "timeout", "type", "webView", "webview",
        "webJs", "js", "retry", "redirect", "followRedirect", "bodyType", "sourceRegex",
    ];
    let mut opt_headers = serde_json::Map::new();
    for (k, v) in &options {
        let is_header = if k == "headers" {
            false
        } else {
            !RESERVED.iter().any(|r| r.eq_ignore_ascii_case(k))
        };
        let mut add_one = |hk: &str, hv: &serde_json::Value| {
            let s = match hv {
                serde_json::Value::String(s) => s.clone(),
                serde_json::Value::Null => return,
                other => other.to_string(),
            };
            let val = if s.contains("<js>") || s.contains("{{") || s.trim_start().starts_with("@js:") {
                let expr = s.trim_start_matches("@js:").replace("<js>", "").replace("</js>", "");
                crate::js::eval_url(&expr, "", key, page, base_url, base_url)
            } else {
                s.replace("{{key}}", &urlencode_for_charset(key, &charset)).replace("{{page}}", &page.to_string())
            };
            insert_header_ci(&mut opt_headers, hk.trim().to_string(), serde_json::Value::String(val));
        };
        if k.eq_ignore_ascii_case("headers") {
            if let serde_json::Value::Object(hm) = v {
                for (hk, hv) in hm {
                    add_one(hk, hv);
                }
            }
        } else if is_header {
            if let serde_json::Value::String(_) = v {
                add_one(k, v);
            }
        }
    }

    if method != "get" && !has_header_ci(&opt_headers, "content-type") {
        opt_headers.insert(
            "Content-Type".to_string(),
            serde_json::Value::String("application/x-www-form-urlencoded".to_string()),
        );
    }

    let merged_header = merge_headers(default_header, &serde_json::Value::Object(opt_headers).to_string());
    let url = build_url(&url_part, key, page, base_url, base_url);
    (url, method, body, charset, merged_header)
}

/// 拼接含分页模板的 URL：把 {{page}} / {{key}} 之类替换。
/// 支持 `{{(page-1)*20}}` 这类简单算术表达式。
pub fn build_url(
    template: &str,
    key: &str,
    page: i64,
    base: &str,
    source_key: &str,
) -> String {
    let mut out = template.to_string();
    // GET 型 GBK 站：{{key}} 也要按源 charset 编码（从 ,{...charset...} 提取）
    let charset = charset_from_template(template);
    out = out.replace("{{key}}", &urlencode_for_charset(key, &charset));
    out = out.replace("{{page}}", &page.to_string());

    // <js>...</js> / @js:... 段求值（抄 hadc188 eval_url_js_segments 语义）。
    // 大量书源的 searchUrl 由 JS 拼出；旧实现把整段当字面量 URL 编码，导致 403/404。
    let re_js = regex::Regex::new(r"(?is)<js>(.*?)</js>|@js:([\w\W]*)").unwrap();
    if re_js.is_match(&out) {
        let rule = out.clone();
        let mut result = rule.clone();
        let mut start = 0usize;
        for caps in re_js.captures_iter(&rule) {
            let m = match caps.get(0) {
                Some(x) => x,
                None => continue,
            };
            if m.start() > start {
                let prefix = rule[start..m.start()].trim();
                if !prefix.is_empty() {
                    result = prefix.replace("@result", &result);
                }
            }
            let script = caps
                .get(2)
                .or_else(|| caps.get(1))
                .map(|x| x.as_str())
                .unwrap_or_default();
            let evaluated = crate::js::eval_url(script, &result, key, page, source_key, base);
            if !evaluated.is_empty() {
                result = evaluated;
            }
            start = m.end();
            if caps.get(2).is_some() {
                // @js: 段吞掉后面全部
                break;
            }
        }
        if rule.len() > start {
            let suffix = rule[start..].trim();
            if !suffix.is_empty() {
                result = suffix.replace("@result", &result);
            }
        }
        out = result;
    }

    // {{表达式}}：先试简单算术，失败则当 JS 表达式求值（var/;/引号/java./source. 等）
    let re = regex::Regex::new(r"\{\{([^}]+)\}\}").unwrap();
    out = re
        .replace_all(&out, |caps: &regex::Captures| {
            let expr = caps[1].trim();
            if let Some(n) = eval_arith(expr, page) {
                return n.to_string();
            }
            crate::js::eval_url(expr, "", key, page, source_key, base)
        })
        .to_string();

    // <a,b> 分页（取第一个值）
    let re2 = regex::Regex::new(r"<([^,>]+),([^>]+)>").unwrap();
    out = re2.replace_all(&out, "$1").to_string();

    // ",{...}" 请求选项（method/body/charset/headers）由 split_request_options 单独解析，这里去掉
    if let Some(idx) = out.find(",{") {
        out = out[..idx].to_string();
    }

    abs_url(base, &out)
}

/// 极简算术求值：支持 page 变量与 + - * / ( )
pub fn eval_arith(expr: &str, page: i64) -> Option<i64> {
    let mut s = expr.replace("page", &page.to_string());
    s.retain(|c| !c.is_whitespace());
    if s.is_empty() {
        return None;
    }
    // 若纯数字直接返回
    if let Ok(n) = s.parse::<i64>() {
        return Some(n);
    }
    let mut p = ArithParser { chars: s.chars().collect(), pos: 0 };
    p.parse_expr()
}

struct ArithParser {
    chars: Vec<char>,
    pos: usize,
}

impl ArithParser {
    fn peek(&self) -> Option<char> {
        self.chars.get(self.pos).copied()
    }
    fn parse_expr(&mut self) -> Option<i64> {
        let mut v = self.parse_term()?;
        while let Some(c) = self.peek() {
            if c == '+' {
                self.pos += 1;
                v += self.parse_term()?;
            } else if c == '-' {
                self.pos += 1;
                v -= self.parse_term()?;
            } else {
                break;
            }
        }
        Some(v)
    }
    fn parse_term(&mut self) -> Option<i64> {
        let mut v = self.parse_factor()?;
        while let Some(c) = self.peek() {
            if c == '*' {
                self.pos += 1;
                v *= self.parse_factor()?;
            } else if c == '/' {
                self.pos += 1;
                let d = self.parse_factor()?;
                if d == 0 {
                    return None;
                }
                v /= d;
            } else {
                break;
            }
        }
        Some(v)
    }
    fn parse_factor(&mut self) -> Option<i64> {
        if self.peek() == Some('(') {
            self.pos += 1;
            let v = self.parse_expr()?;
            if self.peek() == Some(')') {
                self.pos += 1;
            }
            return Some(v);
        }
        let start = self.pos;
        while let Some(c) = self.peek() {
            if c.is_ascii_digit() {
                self.pos += 1;
            } else {
                break;
            }
        }
        if start == self.pos {
            return None;
        }
        self.chars[start..self.pos]
            .iter()
            .collect::<String>()
            .parse()
            .ok()
    }
}

pub fn urlencode(s: &str) -> String {
    url::form_urlencoded::byte_serialize(s.as_bytes()).collect()
}

/// 按字符集做 form urlencode：GBK 系列源必须用 GBK 字节再 percent-encode，
/// 否则中文关键词按 UTF-8 编码后 GBK 站永远搜不到（hadc188/reader P0④）。
pub fn urlencode_for_charset(s: &str, charset: &str) -> String {
    let cs = charset.to_lowercase();
    if cs.contains("gbk") || cs.contains("gb2312") || cs.contains("gb18030") {
        let (cow, _, _) = GBK.encode(s);
        url::form_urlencoded::byte_serialize(&cow).collect()
    } else {
        urlencode(s)
    }
}

/// 从请求模板的 `,{...}` 选项片段里提取 charset（供 build_url 的 GET {{key}} 编码用）
fn charset_from_template(template: &str) -> String {
    if let Some(idx) = template.find(",{") {
        let opt_src = template[idx + 1..].replace('\'', "\"");
        if let Ok(serde_json::Value::Object(m)) = serde_json::from_str(&opt_src) {
            if let Some(s) = m.get("charset").and_then(|v| v.as_str()) {
                return s.to_string();
            }
        }
    }
    String::new()
}

#[cfg(test)]
mod tests {
    use super::{abs_url, prepare_request, urlencode_for_charset};

    #[test]
    fn abs_url_keeps_legado_options_suffix() {
        let base = "https://m.example.com/book/123/";
        let got = abs_url(base, "../detail/123,{\"method\":\"POST\",\"headers\":{\"Cookie\":\"a=1\"}}");
        assert_eq!(got, "https://m.example.com/book/detail/123,{\"method\":\"POST\",\"headers\":{\"Cookie\":\"a=1\"}}");
        let got2 = abs_url("https://example.com/a/b", "/c,d?x=1,{Cookie:\"k=v\"}");
        assert_eq!(got2, "https://example.com/c,d?x=1,{Cookie:\"k=v\"}");
    }

    #[test]
    fn abs_url_repairs_missing_colon_scheme_and_protocol_relative() {
        assert_eq!(abs_url("https://a.com/x/", "https//b.com/c"), "https://b.com/c");
        assert_eq!(abs_url("https://a.com/x/", "http:/b.com/d"), "http://b.com/d");
        assert_eq!(abs_url("https://a.com/x/", "//cdn.com/i.jpg"), "https://cdn.com/i.jpg");
        assert_eq!(abs_url("https://a.com/x/1", "2"), "https://a.com/x/2");
    }

    #[test]
    fn abs_url_chinese_root_and_query() {
        assert_eq!(abs_url("https://a.com/novel/123.html", "/search.php?q=斗破苍穹"), "https://a.com/search.php?q=%E6%96%97%E7%A0%B4%E8%8B%8D%E7%A9%B9");
        assert_eq!(abs_url("https://a.com/novel/123.html", "?page=2"), "https://a.com/novel/123.html?page=2");
        assert_eq!(abs_url("http://a.com/a/", "//img.b.com/封面.jpg"), "http://img.b.com/%E5%B0%81%E9%9D%A2.jpg");
    }

    #[test]
    fn prepare_request_parses_full_headers_and_strips_options() {
        let raw = "/api/search?from=/list,{method:'post', body:'q={{key}}&p={{page}}', headers:{Cookie:'a=1', 'X-Token':'tok'}, charset:'gbk'}";
        let (url, method, body, charset, headers) = prepare_request(
            "https://m.example.com",
            raw,
            "{\"Cookie\":\"old=1\",\"User-Agent\":\"UA\"}",
            "",
            "",
            "",
            "斗破",
            3,
        );
        assert_eq!(url, "https://m.example.com/api/search?from=/list");
        assert_eq!(method, "post");
        assert_eq!(charset, "gbk");
        assert_eq!(body, format!("q={}&p=3", urlencode_for_charset("斗破", "gbk")));
        let hv: serde_json::Value = serde_json::from_str(&headers).unwrap();
        assert_eq!(hv["Cookie"], "a=1", "请求内 Cookie 应大小写不敏感覆盖默认 header: {headers}");
        assert_eq!(hv["X-Token"], "tok");
        assert_eq!(hv["User-Agent"], "UA");
        assert!(hv["Content-Type"].as_str().unwrap().contains("application/x-www-form-urlencoded"));
    }

    #[test]
    fn prepare_request_js_url_and_top_level_headers() {
        let raw = "<js>'https://api.example.com/s?w='+encodeURIComponent('测试')+'&p='+page</js>,{\"User-Agent\":\"CustomUA\",\"Referer\":\"https://ref.com\"}";
        let (url, method, _body, _c, headers) = prepare_request("https://example.com", raw, "", "", "", "", "测试", 2);
        assert_eq!(url, "https://api.example.com/s?w=%E6%B5%8B%E8%AF%95&p=2");
        assert_eq!(method, "get");
        let hv: serde_json::Value = serde_json::from_str(&headers).unwrap();
        assert_eq!(hv["User-Agent"], "CustomUA");
        assert_eq!(hv["Referer"], "https://ref.com");
    }
}
