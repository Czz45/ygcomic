//! AniCh 核心协议层（第一阶段）。
//!
//! 用户拍板：核心用 Rust 写，方便一套逻辑手机编 so、PC 复用。
//! 把 anich_probe/anich_e2e.py 的端到端逻辑固化成可 cargo test 的纯函数 + fetch：
//!  - protobuf wire 解码（varint / length-delimited）
//!  - /bangumi/latest 目录解析成结构化番剧条目
//!  - /vod/{id}/{ep} 字节数组解析 + VOD url 解码（删第 4 字符 + base64）+ 广告噪音过滤
//!  - 域名动态更新（api.json 候选）+ 内置活域名兜底
//!  - ureq 标准 TLS fetch（实测活域名证书有效，不需要跳过校验）
//!
//! 参考：C:\Users\Administrator\.dsh\im\anich_probe\ANICH_TECH_ASSESSMENT.md

use base64::Engine;
use serde::Serialize;
use serde_json::Value;
use std::net::ToSocketAddrs;
use std::time::Duration;

/// 官方客户端实测 UA（config.dart init() 拼 `${packageName} $platform ${version}`）。
pub const USER_AGENT: &str = "xs Windows 1.0.0";

/// 官方客户端 app.so 里实测能出 protobuf 的活域名，按优先级。api.json 只补充不覆盖。
pub const BUILTIN_ENDPOINTS: &[&str] = &[
    "https://anich.sends.eu.org",
    "https://eo.api.anich.sends.eu.org.cdn.cloudflare.net",
];

/// 噪音线路 host：广告/图片，不是播放源。
const NOISE_HOSTS: &[&str] = &["adkwai.com", "byteimg.com", "ffnews.cn", "qpic.cn"];

// ---------------- protobuf wire ----------------

/// 读一个 varint，返回 (值, 下一个位置)。越界或超过 10 字节返回 None。
fn read_varint(bytes: &[u8], start: usize) -> Option<(u64, usize)> {
    let mut result = 0u64;
    let mut shift = 0;
    let mut i = start;
    while i < bytes.len() && shift < 64 {
        let b = bytes[i];
        result |= ((b & 0x7f) as u64) << shift;
        i += 1;
        if b & 0x80 == 0 {
            return Some((result, i));
        }
        shift += 7;
    }
    None
}

#[derive(Debug, Clone, PartialEq)]
struct WireField {
    number: u32,
    wire_type: u8,
    value: FieldValue,
}

#[derive(Debug, Clone, PartialEq)]
enum FieldValue {
    Varint(u64),
    Bytes(Vec<u8>),
    /// 保留 8 字节原始内容：airdate 是 double(wire type 1)，分星期要用。
    Fixed64([u8; 8]),
    /// 保留 4 字节原始内容：float(wire type 5) 预留。
    Fixed32([u8; 4]),
}

/// 解一条 protobuf message 全部顶层字段。wire type 0=varint,1=64bit,2=len,5=32bit。
fn fields(bytes: &[u8]) -> Vec<WireField> {
    let mut out = Vec::new();
    let mut i = 0usize;
    while i < bytes.len() {
        let Some((key, next)) = read_varint(bytes, i) else { break };
        let number = (key >> 3) as u32;
        let wire_type = (key & 7) as u8;
        i = next;
        match wire_type {
            0 => {
                let Some((v, next)) = read_varint(bytes, i) else { break };
                out.push(WireField { number, wire_type, value: FieldValue::Varint(v) });
                i = next;
            }
            2 => {
                let Some((len, next)) = read_varint(bytes, i) else { break };
                let n = len as usize;
                if next + n > bytes.len() { break; }
                out.push(WireField { number, wire_type, value: FieldValue::Bytes(bytes[next..next + n].to_vec()) });
                i = next + n;
            }
            1 => {
                if i + 8 > bytes.len() { break; }
                let mut buf = [0u8; 8];
                buf.copy_from_slice(&bytes[i..i + 8]);
                out.push(WireField { number, wire_type, value: FieldValue::Fixed64(buf) });
                i += 8;
            }
            5 => {
                if i + 4 > bytes.len() { break; }
                let mut buf = [0u8; 4];
                buf.copy_from_slice(&bytes[i..i + 4]);
                out.push(WireField { number, wire_type, value: FieldValue::Fixed32(buf) });
                i += 4;
            }
            _ => break,
        }
    }
    out
}

fn utf8(bytes: &[u8]) -> String {
    String::from_utf8_lossy(bytes).into_owned()
}

// ---------------- 首页目录 ----------------

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct AniChTitle {
    pub id: u32,
    pub episode: u32,
    pub image: Option<String>,
    /// 番名（latest f7）
    pub title: String,
    /// 集名（latest f8）
    pub name: String,
    /// 放送时间戳（latest f4，double 秒）；0 表示未知。Kotlin 侧按 airdate 分星期。
    pub airdate: f64,
}

/// wire type 1 的 8 字节按小端解成 f64（protobuf double）。
fn as_double(buf: [u8; 8]) -> f64 {
    f64::from_le_bytes(buf)
}

/// /bangumi/latest：f1 repeated item；item f2=id f3=ep f4=airdate(double) f6=image f7=title(番名) f8=name(集名)。
pub fn parse_latest(bytes: &[u8]) -> Vec<AniChTitle> {
    let mut out = Vec::new();
    for field in fields(bytes) {
        if field.number != 1 || field.wire_type != 2 { continue; }
        let FieldValue::Bytes(item) = field.value else { continue };
        let mut id = 0u32;
        let mut ep = 0u32;
        let mut image = None;
        let mut title = String::new();
        let mut name = String::new();
        let mut airdate = 0f64;
        for sub in fields(&item) {
            match (sub.number, sub.wire_type, sub.value) {
                (2, 0, FieldValue::Varint(v)) => id = v as u32,
                (3, 0, FieldValue::Varint(v)) => ep = v as u32,
                (4, 1, FieldValue::Fixed64(b)) => airdate = as_double(b),
                (6, 2, FieldValue::Bytes(b)) => image = Some(utf8(&b)),
                (7, 2, FieldValue::Bytes(b)) => title = utf8(&b),
                (8, 2, FieldValue::Bytes(b)) => name = utf8(&b),
                _ => {}
            }
        }
        if id > 0 && !title.trim().is_empty() {
            out.push(AniChTitle { id, episode: ep, image, title, name, airdate });
        }
    }
    out
}

/// /bangumi/list?type=tv：f1 repeated item；item f1=id f2=title(番名) f3=episode
/// f4=episodesTotal f7=image f8=tagline。热门档用（AniCh 无热度排序，用 type=tv 全集目录）。
pub fn parse_list(bytes: &[u8]) -> Vec<AniChTitle> {
    let mut out = Vec::new();
    for field in fields(bytes) {
        if field.number != 1 || field.wire_type != 2 { continue; }
        let FieldValue::Bytes(item) = field.value else { continue };
        let mut id = 0u32;
        let mut ep = 0u32;
        let mut image = None;
        let mut title = String::new();
        let mut tagline = String::new();
        for sub in fields(&item) {
            match (sub.number, sub.wire_type, sub.value) {
                (1, 0, FieldValue::Varint(v)) => id = v as u32,
                (2, 2, FieldValue::Bytes(b)) => title = utf8(&b),
                (3, 0, FieldValue::Varint(v)) => ep = v as u32,
                (7, 2, FieldValue::Bytes(b)) => image = Some(utf8(&b)),
                (8, 2, FieldValue::Bytes(b)) => tagline = utf8(&b),
                _ => {}
            }
        }
        if id > 0 && !title.trim().is_empty() {
            out.push(AniChTitle { id, episode: ep, image, title, name: tagline, airdate: 0.0 });
        }
    }
    out
}

// ---------------- 详情 / 剧集 ----------------

/// /bangumi/detail/{id} 的 JSON 文本解出的详情（用户点番进详情用）。
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct AniChDetail {
    pub id: u32,
    pub title: String,
    pub image: Option<String>,
    /// 当前已更新到第几集
    pub episode: u32,
    /// 总集数
    pub episodes_total: u32,
    pub status: String,
    /// 简介
    pub overview: String,
}

/// detail 接口返回标准 JSON：抽需要的字段，缺字段给安全默认值，不 panic。
pub fn parse_detail(body: &str) -> Result<AniChDetail, String> {
    let value: Value = serde_json::from_str(body).map_err(|_| "anich_detail_bad_json".to_string())?;
    let id = value.get("id").and_then(Value::as_u64).unwrap_or(0) as u32;
    let title = value.get("title").and_then(Value::as_str).unwrap_or("").to_string();
    if id == 0 || title.trim().is_empty() {
        return Err("anich_detail_empty".to_string());
    }
    let image = value.get("image").and_then(Value::as_str).map(|s| s.to_string());
    let episode = value.get("episode").and_then(Value::as_u64).unwrap_or(0) as u32;
    let episodes_total = value.get("episodes_total").and_then(Value::as_u64).unwrap_or(0) as u32;
    let status = value.get("status").and_then(Value::as_str).unwrap_or("").to_string();
    let overview = value.get("overview").and_then(Value::as_str).unwrap_or("").to_string();
    Ok(AniChDetail { id, title, image, episode, episodes_total, status, overview })
}

/// /bangumi/episodes/{id} 的单集条目。
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct AniChEpisode {
    /// 集数（episodes data f2=sort，从 1 开始）
    pub number: u32,
    /// 是否已更新（f1=status bool）
    pub available: bool,
    pub image: Option<String>,
    /// 分集标题（f8）
    pub title: String,
    /// 简介（f9）
    pub overview: String,
    /// 放送时间戳（f3 double 秒）；0 未知
    pub airdate: f64,
}

/// episodes: f1 repeated data；data f1=status(bool) f2=sort(集数) f3=airdate(double)
/// f7=image f8=title f9=overview。集数用 sort，不用索引。
pub fn parse_episodes(bytes: &[u8]) -> Vec<AniChEpisode> {
    let mut out = Vec::new();
    // b/304: 部分番剧 episodes 的 sort(f2)=0/缺失，真机"选集显示 0"。
    // 用有效 data item 的数组序号（1-based）兜底，集号绝不可能是 0。
    let mut ordinal = 0u32;
    for field in fields(bytes) {
        if field.number != 1 || field.wire_type != 2 { continue; }
        let FieldValue::Bytes(item) = field.value else { continue };
        ordinal += 1;
        let mut number = 0u32;
        let mut available = false;
        let mut image = None;
        let mut title = String::new();
        let mut overview = String::new();
        let mut airdate = 0f64;
        for sub in fields(&item) {
            match (sub.number, sub.wire_type, sub.value) {
                (1, 0, FieldValue::Varint(v)) => available = v != 0,
                (2, 0, FieldValue::Varint(v)) => number = v as u32,
                (3, 1, FieldValue::Fixed64(b)) => airdate = as_double(b),
                (7, 2, FieldValue::Bytes(b)) => image = Some(utf8(&b)),
                (8, 2, FieldValue::Bytes(b)) => title = utf8(&b),
                (9, 2, FieldValue::Bytes(b)) => overview = utf8(&b),
                _ => {}
            }
        }
        // b/304: sort<=0/缺失时用数组序号兜底，保证集号 >=1。
        if number == 0 { number = ordinal; }
        out.push(AniChEpisode { number, available, image, title, overview, airdate });
    }
    // sort 字段已是集数；保险起见按 number 升序，重复取第一个。
    out.sort_by_key(|ep| ep.number);
    out.dedup_by_key(|ep| ep.number);
    out
}

// ---------------- VOD ----------------

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct AniChVodLink {
    pub url: String,
    pub caption: String,
}

/// VOD url 解码：删掉第 4 个字符（s[..3] + s[4..]），补 padding，base64 → UTF-8。
/// 参考 controller.dart:543-546；写成 base64.decode(...)[4..] 会得到乱码。
pub fn url_decode(raw: &str) -> Option<String> {
    let chars: Vec<char> = raw.chars().collect();
    if chars.len() <= 4 { return None; }
    let stripped: String = chars[..3].iter().chain(chars[4..].iter()).collect();
    let mut padded = stripped;
    while padded.len() % 4 != 0 { padded.push('='); }
    let bytes = base64::engine::general_purpose::STANDARD.decode(padded.as_bytes()).ok()?;
    String::from_utf8(bytes).ok()
}

/// 真线路判据：http(s) 开头、非噪音 host、带 .m3u8/.mp4 或 /video/ 路径。
fn is_real_vod_url(url: &str) -> bool {
    let lower = url.to_ascii_lowercase();
    if !lower.starts_with("http://") && !lower.starts_with("https://") { return false; }
    if NOISE_HOSTS.iter().any(|host| lower.contains(host)) { return false; }
    lower.contains(".m3u8") || lower.contains(".mp4") || lower.contains("/video/")
}

/// /vod/{id}/{ep} 返回 JSON 数组文字（字节数组）；这里解成过滤后的真线路。
pub fn parse_vod_json(body: &str) -> Result<Vec<AniChVodLink>, String> {
    let arr: Vec<u8> = serde_json::from_str(body).map_err(|_| "anich_vod_bad_json".to_string())?;
    parse_vod_bytes(&arr)
}

pub fn parse_vod_bytes(bytes: &[u8]) -> Result<Vec<AniChVodLink>, String> {
    let mut out = Vec::new();
    for field in fields(bytes) {
        if field.number != 1 || field.wire_type != 2 { continue; }
        let FieldValue::Bytes(item) = field.value else { continue };
        let mut raw_url = String::new();
        let mut caption = String::new();
        for sub in fields(&item) {
            match (sub.number, sub.wire_type, sub.value) {
                (1, 2, FieldValue::Bytes(b)) => raw_url = utf8(&b),
                (4, 2, FieldValue::Bytes(b)) => caption = utf8(&b),
                _ => {}
            }
        }
        let Some(url) = url_decode(&raw_url) else { continue };
        if is_real_vod_url(&url) {
            out.push(AniChVodLink { url, caption });
        }
    }
    Ok(out)
}

// ---------------- 域名 ----------------

/// 域名候选优先级：内置活域名在前，动态 api.json 的候选追加去重。
/// 动态值只补充、不覆盖内置——实测 GitHub api.json 里的 baseUrl/apis 多为旧域名/需鉴权。
pub fn endpoint_order(dynamic_apis: &[String]) -> Vec<String> {
    let mut out: Vec<String> = BUILTIN_ENDPOINTS.iter().map(|s| s.to_string()).collect();
    for candidate in dynamic_apis {
        let normalized = candidate.trim().trim_end_matches('/').to_string();
        if normalized.starts_with("https://") && !out.contains(&normalized) {
            out.push(normalized);
        }
    }
    out
}

// ---------------- fetch ----------------

fn http_get(url: &str, accept: &str) -> Result<Vec<u8>, String> {
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(6))
        .timeout(Duration::from_secs(12));
    #[cfg(not(target_os = "android"))]
    let agent = match std::env::var("ANIME_HTTPS_PROXY") {
        Ok(proxy) if !proxy.trim().is_empty() => {
            let resolver = |addr: &str| addr.to_socket_addrs().map(Iterator::collect);
            let builder = agent.resolver(resolver)
                .proxy(ureq::Proxy::new(proxy.trim()).map_err(|_| "anich_proxy_invalid".to_string())?);
            builder
        }
        _ => agent,
    };
    let agent = agent.build();
    let response = agent.get(url)
        .set("User-Agent", USER_AGENT)
        .set("Accept", accept)
        .call()
        .map_err(|err| match err {
            ureq::Error::Status(status, _) => format!("anich_http_{status}"),
            ureq::Error::Transport(_) => "anich_network_error".to_string(),
        })?;
    let mut bytes = Vec::new();
    use std::io::Read;
    response.into_reader().take(2 * 1024 * 1024).read_to_end(&mut bytes)
        .map_err(|_| "anich_read_error".to_string())?;
    Ok(bytes)
}

/// 从多个域名候选拉 /bangumi/latest，谁先返回可解析的 protobuf 用谁。返回 (域名, 条目列表)。
pub fn fetch_latest(endpoints: &[String]) -> Result<(String, Vec<AniChTitle>), String> {
    let mut last_err = String::from("anich_no_endpoints");
    for base in endpoints {
        let url = format!("{}/bangumi/latest", base.trim_end_matches('/'));
        match http_get(&url, "application/octet-stream") {
            Ok(bytes) => {
                let items = parse_latest(&bytes);
                if !items.is_empty() {
                    return Ok((base.clone(), items));
                }
                last_err = "anich_empty_catalog".to_string();
            }
            Err(err) => last_err = err,
        }
    }
    Err(last_err)
}

/// 拉 /bangumi/detail/{id} 并解析。返回 (域名, 详情)。
pub fn fetch_detail(endpoints: &[String], id: u32) -> Result<(String, AniChDetail), String> {
    let mut last_err = String::from("anich_no_endpoints");
    for base in endpoints {
        let url = format!("{}/bangumi/detail/{}", base.trim_end_matches('/'), id);
        match http_get(&url, "application/json") {
            Ok(bytes) => {
                let body = String::from_utf8_lossy(&bytes);
                match parse_detail(&body) {
                    Ok(detail) => return Ok((base.clone(), detail)),
                    Err(err) => last_err = err,
                }
            }
            Err(err) => last_err = err,
        }
    }
    Err(last_err)
}

/// 拉 /bangumi/episodes/{id} 并解析。返回 (域名, 剧集列表)。
pub fn fetch_episodes(endpoints: &[String], id: u32) -> Result<(String, Vec<AniChEpisode>), String> {
    let mut last_err = String::from("anich_no_endpoints");
    for base in endpoints {
        let url = format!("{}/bangumi/episodes/{}", base.trim_end_matches('/'), id);
        match http_get(&url, "application/octet-stream") {
            Ok(bytes) => {
                let items = parse_episodes(&bytes);
                if !items.is_empty() {
                    return Ok((base.clone(), items));
                }
                last_err = "anich_empty_episodes".to_string();
            }
            Err(err) => last_err = err,
        }
    }
    Err(last_err)
}

/// 拉 /vod/{id}/{ep} 并解析过滤。返回 (域名, 真线路列表)。
pub fn fetch_vod(endpoints: &[String], id: u32, episode: u32) -> Result<(String, Vec<AniChVodLink>), String> {
    let mut last_err = String::from("anich_no_endpoints");
    for base in endpoints {
        let url = format!("{}/vod/{}/{}", base.trim_end_matches('/'), id, episode);
        match http_get(&url, "application/json") {
            Ok(bytes) => {
                let body = String::from_utf8_lossy(&bytes);
                let links = parse_vod_json(&body)?;
                if !links.is_empty() {
                    return Ok((base.clone(), links));
                }
                last_err = "anich_empty_vod".to_string();
            }
            Err(err) => last_err = err,
        }
    }
    Err(last_err)
}

/// 解析 api.json（GitHub raw 内容）里的 apis/baseUrl 数组，作为动态候选补充。
pub fn dynamic_apis_from_json(body: &str) -> Vec<String> {
    let Ok(value) = serde_json::from_str::<Value>(body) else { return Vec::new(); };
    let mut out = Vec::new();
    if let Some(base) = value.get("baseUrl").and_then(Value::as_str) {
        out.push(base.to_string());
    }
    if let Some(apis) = value.get("apis").and_then(Value::as_array) {
        for api in apis {
            if let Some(s) = api.as_str() { out.push(s.to_string()); }
        }
    }
    out
}
