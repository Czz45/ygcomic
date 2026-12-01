use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::BTreeMap;
use url::Url;

use super::{link, link_api_target, title};

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct SearchApi {
    request: ApiRequest,
    list_path: String,
    name_path: String,
    source_path: String,
    #[serde(default)]
    source_template: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ApiRequest {
    #[serde(default = "get")]
    method: String,
    url: String,
    #[serde(default)]
    query: BTreeMap<String, Value>,
    #[serde(default)]
    headers: BTreeMap<String, String>,
    #[serde(default)]
    body_type: String,
    #[serde(default)]
    body: Option<Value>,
}

fn get() -> String { "GET".into() }

#[derive(Default, Serialize)]
pub(crate) struct RequestData {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(crate) form: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(crate) body: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(crate) content_type: Option<&'static str>,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    pub(crate) headers: BTreeMap<String, String>,
}

impl RequestData {
    pub(crate) fn post(&self) -> Option<(&str, &str)> {
        self.body.as_deref().zip(self.content_type).or_else(||
            self.form.as_deref().map(|form| (form, "application/x-www-form-urlencoded")))
    }
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ChapterApi {
    request: ApiRequest,
    #[serde(default)]
    format: String,
    #[serde(default)]
    roads_path: String,
    #[serde(default)]
    road_name_path: String,
    #[serde(default)]
    episodes_path: String,
    #[serde(default)]
    episode_name_path: String,
    #[serde(default)]
    episode_url_path: String,
    #[serde(default)]
    road_names_path: String,
    #[serde(default)]
    road_episodes_path: String,
    #[serde(default = "road_separator")]
    road_separator: String,
    #[serde(default = "episode_separator")]
    episode_separator: String,
    #[serde(default = "field_separator")]
    field_separator: String,
    #[serde(default)]
    variables: BTreeMap<String, String>,
    episode_page: Option<PageTemplate>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct PageTemplate {
    url: String,
    #[serde(default)]
    query: BTreeMap<String, Value>,
}

fn road_separator() -> String { "$$$".into() }
fn episode_separator() -> String { "#".into() }
fn field_separator() -> String { "$".into() }

type Variables = BTreeMap<String, String>;
const INVALID: &str = "kazumi_unsupported_search_api";

impl ApiRequest {
    fn plan(&self, base: &Url, variables: &Variables) -> Result<(Url, RequestData), String> {
        let url = target(base, &self.url, &self.query, variables)?;
        let mut data = RequestData::default();
        for (name, value) in &self.headers {
            let name = name.to_ascii_lowercase();
            // 用户自提供的规则可携带其自有服务凭据（apikey/authorization）。这些头只用于
            // 加载该规则声明的入口，随请求发往 plan 的目标 host，不重放到其它服务。
            if !matches!(name.as_str(), "accept" | "accept-language" | "apikey" | "authorization")
                || value.is_empty() || value.len() > 160
                || !value.bytes().all(|b| b == b' ' || b.is_ascii_graphic()) || value.contains('@')
                || data.headers.insert(name, value.clone()).is_some() { return Err(INVALID.into()); }
        }
        if self.method.eq_ignore_ascii_case("GET") {
            if self.body.is_some() || !matches!(self.body_type.as_str(), "" | "none") { return Err(INVALID.into()); }
        } else if self.method.eq_ignore_ascii_case("POST") {
            let body = self.body.as_ref().ok_or(INVALID)?;
            let (encoded, content_type) = match self.body_type.as_str() {
                "json" if body.is_object() || body.is_array() => {
                    (serde_json::to_string(&json_body(body, variables, &mut 0, 0)?).map_err(|_| INVALID)?, "application/json")
                }
                "form" => {
                    let object = body.as_object().filter(|v| v.len() <= 24).ok_or(INVALID)?;
                    let mut form = url::form_urlencoded::Serializer::new(String::new());
                    for (k, v) in object {
                        if !field(k) { return Err(INVALID.into()); }
                        let value = scalar(v).filter(|s| s.len() <= 1024).ok_or(INVALID)?;
                        form.append_pair(k, &render(&value, variables, false)?);
                    }
                    (form.finish(), "application/x-www-form-urlencoded")
                }
                _ => return Err(INVALID.into()),
            };
            if encoded.len() > 16 * 1024 { return Err(INVALID.into()); }
            data.body = Some(encoded);
            data.content_type = Some(content_type);
        } else { return Err(INVALID.into()); }
        Ok((url, data))
    }

    fn interpolates(&self, token: &str) -> bool {
        self.url.contains(token) || self.query.values().any(|value| value_mentions(value, token))
            || self.body.as_ref().is_some_and(|v| value_mentions(v, token))
    }
}

fn value_mentions(value: &Value, token: &str) -> bool {
    match value {
        Value::String(value) => value.contains(token),
        Value::Array(values) => values.iter().any(|v| value_mentions(v, token)),
        Value::Object(values) => values.values().any(|v| value_mentions(v, token)),
        _ => false,
    }
}

fn json_body(value: &Value, vars: &Variables, nodes: &mut usize, depth: usize) -> Result<Value, String> {
    *nodes += 1;
    if depth > 6 || *nodes > 96 { return Err(INVALID.into()); }
    Ok(match value {
        Value::String(s) if s.len() <= 1024 => Value::String(render(s, vars, false)?),
        Value::String(_) => return Err(INVALID.into()),
        Value::Array(items) => Value::Array(items.iter().map(|v| json_body(v, vars, nodes, depth + 1)).collect::<Result<_, _>>()?),
        Value::Object(items) => Value::Object(items.iter().map(|(k, v)| {
            if !field(k) { return Err(INVALID.into()); }
            Ok((k.clone(), json_body(v, vars, nodes, depth + 1)?))
        }).collect::<Result<_, String>>()?),
        other => other.clone(),
    })
}

fn target(base: &Url, template: &str, query: &BTreeMap<String, Value>, variables: &Variables) -> Result<Url, String> {
    if template.len() > 1024 || query.len() > 12 { return Err(INVALID.into()); }
    let template = template.trim();
    if template.starts_with("//") || template.contains('\\') { return Err(INVALID.into()); }
    if let Some(rest) = template.strip_prefix("https://") {
        // Match the actual authority, with no empty host or template expansions.
        let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
        if authority.is_empty() || authority.contains('@') { return Err(INVALID.into()); }
    } else if template.split(['/', '?', '#']).next().is_some_and(|part| part.contains(':')) {
        return Err(INVALID.into());
    }
    let mut url = link_api_target(base, base, &render(template, variables, true)?)?;
    for (name, value) in query {
        if !field(name) { return Err(INVALID.into()); }
        let value = scalar(value).filter(|s| s.len() <= 1024).ok_or(INVALID)?;
        let rendered = render(&value, variables, false)?;
        url.query_pairs_mut().append_pair(name, &rendered);
    }
    link_api_target(base, base, url.as_str())
}

fn render(template: &str, variables: &Variables, encode: bool) -> Result<String, String> {
    // Prefer the longest known token; documented tokens may be followed by literal text.
    let mut out = String::new();
    let mut rest = template;
    while let Some(index) = rest.find('@') {
        out.push_str(&rest[..index]);
        rest = &rest[index+1..];
        let (name, value) = variables.iter().filter(|(name, _)| rest.starts_with(name.as_str()))
            .max_by_key(|(name, _)| name.len()).ok_or(INVALID)?;
        if encode { out.push_str(&component(value)); } else { out.push_str(value); }
        rest = &rest[name.len()..];
    }
    out.push_str(rest);
    Ok(out)
}

fn component(value: &str) -> String {
    let mut out = String::new();
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || b"-._~".contains(&byte) { out.push(byte as char); }
        else { out.push_str(&format!("%{byte:02X}")); }
    }
    out
}

pub(super) fn usable_source(value: &str) -> bool {
    !value.is_empty() && value.len() <= 768 && !matches!(value, "." | "..") && !value.chars().any(char::is_control)
}

impl SearchApi {
    pub fn validate(&self, base: &Url, api_chapters: bool) -> Result<(), String> {
        self.plan(base, "YGQUERYMARKER")?;
        if !self.request.interpolates("@keyword") {
            return Err(INVALID.into());
        }
        for selector in [&self.list_path, &self.name_path, &self.source_path] { path(selector)?; }
        if !self.source_template.is_empty() {
            if !self.source_template.contains("@source") { return Err(INVALID.into()); }
            self.source_url(base, "sample")?;
        } else if !api_chapters {
            // Full or relative URLs in sourcePath can be passed straight to XPath chapters.
        }
        Ok(())
    }

    fn source_url(&self, base: &Url, value: &str) -> Result<Url, String> {
        if self.source_template.is_empty() { link(base, base, value) }
        else { target(base, &self.source_template, &BTreeMap::new(), &Variables::from([("source".into(), value.into())])) }
    }

    pub fn plan(&self, base: &Url, query: &str) -> Result<(Url, RequestData), String> {
        self.request.plan(base, &Variables::from([("keyword".into(), query.into())]))
    }

    pub fn results(&self, base: &Url, bytes: &[u8], api_chapters: bool) -> Result<Vec<(String, String)>, String> {
        let root = json(bytes, "kazumi_search_response")?;
        let rows = list(&root, &self.list_path, super::MAX_SHOWS_PER_RULE * 2)?;
        let mut found = Vec::new();
        for &item in &rows {
            let Some(name) = one(item, &self.name_path)?.and_then(Value::as_str).and_then(title) else { continue; };
            let Some(source) = one(item, &self.source_path)?.and_then(scalar).filter(|s| usable_source(s)) else { continue; };
            if api_chapters && self.source_template.is_empty() { found.push((name, format!("id:{source}"))); }
            else if let Ok(url) = self.source_url(base, &source) { found.push((name, url.into())); }
        }
        if !rows.is_empty() && found.is_empty() { return Err("kazumi_search_response".into()); }
        Ok(found)
    }
}

impl ChapterApi {
    pub fn validate(&self, base: &Url) -> Result<(), String> {
        if self.variables.len() > 12 { return Err(INVALID.into()); }
        self.plan(base, "sample")?;
        match self.format.as_str() {
            "" | "nested" => {
                if self.episode_url_path.is_empty() && self.episode_page.is_none() { return Err(INVALID.into()); }
                for selector in [&self.roads_path, &self.episodes_path, &self.episode_name_path] { path(selector)?; }
                for selector in [&self.road_name_path, &self.episode_url_path] {
                    if !selector.is_empty() { path(selector)?; }
                }
            }
            "delimited" => {
                path(&self.road_episodes_path)?;
                if !self.road_names_path.is_empty() { path(&self.road_names_path)?; }
                for sep in [&self.road_separator, &self.episode_separator, &self.field_separator] {
                    if sep.is_empty() || sep.len() > 16 || sep.chars().any(char::is_control) { return Err(INVALID.into()); }
                }
                if self.road_separator == self.episode_separator || self.road_separator == self.field_separator
                    || self.episode_separator == self.field_separator { return Err(INVALID.into()); }
            }
            _ => return Err(INVALID.into()),
        }
        let mut vars = episode_vars("sample", "public", 0, 0);
        for (name, selector) in &self.variables {
            if !field(name) || vars.contains_key(name) { return Err(INVALID.into()); }
            path(selector)?;
            vars.insert(name.clone(), "sample".into());
        }
        if let Some(page) = &self.episode_page { target(base, &page.url, &page.query, &vars)?; }
        Ok(())
    }

    pub fn plan(&self, base: &Url, source: &str) -> Result<(Url, RequestData), String> {
        if !usable_source(source) { return Err("invalid_show_key".into()); }
        self.request.plan(base, &Variables::from([("source".into(), source.into())]))
    }

    /// 返回 (名称, 入口URL, 集号, 线路序号)；线路序号从 1 起，保留原始线路身份，
    /// 供上层按线路分组选集，避免用合并后的列表位置猜集号。
    pub fn episodes(&self, base: &Url, page_url: &Url, source: &str, bytes: &[u8]) -> Result<Vec<(String, Url, usize, usize)>, String> {
        let root = json(bytes, "kazumi_chapter_response")?;

        let mut variables = Variables::new();
        for (name, selector) in &self.variables {
            if let Some(value) = one(&root, selector)?.and_then(scalar).filter(|s| usable_source(s)) {
                variables.insert(name.clone(), value);
            }
        }
        if self.format == "delimited" {
            let payload = one(&root, &self.road_episodes_path)?.and_then(Value::as_str)
                .ok_or("kazumi_chapter_response")?;
            let names = if self.road_names_path.is_empty() { None } else {
                one(&root, &self.road_names_path)?.and_then(Value::as_str)
            };
            let names: Vec<_> = names.unwrap_or("").split(&self.road_separator).take(8).collect();
            let roads: Vec<_> = payload.split(&self.road_separator).take(8).collect();
            let mut result = Vec::new();
            for (r, road) in roads.iter().enumerate() {
                let road_name = names.get(r).and_then(|name| title(name));
                for (e, record) in road.split(&self.episode_separator).take(super::MAX_EPISODES).enumerate() {
                    let Some((name, raw)) = record.split_once(&self.field_separator) else { continue; };
                    let Some(name) = title(name) else { continue; };
                    let raw = raw.trim();
                    if !usable_source(raw) || raw.eq_ignore_ascii_case("protected") { continue; }
                    let playback = if let Some(page) = &self.episode_page {
                        let mut vars = episode_vars(source, raw, r, e);
                        vars.extend(variables.clone());
                        target(base, &page.url, &page.query, &vars).ok()
                    } else { super::chapter_link(base, page_url, raw).ok() };
                    if let Some(url) = playback {
                        let name = if roads.len() > 1 { format!("{} · {name}", road_name.as_deref().unwrap_or("Route")) } else { name };
                        result.push((name, url, e + 1, r + 1));
                        if result.len() == super::MAX_EPISODES { return Ok(result); }
                    }
                }
            }
            return Ok(result);
        }
        let roads = list(&root, &self.roads_path, 8)?;
        let mut result = Vec::new();
        for (r, road) in roads.iter().enumerate() {
            let road_name = if self.road_name_path.is_empty() { None }
                else { one(road, &self.road_name_path)?.and_then(Value::as_str).and_then(title) };
            for (e, episode) in list(road, &self.episodes_path, super::MAX_EPISODES)?.into_iter().enumerate() {
                let episode_name = one(episode, &self.episode_name_path)?.and_then(Value::as_str).and_then(title)
                    .unwrap_or_else(|| (e+1).to_string());
                let raw_url = if self.episode_url_path.is_empty() { None }
                    else { one(episode, &self.episode_url_path)?.and_then(Value::as_str).filter(|s| !s.eq_ignore_ascii_case("protected") && usable_source(s)) };
                let playback = if let Some(page) = &self.episode_page {
                    let mut vars = episode_vars(source, raw_url.unwrap_or(""), r, e);
                    if raw_url.is_none() { vars.remove("episodeUrl"); }
                    vars.extend(variables.clone());
                    target(base, &page.url, &page.query, &vars).ok()
                } else { raw_url.and_then(|raw| super::chapter_link(base, page_url, raw).ok()) };
                if let Some(url) = playback {
                    let display = if roads.len() > 1 { format!("{} · {episode_name}", road_name.as_deref().unwrap_or("Route")) } else { episode_name };
                    result.push((display, url, e+1, r+1));
                    if result.len() == super::MAX_EPISODES { return Ok(result); }
                }
            }
        }
        Ok(result)
    }
}

fn episode_vars(source: &str, url: &str, road: usize, episode: usize) -> Variables {
    Variables::from([
        ("source".into(), source.into()), ("episodeUrl".into(), url.into()),
        ("roadIndex".into(), road.to_string()), ("episodeIndex".into(), episode.to_string()),
        ("roadNumber".into(), (road+1).to_string()), ("episodeNumber".into(), (episode+1).to_string()),
    ])
}

fn json(bytes: &[u8], error: &str) -> Result<Value, String> {
    serde_json::from_slice(crate::kazumi::strip_bom(bytes)).map_err(|_| error.into())
}

fn field(name: &str) -> bool {
    !name.is_empty() && name.len() <= 64 && name.chars().all(|c| c.is_alphanumeric() || matches!(c, '_' | '-'))
}

enum Step<'a> { Field(&'a str), Index(usize), All }

fn path(mut raw: &str) -> Result<Vec<Step<'_>>, String> {
    if raw.len() > 256 { return Err(INVALID.into()); }
    raw = raw.strip_prefix('$').ok_or(INVALID)?;
    let mut steps = Vec::new();
    while !raw.is_empty() {
        if steps.len() >= 12 { return Err(INVALID.into()); }
        if let Some(rest) = raw.strip_prefix('.') {
            let end = rest.find(['.', '[']).unwrap_or(rest.len());
            let name = &rest[..end];
            if !field(name) { return Err(INVALID.into()); }
            steps.push(Step::Field(name));
            raw = &rest[end..];
        } else if let Some(rest) = raw.strip_prefix('[') {
            let (part, tail) = rest.split_once(']').ok_or(INVALID)?;
            steps.push(if part == "*" { Step::All }
                else if let Some(name) = part.strip_prefix('\'').and_then(|n| n.strip_suffix('\''))
                    .or_else(|| part.strip_prefix('"').and_then(|n| n.strip_suffix('"'))) {
                    if name.is_empty() || name.len() > 96 || name.chars().any(|c| c.is_control() || matches!(c, '\\' | '\'' | '"')) { return Err(INVALID.into()); }
                    Step::Field(name)
                } else if !part.is_empty() && part.bytes().all(|b| b.is_ascii_digit()) {
                    Step::Index(part.parse().map_err(|_| INVALID)?)
                } else { return Err(INVALID.into()); });
            raw = tail;
        } else { return Err(INVALID.into()); }
    }
    Ok(steps)
}

fn selected<'a>(root: &'a Value, selector: &str, cap: usize) -> Result<Vec<&'a Value>, String> {
    let mut nodes = vec![root];
    for step in path(selector)? {
        let mut next = Vec::new();
        for node in nodes {
            match step {
                Step::Field(name) => next.extend(node.get(name)),
                Step::Index(index) => next.extend(node.get(index)),
                Step::All => if let Some(items) = node.as_array() { next.extend(items.iter().take(cap - next.len())); },
            }
            if next.len() >= cap { break; }
        }
        nodes = next;
    }
    Ok(nodes)
}

fn one<'a>(root: &'a Value, selector: &str) -> Result<Option<&'a Value>, String> {
    let nodes = selected(root, selector, 2)?;
    Ok(if nodes.len() == 1 { nodes.first().copied() } else { None })
}

fn list<'a>(root: &'a Value, selector: &str, cap: usize) -> Result<Vec<&'a Value>, String> {
    if let Some(parent) = selector.strip_suffix("[*]") {
        let arrays = selected(root, parent, cap)?;
        if arrays.is_empty() || arrays.iter().any(|value| !value.is_array()) { return Err("kazumi_search_response".into()); }
        return Ok(arrays.into_iter().filter_map(Value::as_array).flatten().take(cap).collect());
    }
    let nodes = selected(root, selector, cap)?;
    if let [node] = nodes.as_slice() {
        if let Some(items) = node.as_array() { return Ok(items.iter().take(cap).collect()); }
    }
    Ok(nodes)
}

fn scalar(source: &Value) -> Option<String> {
    match source {
        Value::String(value) => Some(value.clone()),
        Value::Number(num) if num.is_i64() || num.is_u64() => Some(num.to_string()),
        Value::Bool(value) => Some(value.to_string()),
        _ => None,
    }
}
