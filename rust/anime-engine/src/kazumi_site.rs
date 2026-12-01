use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use regex::Regex;
use scraper::{ElementRef, Html, Selector};
use serde::{Deserialize, Serialize};
use std::{collections::HashSet, sync::OnceLock};
use sxd_document::{dom, Package};
use sxd_xpath::{nodeset::Node, Context, Factory, Value, XPath};
use url::Url;

use crate::{
    catalog::{Episode, Show, Variant},
    kazumi::{digest, public_https, release_label, slug, strip_bom, Item},
};

#[path = "kazumi_search_api.rs"]
mod search_api;
use search_api::{ChapterApi, SearchApi};
pub(crate) use search_api::RequestData;

const MAX_RULE_BYTES: usize = 64 * 1024;
const MAX_PAGE_BYTES: usize = 1024 * 1024;
const MAX_NODES: usize = 16_000;
const MAX_SHOWS_PER_RULE: usize = 30;
const MAX_EPISODES: usize = 300;
const MAX_SHOW_URL: usize = 768;

#[derive(Clone, Debug, Deserialize, Serialize)]
pub(crate) struct Rule {
    pub name: String,
    pub version: String,
    base_url: String,
    search_url: String,
    search_list: String,
    search_name: String,
    search_result: String,
    chapter_roads: String,
    chapter_result: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    search_api: Option<SearchApi>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    chapter_api: Option<ChapterApi>,
    #[serde(default)]
    use_post: bool,
    #[serde(default)]
    use_legacy_parser: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    playback_problem: Option<String>,
    // b/301: rule-level UA/Referer forwarded to media/page requests (controlled passthrough).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    user_agent: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    referer: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RuleInput {
    api: String,
    #[serde(rename = "type")]
    category: String,
    name: String,
    version: String,
    #[serde(rename = "baseURL", default)]
    base_url: String,
    #[serde(rename = "searchURL", default)]
    search_url: String,
    #[serde(default)]
    search_list: String,
    #[serde(default)]
    search_name: String,
    #[serde(default)]
    search_result: String,
    #[serde(default)]
    chapter_roads: String,
    #[serde(default)]
    chapter_result: String,
    #[serde(default)]
    search_mode: String,
    #[serde(default)]
    search_api_config: Option<serde_json::Value>,
    #[serde(default)]
    chapter_mode: String,
    chapter_api_config: Option<serde_json::Value>,
    #[serde(default)]
    use_post: bool,
    #[serde(default)]
    use_legacy_parser: bool,
    use_native_player: Option<bool>,
    #[serde(default)]
    #[serde(rename = "adBlocker")]
    _ad_blocker: bool,
    #[serde(default)]
    anti_crawler_enabled: bool,
    anti_crawler_config: Option<serde_json::Value>,
    #[serde(default)]
    referer: String,
    #[serde(default)]
    user_agent: String,
}

impl Rule {
    pub(crate) fn parse(bytes: &[u8], item: &Item) -> Result<Self, String> {
        if bytes.len() > MAX_RULE_BYTES {
            return Err("kazumi_rule_too_large".into());
        }
        let input: RuleInput =
            serde_json::from_slice(strip_bom(bytes)).map_err(|_| "kazumi_invalid_rule")?;
        if input.name != item.name || input.version != item.version {
            return Err("kazumi_rule_mismatch".into());
        }
        let xpath = |mode: &str| mode.is_empty() || mode == "xpath";
        if input.category != "anime" || !matches!(input.api.parse::<u8>(), Ok(1..=9)) {
            return Err("kazumi_unsupported_rule".into());
        }
        // b/301 放开策略：antiCrawlerEnabled / 自定义 UA 不再在安装期硬拒。
        // 原逻辑：antiCrawler → kazumi_access_restricted；非空 user_agent → kazumi_unsupported_search_mode。
        let search_api = if input.search_mode == "api" {
            let config = input.search_api_config.ok_or("kazumi_unsupported_search_api")?;
            Some(serde_json::from_value(config).map_err(|_| "kazumi_unsupported_search_api")?)
        } else if xpath(&input.search_mode) {
            None
        } else {
            return Err("kazumi_unsupported_search_mode".into());
        };
        let chapter_api = if input.chapter_mode == "api" {
            input.chapter_api_config.and_then(|v| serde_json::from_value::<ChapterApi>(v).ok())
        } else { None };
        // b/301 搜索源与播放源解绑：非原生播放器 / 带 referer 不再标 kazumi_unsupported_player 全盘挡住，
        // 播放能力按真实媒体请求结果判定。仅保留真的无法解析章节的标记。
        let playback_problem = if chapter_api.is_none() && (!xpath(&input.chapter_mode) || input.chapter_result.is_empty()) {
            Some("kazumi_unsupported_chapters".to_owned())
        } else {
            None
        };
        let mut rule = Self {
            name: input.name,
            version: input.version,
            base_url: input.base_url,
            search_url: input.search_url,
            search_list: input.search_list,
            search_name: input.search_name,
            search_result: input.search_result,
            chapter_roads: if input.chapter_roads.is_empty() {
                "//".into()
            } else {
                input.chapter_roads
            },
            chapter_result: input.chapter_result,
            search_api,
            chapter_api,
            use_post: input.use_post,
            use_legacy_parser: input.use_legacy_parser,
            playback_problem,
            user_agent: if input.user_agent.trim().is_empty() { None } else { Some(input.user_agent) },
            referer: if input.referer.trim().is_empty() { None } else { Some(input.referer) },
        };
        if rule.playback_problem.is_none() && rule.validate_chapters().is_err() {
            rule.playback_problem = Some("kazumi_unsupported_chapters".into());
        }
        rule.validate()?;
        Ok(rule)
    }

    pub(crate) fn validate(&self) -> Result<(), String> {
        if !slug(&self.name, 64) || !release_label(&self.version) {
            return Err("kazumi_invalid_rule".into());
        }
        if let Some(api) = &self.search_api {
            api.validate(&self.base()?, self.chapter_api.is_some()).map_err(|_| "kazumi_unsupported_search_api")?;
        } else {
            self.query_request("test")?;
            compile_with(&self.search_list, false, true)?;
            compile_with(&self.search_name, true, true)?;
            compile_with(&self.search_result, true, true)?;
        }
        match self.playback_problem() {
            None => self.validate_chapters(),
            Some("kazumi_unsupported_chapters" | "kazumi_unsupported_player") => Ok(()),
            _ => Err("kazumi_invalid_rule".into()),
        }
    }

    pub(crate) fn playback_problem(&self) -> Option<&str> { self.playback_problem.as_deref() }
    pub(crate) fn json_search(&self) -> bool { self.search_api.is_some() }

    // b/301: controlled UA/Referer passthrough. Rule-configured values fill in
    // only when the request has no explicit same-name header; keys are lowercase
    // so the Kotlin side can recognize them on the allow-list.
    pub(crate) fn with_rule_headers(&self, mut request: RequestData) -> RequestData {
        if let Some(ua) = &self.user_agent {
            request.headers.entry("user-agent".into()).or_insert_with(|| ua.clone());
        }
        if let Some(referer) = &self.referer {
            request.headers.entry("referer".into()).or_insert_with(|| referer.clone());
        }
        request
    }

    fn validate_chapters(&self) -> Result<(), String> {
        if let Some(api) = &self.chapter_api { return api.validate(&self.base()?); }
        if self.chapter_roads != "//" {
            compile(&self.chapter_roads, false)?;
        }
        compile(&self.chapter_result, true)?;
        Ok(())
    }

    fn base(&self) -> Result<Url, String> {
        let url = public_https(&self.base_url)?;
        if url.query().is_some() {
            return Err("kazumi_invalid_rule".into());
        }
        Ok(url)
    }

    pub(crate) fn query_request(&self, query: &str) -> Result<(Url, RequestData), String> {
        if let Some(api) = &self.search_api {
            let (url, request) = api.plan(&self.base()?, query)?;
            return Ok((url, self.with_rule_headers(request)));
        }
        let mut url = self.query_url(query)?;
        if !self.use_post { return Ok((url, self.with_rule_headers(RequestData::default()))); }
        let pairs: Vec<_> = url.query_pairs().into_owned().collect();
        if pairs.is_empty() || pairs.len() > 32 || !pairs.iter().any(|(_, value)| value.contains(query)) {
            return Err("kazumi_unsupported_search_mode".into());
        }
        let form = url::form_urlencoded::Serializer::new(String::new()).extend_pairs(pairs).finish();
        url.set_query(None);
        Ok((url, self.with_rule_headers(RequestData { form: Some(form), ..Default::default() })))
    }

    pub(crate) fn query_url(&self, query: &str) -> Result<Url, String> {
        if self.search_url.len() > 1024 || self.search_url.matches("@keyword").count() != 1 {
            return Err("kazumi_unsupported_rule".into());
        }
        let mut escaped = String::new();
        for b in query.bytes() {
            if b.is_ascii_alphanumeric() || b"-._~".contains(&b) { escaped.push(b as char); }
            else { escaped.push_str(&format!("%{b:02X}")); }
        }
        // The template can control a same-site path or query only, never the destination host.
        let template = self.search_url.replace("@keyword", "YGQUERYMARKER");
        let base = self.base()?;
        let sample = link(&base, &base, &template)?;
        if !sample.path().contains("YGQUERYMARKER")
            && !sample.query().is_some_and(|q| q.contains("YGQUERYMARKER"))
        {
            return Err("kazumi_unsupported_rule".into());
        }
        link(&base, &base, &self.search_url.replace("@keyword", &escaped))
    }
}

fn compile(raw: &str, relative: bool) -> Result<XPath, String> {
    compile_with(raw, relative, false)
}

fn compile_with(raw: &str, relative: bool, search: bool) -> Result<XPath, String> {
    static STEP: OnceLock<Option<Regex>> = OnceLock::new();
    static TERMINAL: OnceLock<Option<Regex>> = OnceLock::new();
    static ATTR: OnceLock<Option<Regex>> = OnceLock::new();
    let fail = || "kazumi_unsupported_selector".to_owned();
    if raw.len() > 480 { return Err(fail()); }
    let attr = ATTR.get_or_init(|| Regex::new(r#"\[\s*@([A-Za-z_][A-Za-z0-9_-]*)\s*\*=\s*('[^'\r\n]{0,80}'|"[^"\r\n]{0,80}")\s*\]"#).ok()).as_ref().ok_or_else(fail)?;
    let normalized = attr.replace_all(raw.trim(), "[contains(@$1, $2)]");
    let raw = normalized.as_ref();
    if raw.len() > 560 { return Err(fail()); }
    let step = STEP.get_or_init(|| {
        let name = r"[A-Za-z_][A-Za-z0-9_-]*";
        let literal = r#"(?:'[^'\r\n]{0,80}'|"[^"\r\n]{0,80}")"#;
        Regex::new(&format!(r"^(?:{name}|\*)(?:\[(?:[1-9][0-9]{{0,2}}|@{name}(?:\s*=\s*{literal})?|contains\(\s*@{name}\s*,\s*{literal}\s*\))\]){{0,2}}$")).ok()
    }).as_ref().ok_or_else(fail)?;
    let terminal = TERMINAL.get_or_init(|| Regex::new(r"^(?:@[A-Za-z_][A-Za-z0-9_-]*|text\(\))$").ok()).as_ref().ok_or_else(fail)?;
    // Validate one step at a time; repeating the Unicode predicate in a single regex exceeded its compile budget.
    if raw != "." || !(relative || search) {
        let path = raw.strip_prefix("./").map(|_| &raw[1..]).unwrap_or(raw);
        let mut descendants = usize::from(path.starts_with("//"));
        let mut start = path.len() - path.trim_start_matches('/').len();
        if start > 2 { return Err(fail()); }
        let mut quote = None;
        let mut count = 0usize;
        let bytes = path.as_bytes();
        let mut i = start;
        while i < bytes.len() {
            let byte = bytes[i];
            if let Some(delimiter) = quote {
                if byte == delimiter { quote = None; }
            } else if matches!(byte, b'\'' | b'"') {
                quote = Some(byte);
            } else if byte == b'/' {
                count += 1;
                if !step.is_match(&path[start..i]) { return Err(fail()); }
                i += 1;
                if bytes.get(i) == Some(&b'/') { descendants += 1; i += 1; }
                start = i;
                continue;
            }
            i += 1;
        }
        let last = &path[start..];
        if quote.is_some() || count > 20 || descendants > 2
            || !(step.is_match(last) || (count > 0 || relative) && terminal.is_match(last)) {
            return Err(fail());
        }
    }
    // Kazumi's nested selectors often begin with //, but the surrounding result/road is their root.
    let path = if relative && raw.starts_with('/') {
        format!(".{raw}")
    } else {
        raw.to_owned()
    };
    Factory::new()
        .build(&path)
        .map_err(|_| "kazumi_unsupported_selector")?
        .ok_or("kazumi_unsupported_selector".into())
}

fn dom_from(bytes: &[u8]) -> Result<Package, String> {
    let html = parse_html(bytes)?;
    let package = Package::new();
    let doc = package.as_document();
    doc.root()
        .append_child(copy_element(doc, html.root_element(), 0, &mut 0)?);
    Ok(package)
}

fn parse_html(bytes: &[u8]) -> Result<Html, String> {
    if bytes.len() > MAX_PAGE_BYTES {
        return Err("kazumi_page_too_large".into());
    }
    let text = std::str::from_utf8(strip_bom(bytes)).map_err(|_| "kazumi_invalid_html")?;
    Ok(Html::parse_document(text))
}

fn copy_element<'d>(
    doc: dom::Document<'d>,
    src: ElementRef<'_>,
    depth: usize,
    count: &mut usize,
) -> Result<dom::Element<'d>, String> {
    if depth > 64 || *count >= MAX_NODES {
        return Err("kazumi_page_too_complex".into());
    }
    *count += 1;
    let elem = doc.create_element(src.value().name());
    for (name, value) in src.value().attrs() {
        elem.set_attribute_value(name, value);
    }
    for child in src.children() {
        if let Some(el) = ElementRef::wrap(child) {
            if !matches!(
                el.value().name(),
                "script" | "style" | "template" | "noscript" | "iframe"
            ) {
                elem.append_child(copy_element(doc, el, depth + 1, count)?);
            }
        } else if let Some(text) = child.value().as_text() {
            if *count >= MAX_NODES {
                return Err("kazumi_page_too_complex".into());
            }
            *count += 1;
            elem.append_child(doc.create_text(text));
        }
    }
    Ok(elem)
}

fn evaluate<'d>(path: &XPath, node: Node<'d>, max: usize) -> Result<Vec<Node<'d>>, String> {
    match path
        .evaluate(&Context::new(), node)
        .map_err(|_| "kazumi_selector_failed")?
    {
        Value::Nodeset(nodes) => Ok(nodes.document_order().into_iter().take(max).collect()),
        _ => Err("kazumi_selector_failed".into()),
    }
}

fn title(text: &str) -> Option<String> {
    let title = text.split_whitespace().collect::<Vec<_>>().join(" ");
    if title.is_empty() || title.chars().any(char::is_control) {
        None
    } else {
        Some(title.chars().take(160).collect())
    }
}

fn href<'d>(node: Node<'d>) -> Option<&'d str> {
    match node {
        Node::Element(e) if e.name().local_part() == "a" => e.attribute_value("href"),
        Node::Attribute(a)
            if a.name().local_part() == "href"
                && a.parent().is_some_and(|e| e.name().local_part() == "a") =>
        {
            Some(a.value())
        }
        _ => None,
    }
}

fn join(page: &Url, raw: &str) -> Result<Url, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty()
        || trimmed.starts_with(['#', '?']) && trimmed.len() == 1
        || trimmed.len() > 2048
        || trimmed.contains('\\')
        || trimmed.chars().any(char::is_control)
    {
        return Err("kazumi_invalid_url".into());
    }
    let url = page.join(trimmed).map_err(|_| "kazumi_invalid_url")?;
    public_https(url.as_str())
}

fn link(base: &Url, page: &Url, raw: &str) -> Result<Url, String> {
    let url = join(page, raw)?;
    if url.origin() != base.origin() {
        return Err("kazumi_cross_origin_page".into());
    }
    Ok(url)
}

// 规则声明的入口 host → 允许其 api 请求落到的另一个 host。精确成对匹配，不放宽全局 link：
// xpath 结果页、章节链接、下载重定向仍走严格的同源校验。
const TRUSTED_API_PAIRS: [(&str, &str); 3] = [
    ("ani.girigirilove.com", "m3u8.girigirilove.com"),
    ("next.xifanacg.com", "api.xifanacg.com"),
    ("www.sorani.net", "api.sorani.cc"),
];

fn trusted_api_target(base: &Url, target: &Url) -> bool {
    let (Some(base_host), Some(target_host)) = (base.host_str(), target.host_str()) else {
        return false;
    };
    if base.scheme() != "https" || target.scheme() != "https"
        || base.port_or_known_default() != Some(443)
        || target.port_or_known_default() != Some(443)
    {
        return false;
    }
    TRUSTED_API_PAIRS.iter().any(|(b, t)| {
        base_host.eq_ignore_ascii_case(b) && target_host.eq_ignore_ascii_case(t)
    })
}

// 仅用于 api 模式的目标 URL：同源放行，或命中上面授信的 host 对才放行。
fn link_api_target(base: &Url, page: &Url, raw: &str) -> Result<Url, String> {
    let url = join(page, raw)?;
    if url.origin() == base.origin() || trusted_api_target(base, &url) {
        Ok(url)
    } else {
        Err("kazumi_cross_origin_page".into())
    }
}

pub(crate) fn parse_search(rule: &Rule, id: &str, page: &Url, bytes: &[u8]) -> Result<Vec<Show>, String> {
    let base = rule.base()?;
    if page.origin() != base.origin() && !trusted_api_target(&base, page) {
        return Err("kazumi_cross_origin_page".into());
    }
    if bytes.len() > MAX_PAGE_BYTES { return Err("kazumi_page_too_large".into()); }
    let entries = if let Some(api) = &rule.search_api {
        api.results(&base, bytes, rule.chapter_api.is_some())?
    } else {
        let package = dom_from(bytes)?;
        let doc = package.as_document();
        let results = compile_with(&rule.search_list, false, true)?;
        let titles = compile_with(&rule.search_name, true, true)?;
        let links = compile_with(&rule.search_result, true, true)?;
        let rows = evaluate(&results, doc.root().into(), MAX_SHOWS_PER_RULE * 2)?;
        let mut entries = Vec::new();
        for &result in &rows {
            if result.element().is_none() { continue; }
            let name = evaluate(&titles, result, 8)?.iter().find_map(|node| title(&node.string_value()));
            let url = evaluate(&links, result, 8)?.iter().find_map(|node| href(*node)
                .and_then(|value| link(&base, page, value).ok()))
                .or_else(|| href(result).and_then(|value| link(&base, page, value).ok()));
            if let (Some(name), Some(url)) = (name, url) { entries.push((name, url.into())); }
        }
        if !rows.is_empty() && entries.is_empty() { return Err("kazumi_search_response".into()); }
        entries
    };
    let mut seen = HashSet::new();
    Ok(entries.into_iter().filter(|(_, url)| url.as_str().len() <= MAX_SHOW_URL && seen.insert(url.clone()))
        .take(MAX_SHOWS_PER_RULE).map(|(name, url)| Show {
            key: format!("kazumi:{id}:{}", URL_SAFE_NO_PAD.encode(&url)),
            title: name,
            season: 1,
            source_names: vec![rule.name.clone()],
            episodes: Vec::new(),
        }).collect())
}

pub(crate) fn source_id(key: &str) -> Result<&str, String> {
    let (id, encoded) = key
        .strip_prefix("kazumi:")
        .and_then(|key| key.split_once(':'))
        .ok_or("invalid_show_key")?;
    if id.len() != 64
        || !id.bytes().all(|b| b.is_ascii_hexdigit())
        || encoded.is_empty()
        || encoded.len() > (MAX_SHOW_URL + 3) * 4 / 3 + 4
        || !encoded
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-'))
    {
        return Err("invalid_show_key".into());
    }
    Ok(id)
}

fn show_source(rule: &Rule, id: &str, key: &str) -> Result<String, String> {
    if source_id(key)? != id {
        return Err("invalid_show_key".into());
    }
    let (_, encoded) = key.rsplit_once(':').ok_or("invalid_show_key")?;
    let decoded = URL_SAFE_NO_PAD
        .decode(encoded)
        .map_err(|_| "invalid_show_key")?;
    let raw = std::str::from_utf8(&decoded).map_err(|_| "invalid_show_key")?;
    if let Some(bare) = raw.strip_prefix("id:") {
        if rule.chapter_api.is_some() && search_api::usable_source(bare) { return Ok(bare.into()); }
        return Err("invalid_show_key".into());
    }
    let url = public_https(raw)?;
    if raw.len() > MAX_SHOW_URL || url.as_str() != raw || url.origin() != rule.base()?.origin() {
        return Err("invalid_show_key".into());
    }
    Ok(raw.into())
}

fn episode_key(show_key: &str, url: &Url) -> String {
    format!("{show_key}/ep:{}", digest(url.as_str()))
}

pub(crate) fn chapter_target(rule: &Rule, id: &str, key: &str) -> Result<(Url, bool, RequestData), String> {
    let source = show_source(rule, id, key)?;
    if let Some(api) = &rule.chapter_api {
        let (url, request) = api.plan(&rule.base()?, &source)?;
        Ok((url, true, rule.with_rule_headers(request)))
    } else {
        Ok((public_https(&source)?, false, rule.with_rule_headers(RequestData::default())))
    }
}

pub(crate) fn parse_chapters(rule: &Rule, id: &str, key: &str, page: &Url, bytes: &[u8], episode_filter: Option<&str>) -> Result<Show, String> {
    if bytes.len() > MAX_PAGE_BYTES { return Err("kazumi_page_too_large".into()); }
    if let Some(api) = &rule.chapter_api {
        let source = show_source(rule, id, key)?;
        let mut seen = HashSet::new();
        let episodes: Vec<_> = api.episodes(&rule.base()?, page, &source, bytes)?.into_iter()
            .filter(|(_, url, _, _)| seen.insert(url.clone()))
            .map(|(name, url, number, road)| Episode {
                key: episode_key(key, &url), show_key: key.to_owned(), show_title: rule.name.clone(), number: number as u32,
                title: Some(name), road_index: Some(road as u8), variants: vec![Variant { source_id: id.to_owned(), source_name: rule.name.clone(),
                    media_url: String::new(), page_url: Some(url.into()), media_type: None,
                    user_agent: rule.user_agent.clone(), referer: rule.referer.clone() }],
                use_legacy_parser: rule.use_legacy_parser,
            }).collect();
        if episodes.is_empty() { return Err("kazumi_no_episodes".into()); }
        return Ok(Show { key: key.to_owned(), title: rule.name.clone(), season: 1,
            source_names: vec![rule.name.clone()], episodes });
    }
    let package = dom_from(bytes)?;
    let root: Node<'_> = package.as_document().root().into();
    let show_title = ["//h1", "//title"]
        .into_iter()
        .find_map(|path| {
            evaluate(&compile(path, false).ok()?, root, 1)
                .ok()?
                .first()
                .and_then(|node| title(&node.string_value()))
        })
        .unwrap_or_else(|| rule.name.clone());
    let roads = if rule.chapter_roads == "//" {
        vec![root]
    } else {
        evaluate(&compile(&rule.chapter_roads, false)?, root, 8)?
    };
    let result_path = compile(&rule.chapter_result, true)?;
    let mut grouped = Vec::new();
    let mut seen = HashSet::new();
    for (road_index, road) in roads.into_iter().enumerate() {
        let mut episodes = Vec::new();
        let mut road_count = 0;
        if road.element().is_none() && road != root {
            continue;
        }
        for node in evaluate(&result_path, road, MAX_EPISODES * 2)? {
            let Some(target) = href(node).and_then(|href| chapter_link(page, page, href).ok()) else {
                continue;
            };
            if &target == page || !seen.insert(target.clone()) {
                continue;
            }
            road_count += 1;
            let candidate_key = episode_key(key, &target);
            if episode_filter.is_some_and(|wanted| wanted != candidate_key) {
                if road_count == MAX_EPISODES { break; }
                continue;
            }
            let display_node = node
                .attribute()
                .and_then(|a| a.parent())
                .map_or(node, Into::into);
            let label = title(&display_node.string_value());
            episodes.push(Episode {
                key: candidate_key,
                show_key: key.to_owned(),
                show_title: show_title.clone(),
                number: label.as_deref().and_then(explicit_episode_number).unwrap_or(0),
                title: label,
                road_index: Some((road_index + 1) as u8),
                variants: vec![Variant {
                    source_id: id.to_owned(),
                    source_name: rule.name.clone(),
                    media_url: String::new(),
                    page_url: Some(target.into()),
                    media_type: None,
                    user_agent: rule.user_agent.clone(), referer: rule.referer.clone(),
                }],
                use_legacy_parser: rule.use_legacy_parser,
            });
            if episode_filter.is_some() || road_count == MAX_EPISODES { break; }
        }
        if !episodes.is_empty() { grouped.push(episodes); }
        if episode_filter.is_some() && !grouped.is_empty() { break; }
    }
    if seen.is_empty() {
        return Err("kazumi_no_episodes".into());
    }
    // Share the list budget between nonempty roads, then keep each road's page order.
    let mut sizes = vec![0; grouped.len()];
    let mut remaining = MAX_EPISODES;
    while remaining > 0 {
        let before = remaining;
        for (road, size) in grouped.iter().zip(&mut sizes) {
            if *size < road.len() {
                *size += 1;
                remaining -= 1;
                if remaining == 0 { break; }
            }
        }
        if before == remaining { break; }
    }
    let episodes = grouped.into_iter().zip(sizes).flat_map(|(road, size)| road.into_iter().take(size)).collect();
    Ok(Show {
        key: key.to_owned(),
        title: show_title,
        season: 1,
        source_names: vec![rule.name.clone()],
        episodes,
    })
}

fn explicit_episode_number(label: &str) -> Option<u32> {
    // 从带字的集名里抽集号，同时保证歧义 label 不乱抽：
    //  - 「第N集/话/話」可带后缀（第01话 启程）
    //  - 「EP/Episode N」可带后缀（EP03 终章）；Special 1 不含 ep，不会命中
    //  - 行首数字 + 空白 + 标题（02 战斗）；「1.5」数字后是点，不匹配
    //  - 整串纯数字（1 / 300）
    // 优先级从强到弱，命中即返回，避免一个 label 被多种模式重复解读。
    static CJK: OnceLock<Regex> = OnceLock::new();
    static EP: OnceLock<Regex> = OnceLock::new();
    static LEADING: OnceLock<Regex> = OnceLock::new();
    static PLAIN: OnceLock<Regex> = OnceLock::new();
    let parse = |re: &Regex, s: &str| -> Option<u32> {
        re.captures(s)?.get(1)?.as_str().parse::<u32>().ok().filter(|n| *n > 0)
    };
    if let Some(n) = parse(CJK.get_or_init(|| Regex::new(
        r"第\s*([0-9]{1,5})\s*[集话話]",
    ).expect("static cjk episode pattern")), label) { return Some(n); }
    if let Some(n) = parse(EP.get_or_init(|| Regex::new(
        r"(?i)\bep(?:isode)?\.?\s*([0-9]{1,5})\b",
    ).expect("static ep episode pattern")), label) { return Some(n); }
    if let Some(n) = parse(LEADING.get_or_init(|| Regex::new(
        r"^([0-9]{1,5})\s+\S",
    ).expect("static leading episode pattern")), label) { return Some(n); }
    parse(PLAIN.get_or_init(|| Regex::new(
        r"^([0-9]{1,5})$",
    ).expect("static plain episode pattern")), label)
}

pub(crate) fn media_type(url: &Url) -> Option<&'static str> {
    let path = url.path().to_ascii_lowercase();
    if path.ends_with(".mp4") { Some("mp4") }
    else if path.ends_with(".m3u8") { Some("hls") }
    else { None }
}

fn chapter_link(base: &Url, page: &Url, raw: &str) -> Result<Url, String> {
    let url = join(page, raw)?;
    if url.origin() == base.origin() || media_type(&url).is_some() { Ok(url) }
    else { Err("kazumi_cross_origin_page".into()) }
}

pub(crate) fn media_target(rule: &Rule, episode: &Episode) -> Result<Url, String> {
    let id = source_id(&episode.show_key)?;
    show_source(rule, id, &episode.show_key)?;
    let [variant] = episode.variants.as_slice() else {
        return Err("invalid_episode_key".into());
    };
    if variant.source_id != id {
        return Err("invalid_episode_key".into());
    }
    let target = public_https(variant.page_url.as_deref().ok_or("invalid_episode_key")?)?;
    if (media_type(&target).is_none() && target.origin() != rule.base()?.origin()) || episode.key != episode_key(&episode.show_key, &target) {
        return Err("invalid_episode_key".into());
    }
    Ok(target)
}

pub(crate) fn media_mime(value: &str) -> Option<&'static str> {
    match value.split(';').next()?.trim().to_ascii_lowercase().as_str() {
        "video/mp4" => Some("mp4"),
        "application/vnd.apple.mpegurl" | "application/x-mpegurl" | "audio/mpegurl" | "audio/x-mpegurl" => Some("hls"),
        _ => None,
    }
}

pub(crate) fn parse_media(episode: Episode, target: &Url, body: Option<&[u8]>) -> Result<Episode, String> {
    parse_media_response(episode, target, body, None)
}

pub(crate) fn parse_media_response(mut episode: Episode, target: &Url, body: Option<&[u8]>, response_kind: Option<&'static str>) -> Result<Episode, String> {
    let candidates = if let Some(kind) = response_kind.or_else(|| media_type(target)) {
        vec![(target.clone(), kind)]
    } else {
        let body = body.ok_or("kazumi_unsupported_media")?;
        let html = parse_html(body)?;
        let select = Selector::parse("video[src], video source[src]").expect("static media selector");
        let mut seen = HashSet::new();
        let mut tags = html.select(&select).take(32).filter(|element| {
            !element.ancestors().filter_map(ElementRef::wrap)
                .any(|e| matches!(e.value().name(), "template" | "noscript"))
        }).peekable();
        let has_standard_tag = tags.peek().is_some();
        let tag_candidates = tags.filter_map(|element| {
            let source = element.value();
            let url = join(target, source.attr("src")?).ok()?;
            let mime = source.attr("type").map(str::trim).filter(|value| !value.is_empty());
            let kind = match mime {
                None => media_type(&url)?,
                Some(value) if value.split(';').next().unwrap_or("").trim().eq_ignore_ascii_case("application/octet-stream") => media_type(&url)?,
                Some(value) => media_mime(value)?,
            };
            if seen.insert(url.clone()) { Some((url, kind)) } else { None }
        }).take(6).collect::<Vec<_>>();
        if !tag_candidates.is_empty() {
            tag_candidates
        } else if has_standard_tag {
            // 有标准 video/source 标签但地址都不合法：保持原有错误码语义。
            Vec::new()
        } else {
            // 完全没有标准标签：缺站方明确的外部播放器接口契约，停用脚本猜测式回退。
            // 不扫描任意脚本对象、不按字段/后缀猜媒体，明确报不支持。
            return Err("kazumi_media_no_standard_tags".into());
        }
    };
    if candidates.is_empty() { return Err("kazumi_media_candidates_filtered".into()); }
    let source = episode.variants.first().ok_or("invalid_episode_key")?;
    episode.variants = candidates.into_iter().enumerate().map(|(index, (media, kind))| Variant {
        source_id: if index == 0 { source.source_id.clone() } else { format!("{}-stream-{}", source.source_id, index + 1) },
        source_name: if index == 0 { source.source_name.clone() } else { format!("{} · {}", source.source_name, index + 1) },
        media_url: media.into(),
        page_url: None,
        media_type: Some(kind.into()),
        user_agent: source.user_agent.clone(), referer: source.referer.clone(),
    }).collect();
    Ok(episode)
}
