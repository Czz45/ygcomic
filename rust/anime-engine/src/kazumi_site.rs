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

const MAX_RULE_BYTES: usize = 64 * 1024;
const MAX_PAGE_BYTES: usize = 1024 * 1024;
const MAX_NODES: usize = 16_000;
const MAX_SHOWS_PER_RULE: usize = 30;
const MAX_EPISODES: usize = 300;
const MAX_SHOW_URL: usize = 768;
type Loader<'a> = dyn Fn(&Url) -> Result<Vec<u8>, String> + Sync + 'a;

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
    chapter_mode: String,
    #[serde(default)]
    use_post: bool,
    #[serde(default)]
    use_legacy_parser: bool,
    use_native_player: Option<bool>,
    #[serde(default)]
    ad_blocker: bool,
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
        if input.category != "anime"
            || !matches!(input.api.parse::<u8>(), Ok(1..=9))
            || !xpath(&input.search_mode)
            || !xpath(&input.chapter_mode)
            || input.use_post
            || input.use_legacy_parser
            || input.use_native_player == Some(false)
            || input.ad_blocker
            || input.anti_crawler_enabled
            || input
                .anti_crawler_config
                .as_ref()
                .and_then(|v| v.get("enabled"))
                .and_then(|v| v.as_bool())
                == Some(true)
            || !input.referer.trim().is_empty()
            || !input.user_agent.trim().is_empty()
        {
            return Err("kazumi_unsupported_rule".into());
        }
        let rule = Self {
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
        };
        rule.validate()?;
        Ok(rule)
    }

    pub(crate) fn validate(&self) -> Result<(), String> {
        if !slug(&self.name, 64) || !release_label(&self.version) {
            return Err("kazumi_invalid_rule".into());
        }
        self.query_url("test")?;
        compile(&self.search_list, false)?;
        compile(&self.search_name, true)?;
        compile(&self.search_result, true)?;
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

    fn query_url(&self, query: &str) -> Result<Url, String> {
        if self.search_url.len() > 1024 || self.search_url.matches("@keyword").count() != 1 {
            return Err("kazumi_unsupported_rule".into());
        }
        let escaped: String = url::form_urlencoded::byte_serialize(query.as_bytes()).collect();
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
    static GRAMMAR: OnceLock<Regex> = OnceLock::new();
    let grammar = GRAMMAR.get_or_init(|| {
        let name = r"[A-Za-z_][A-Za-z0-9_-]*";
        let literal = r#"(?:'[^'\r\n]{0,80}'|"[^"\r\n]{0,80}")"#;
        let predicate = format!(r"(?:\[(?:[1-9][0-9]{{0,2}}|@{name}(?:\s*=\s*{literal})?|contains\(\s*@{name}\s*,\s*{literal}\s*\))\])?");
        let step = format!(r"(?:{name}|\*){predicate}");
        Regex::new(&format!(r"^(?:\.?//|\.?/)?{step}(?:/{step}){{0,20}}(?:/@{name}|/text\(\))?$")).expect("static XPath grammar")
    });
    if raw.len() > 480 || !grammar.is_match(raw) {
        return Err("kazumi_unsupported_selector".into());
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

pub(crate) fn search(
    rule: &Rule,
    id: &str,
    query: &str,
    load: &Loader<'_>,
) -> Result<Vec<Show>, String> {
    let base = rule.base()?;
    let request = rule.query_url(query)?;
    let package = dom_from(&load(&request)?)?;
    let doc = package.as_document();
    let results = compile(&rule.search_list, false)?;
    let titles = compile(&rule.search_name, true)?;
    let links = compile(&rule.search_result, true)?;
    let mut seen = HashSet::new();
    let mut shows = Vec::new();
    for result in evaluate(&results, doc.root().into(), MAX_SHOWS_PER_RULE * 2)? {
        if result.element().is_none() {
            continue;
        }
        let name = evaluate(&titles, result, 1)?
            .first()
            .and_then(|node| title(&node.string_value()));
        let url = evaluate(&links, result, 1)?
            .first()
            .and_then(|node| href(*node))
            .and_then(|value| link(&base, &request, value).ok());
        let (Some(name), Some(url)) = (name, url) else {
            continue;
        };
        if url.as_str().len() > MAX_SHOW_URL || !seen.insert(url.clone()) {
            continue;
        }
        shows.push(Show {
            key: format!("kazumi:{id}:{}", URL_SAFE_NO_PAD.encode(url.as_str())),
            title: name,
            season: 1,
            source_names: vec![rule.name.clone()],
            episodes: Vec::new(),
        });
        if shows.len() == MAX_SHOWS_PER_RULE {
            break;
        }
    }
    Ok(shows)
}

pub(crate) fn source_id(key: &str) -> Result<&str, String> {
    let (id, encoded) = key
        .strip_prefix("kazumi:")
        .and_then(|key| key.split_once(':'))
        .ok_or("invalid_show_key")?;
    if id.len() != 64
        || !id.bytes().all(|b| b.is_ascii_hexdigit())
        || encoded.is_empty()
        || encoded.len() > MAX_SHOW_URL * 4 / 3 + 4
        || !encoded
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-'))
    {
        return Err("invalid_show_key".into());
    }
    Ok(id)
}

fn show_url(rule: &Rule, id: &str, key: &str) -> Result<Url, String> {
    if source_id(key)? != id {
        return Err("invalid_show_key".into());
    }
    let (_, encoded) = key.rsplit_once(':').ok_or("invalid_show_key")?;
    let decoded = URL_SAFE_NO_PAD
        .decode(encoded)
        .map_err(|_| "invalid_show_key")?;
    let raw = std::str::from_utf8(&decoded).map_err(|_| "invalid_show_key")?;
    let url = public_https(raw)?;
    if raw.len() > MAX_SHOW_URL || url.as_str() != raw || url.origin() != rule.base()?.origin() {
        return Err("invalid_show_key".into());
    }
    Ok(url)
}

fn episode_key(show_key: &str, url: &Url) -> String {
    format!("{show_key}/ep:{}", digest(url.as_str()))
}

pub(crate) fn locate(rule: &Rule, id: &str, key: &str, load: &Loader<'_>) -> Result<Show, String> {
    let page = show_url(rule, id, key)?;
    let package = dom_from(&load(&page)?)?;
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
    let mut episodes = Vec::new();
    for road in roads {
        if road.element().is_none() && road != root {
            continue;
        }
        let mut seen = HashSet::new();
        for node in evaluate(&result_path, road, MAX_EPISODES * 2)? {
            let Some(target) = href(node).and_then(|href| link(&page, &page, href).ok()) else {
                continue;
            };
            if target == page || !seen.insert(target.clone()) {
                continue;
            }
            let display_node = node
                .attribute()
                .and_then(|a| a.parent())
                .map_or(node, Into::into);
            episodes.push(Episode {
                key: episode_key(key, &target),
                show_key: key.to_owned(),
                show_title: show_title.clone(),
                number: (episodes.len() + 1) as u32,
                title: title(&display_node.string_value()),
                variants: vec![Variant {
                    source_id: id.to_owned(),
                    source_name: rule.name.clone(),
                    media_url: String::new(),
                    page_url: Some(target.into()),
                }],
            });
            if episodes.len() == MAX_EPISODES {
                break;
            }
        }
        if !episodes.is_empty() {
            break;
        } // Roads are not a trustworthy episode identity mapping.
    }
    if episodes.is_empty() {
        return Err("kazumi_no_episodes".into());
    }
    Ok(Show {
        key: key.to_owned(),
        title: show_title,
        season: 1,
        source_names: vec![rule.name.clone()],
        episodes,
    })
}

fn direct_mp4(url: &Url) -> bool {
    url.path().to_ascii_lowercase().ends_with(".mp4")
}

pub(crate) fn resolve(
    rule: &Rule,
    mut episode: Episode,
    load: &Loader<'_>,
) -> Result<Episode, String> {
    let id = source_id(&episode.show_key)?;
    let show = show_url(rule, id, &episode.show_key)?;
    let [variant] = episode.variants.as_mut_slice() else {
        return Err("invalid_episode_key".into());
    };
    if variant.source_id != id {
        return Err("invalid_episode_key".into());
    }
    let target = public_https(variant.page_url.as_deref().ok_or("invalid_episode_key")?)?;
    if target.origin() != show.origin() || episode.key != episode_key(&episode.show_key, &target) {
        return Err("invalid_episode_key".into());
    }
    let media = if direct_mp4(&target) {
        target
    } else {
        let html = parse_html(&load(&target)?)?;
        let select =
            Selector::parse("video[src], video source[src]").expect("static media selector");
        html.select(&select)
            .take(32)
            .find_map(|element| {
                if element
                    .ancestors()
                    .filter_map(ElementRef::wrap)
                    .any(|e| matches!(e.value().name(), "template" | "noscript"))
                {
                    return None;
                }
                let source = element.value();
                if source.attr("type").is_some_and(|mime| {
                    !mime
                        .split(';')
                        .next()
                        .is_some_and(|part| part.trim().eq_ignore_ascii_case("video/mp4"))
                }) {
                    return None;
                }
                join(&target, source.attr("src")?).ok().filter(direct_mp4)
            })
            .ok_or("kazumi_unsupported_media")?
    };
    variant.media_url = media.into();
    variant.page_url = None;
    Ok(episode)
}
