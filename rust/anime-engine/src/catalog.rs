mod peertube;

use serde::{Deserialize, Serialize};
use std::{
    collections::{BTreeMap, HashMap, HashSet},
    io::Read,
    thread,
    time::Duration,
};
use url::{Host, Url};

pub const MAX_CATALOG_BYTES: usize = 2 * 1024 * 1024;
const MAX_SHOWS: usize = 2000;
const MAX_EPISODES: usize = 300;
const MAX_RESULTS: usize = 60;

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct SourceConfig {
    version: u8,
    sources: Vec<SourceDefinition>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct SourceDefinition {
    id: String,
    name: String,
    #[serde(flatten)]
    input: SourceInput,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
enum SourceInput {
    HttpsCatalog {
        url: String,
    },
    InlineCatalog {
        shows: Vec<CatalogShow>,
    },
    #[serde(rename = "peertube")]
    PeerTube {
        base_url: String,
        shows: Vec<peertube::MappedShow>,
    },
}

#[derive(Clone, Copy)]
enum Lookup<'a> {
    Search(&'a str),
    Episode(&'a str),
    Show(&'a str),
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct CatalogShow {
    id: String,
    title: String,
    season: u16,
    external_id: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    aliases: Vec<String>,
    episodes: Vec<CatalogEpisode>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct CatalogEpisode {
    id: String,
    number: u32,
    title: Option<String>,
    match_id: Option<String>,
    media_url: String,
}

#[derive(Deserialize)]
struct RemoteCatalog {
    version: u8,
    shows: Vec<CatalogShow>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct SearchResult {
    pub available_sources: Vec<String>,
    pub problems: Vec<SourceProblem>,
    pub shows: Vec<Show>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct SourceProblem {
    pub source_id: String,
    pub source_name: String,
    pub code: String,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Show {
    pub key: String,
    pub title: String,
    pub season: u16,
    pub source_names: Vec<String>,
    pub episodes: Vec<Episode>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Episode {
    pub key: String,
    pub show_key: String,
    pub show_title: String,
    pub number: u32,
    pub title: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub road_index: Option<u8>,
    pub variants: Vec<Variant>,
    #[serde(default)]
    pub use_legacy_parser: bool,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Variant {
    pub source_id: String,
    pub source_name: String,
    pub media_url: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub page_url: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub media_type: Option<String>,
    // b/301: rule-level UA/Referer carried through to the media layer (controlled passthrough).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub user_agent: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub referer: Option<String>,
}

impl SourceConfig {
    pub fn parse(raw: &str) -> Result<Self, String> {
        if raw.len() > MAX_CATALOG_BYTES {
            return Err("config_too_large".into());
        }
        let config: Self = serde_json::from_str(raw).map_err(|_| "invalid_config")?;
        config.validate()?;
        Ok(config)
    }

    pub fn import(current: Option<&Self>, incoming: &str) -> Result<Self, String> {
        let incoming = Self::parse(incoming.trim_start_matches('\u{feff}'))?;
        let Some(current) = current else {
            return Ok(incoming);
        };
        current.validate()?;
        let mut next = current.clone();
        for source in incoming.sources {
            if let Some(old) = next.sources.iter_mut().find(|old| old.id == source.id) {
                *old = source;
            } else if next.sources.len() == 2 {
                return Err("too_many_sources".into());
            } else {
                next.sources.push(source);
            }
        }
        next.validate()?;
        if serde_json::to_vec(&next)
            .map_err(|_| "invalid_config")?
            .len()
            > MAX_CATALOG_BYTES
        {
            return Err("config_too_large".into());
        }
        Ok(next)
    }

    pub fn source_count(&self) -> usize {
        self.sources.len()
    }

    pub fn verify_two_remote_catalogs(&self) -> Result<(), String> {
        self.validate()?;
        let urls: HashSet<_> = self
            .sources
            .iter()
            .filter_map(|s| match &s.input {
                SourceInput::HttpsCatalog { url } => https_url(url).ok(),
                SourceInput::PeerTube { base_url, .. } => peertube::base_url(base_url).ok(),
                SourceInput::InlineCatalog { .. } => None,
            })
            .collect();
        if urls.len() == 2 {
            Ok(())
        } else {
            Err("gate_requires_two_distinct_https_catalogs".into())
        }
    }

    pub fn validate(&self) -> Result<(), String> {
        if self.version != 1 || !(1..=2).contains(&self.sources.len()) {
            return Err("invalid_config_version_or_source_count".into());
        }
        let mut ids = HashSet::new();
        for source in &self.sources {
            if !identifier(&source.id) || !label(&source.name) || !ids.insert(&source.id) {
                return Err("invalid_or_duplicate_source_id".into());
            }
            match &source.input {
                SourceInput::HttpsCatalog { url } => {
                    https_url(url)?;
                }
                SourceInput::InlineCatalog { shows } => {
                    validate_catalog(shows)?;
                }
                SourceInput::PeerTube { base_url, shows } => peertube::validate(base_url, shows)?,
            }
        }
        Ok(())
    }
}

pub fn https_url(raw: &str) -> Result<Url, String> {
    if raw.len() > 2048 || raw.trim() != raw || raw.chars().any(char::is_control) {
        return Err("invalid_https_url".into());
    }
    let url = Url::parse(raw).map_err(|_| "invalid_https_url")?;
    let public_name = match url.host() {
        Some(Host::Domain(name)) => {
            let name = name.trim_end_matches('.');
            name.contains('.')
                && ![".localhost", ".local", ".internal"]
                    .iter()
                    .any(|suffix| name.ends_with(suffix))
        }
        _ => false,
    };
    if url.scheme() != "https"
        || !public_name
        || !url.username().is_empty()
        || url.password().is_some()
        || url.fragment().is_some()
    {
        return Err("invalid_https_url".into());
    }
    Ok(url)
}

fn identifier(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 96
        && s.bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"-_ .".contains(&c) && c != b' ')
}

fn namespaced(s: &str) -> bool {
    s.split_once(':')
        .is_some_and(|(namespace, id)| identifier(namespace) && identifier(id))
}

fn label(s: &str) -> bool {
    !s.trim().is_empty() && s.chars().count() <= 160 && !s.chars().any(char::is_control)
}

fn validate_catalog(shows: &[CatalogShow]) -> Result<(), String> {
    if shows.len() > MAX_SHOWS {
        return Err("too_many_shows".into());
    }
    let mut ids = HashSet::new();
    for show in shows {
        if !ids.insert(&show.id)
            || !identifier(&show.id)
            || !label(&show.title)
            || show.season == 0
            || !show.external_id.as_deref().is_none_or(namespaced)
            || show.aliases.len() > 16
            || !show.aliases.iter().all(|s| label(s))
            || show.episodes.len() > MAX_EPISODES
        {
            return Err("invalid_show".into());
        }
        let mut episodes = HashSet::new();
        for ep in &show.episodes {
            if !episodes.insert(&ep.id)
                || !identifier(&ep.id)
                || ep.number == 0
                || !ep.match_id.as_deref().is_none_or(namespaced)
                || !ep.title.as_deref().is_none_or(label)
            {
                return Err("invalid_episode".into());
            }
            https_url(&ep.media_url)?;
        }
    }
    Ok(())
}

fn download(url: &Url) -> Result<Vec<u8>, String> {
    let builder = ureq::AgentBuilder::new()
        .https_only(true)
        .timeout(Duration::from_secs(12))
        .timeout_connect(Duration::from_secs(5))
        .redirects(0);
    #[cfg(not(target_os = "android"))]
    let builder = match std::env::var("ANIME_HTTPS_PROXY") {
        Ok(proxy) if !proxy.trim().is_empty() => {
            builder.proxy(ureq::Proxy::new(proxy).map_err(|_| "invalid_catalog_proxy")?)
        }
        _ => builder,
    };
    let agent = builder.build();
    let mut target = url.clone();
    for _ in 0..=3 {
        let response = agent
            .get(target.as_str())
            .set("Accept", "application/json")
            .call()
            .map_err(|error| match error {
                ureq::Error::Status(code, _) => format!("catalog_http_{code}"),
                ureq::Error::Transport(error) => format!("catalog_transport_{:?}", error.kind()),
            })?;
        let status = response.status();
        if (300..400).contains(&status) {
            let location = response.header("location").ok_or("catalog_redirect")?;
            let next = target.join(location).map_err(|_| "catalog_redirect")?;
            target = https_url(next.as_str())?;
            continue;
        }
        if !(200..300).contains(&status) {
            return Err("catalog_unreachable".into());
        }
        let mut bytes = Vec::new();
        response
            .into_reader()
            .take(MAX_CATALOG_BYTES as u64 + 1)
            .read_to_end(&mut bytes)
            .map_err(|_| "catalog_read_failed")?;
        return if bytes.len() > MAX_CATALOG_BYTES {
            Err("catalog_too_large".into())
        } else {
            Ok(bytes)
        };
    }
    Err("catalog_redirect".into())
}

fn load_one(
    source: &SourceDefinition,
    lookup: Lookup<'_>,
    load: &(impl Fn(&Url) -> Result<Vec<u8>, String> + Sync),
) -> Result<Vec<CatalogShow>, String> {
    match &source.input {
        SourceInput::InlineCatalog { shows } => Ok(shows.clone()),
        SourceInput::PeerTube { base_url, shows } => {
            peertube::load(&source.id, base_url, shows, lookup, load)
        }
        SourceInput::HttpsCatalog { url } => {
            let bytes = load(&https_url(url)?)?;
            if bytes.len() > MAX_CATALOG_BYTES {
                return Err("catalog_too_large".into());
            }
            let catalog: RemoteCatalog =
                serde_json::from_slice(&bytes).map_err(|_| "invalid_catalog_json")?;
            if catalog.version != 1 {
                return Err("invalid_catalog_version".into());
            }
            validate_catalog(&catalog.shows)?;
            Ok(catalog.shows)
        }
    }
}

pub fn search(config: &SourceConfig, query: &str) -> Result<SearchResult, String> {
    search_with(config, query, download)
}

pub fn search_with<F>(config: &SourceConfig, query: &str, load: F) -> Result<SearchResult, String>
where
    F: Fn(&Url) -> Result<Vec<u8>, String> + Sync,
{
    let query = query.trim();
    if query.is_empty() || query.chars().count() > 160 {
        return Err("invalid_query".into());
    }
    let needle = query.to_lowercase();
    collect(config, Lookup::Search(query), &load, |_, claims| {
        claims.iter().any(|(source, show)| {
            matches!(&source.input, SourceInput::PeerTube { .. })
                || show.title.to_lowercase().contains(&needle)
                || show
                    .aliases
                    .iter()
                    .any(|alias| alias.to_lowercase().contains(&needle))
        })
    })
}

pub fn locate(config: &SourceConfig, episode_key: &str) -> Result<SearchResult, String> {
    locate_with(config, episode_key, download)
}

pub fn locate_with<F>(
    config: &SourceConfig,
    episode_key: &str,
    load: F,
) -> Result<SearchResult, String>
where
    F: Fn(&Url) -> Result<Vec<u8>, String> + Sync,
{
    let (show_key, _) = episode_key.split_once('/').ok_or("invalid_episode_key")?;
    let mut report = collect(config, Lookup::Episode(episode_key), &load, |key, _| {
        key == show_key
    })?;
    for show in &mut report.shows {
        show.episodes.retain(|episode| episode.key == episode_key);
    }
    report.shows.retain(|show| !show.episodes.is_empty());
    Ok(report)
}

pub fn locate_show(config: &SourceConfig, show_key: &str) -> Result<SearchResult, String> {
    locate_show_with(config, show_key, download)
}

pub fn locate_show_with<F>(
    config: &SourceConfig,
    show_key: &str,
    load: F,
) -> Result<SearchResult, String>
where
    F: Fn(&Url) -> Result<Vec<u8>, String> + Sync,
{
    if show_key.len() > 256
        || show_key.contains('/')
        || !(show_key.starts_with("id:") || show_key.starts_with("src:"))
    {
        return Err("invalid_show_key".into());
    }
    let mut report = collect(config, Lookup::Show(show_key), &load, |key, _| {
        key == show_key
    })?;
    report.shows.retain(|show| !show.episodes.is_empty());
    Ok(report)
}

type Claim<'a> = (&'a SourceDefinition, &'a CatalogShow);

fn collect(
    config: &SourceConfig,
    lookup: Lookup<'_>,
    load: &(impl Fn(&Url) -> Result<Vec<u8>, String> + Sync),
    visible: impl Fn(&str, &[Claim<'_>]) -> bool,
) -> Result<SearchResult, String> {
    config.validate()?;
    let outputs = thread::scope(|scope| {
        let workers: Vec<_> = config
            .sources
            .iter()
            .map(|source| {
                (
                    source,
                    thread::Builder::new()
                        .spawn_scoped(scope, move || load_one(source, lookup, load)),
                )
            })
            .collect();
        workers
            .into_iter()
            .map(|(source, worker)| {
                let outcome = worker
                    .map_err(|_| String::from("catalog_worker_unavailable"))
                    .and_then(|worker| {
                        worker
                            .join()
                            .unwrap_or_else(|_| Err("catalog_worker_failed".into()))
                    });
                (source, outcome)
            })
            .collect::<Vec<_>>()
    });
    let mut report = SearchResult {
        available_sources: Vec::new(),
        problems: Vec::new(),
        shows: Vec::new(),
    };
    let mut counts = HashMap::new();
    for (source, output) in &outputs {
        match output {
            Ok(shows) => {
                report.available_sources.push(source.id.clone());
                for show in shows {
                    if let Some(id) = &show.external_id {
                        *counts
                            .entry((source.id.as_str(), id.as_str(), show.season))
                            .or_insert(0) += 1;
                    }
                }
            }
            Err(code) => report.problems.push(SourceProblem {
                source_id: source.id.clone(),
                source_name: source.name.clone(),
                code: code.clone(),
            }),
        }
    }
    let ambiguous: HashSet<_> = counts
        .into_iter()
        .filter_map(|((_, id, season), count)| (count > 1).then_some((id, season)))
        .collect();
    let saved = match lookup {
        Lookup::Episode(key) => key.split_once('/'),
        Lookup::Search(_) | Lookup::Show(_) => None,
    };
    let saved_show = match lookup {
        Lookup::Show(key) => Some(key),
        _ => saved.map(|(key, _)| key),
    };
    let mut groups: BTreeMap<String, Vec<Claim<'_>>> = BTreeMap::new();
    for (source, output) in &outputs {
        let Ok(shows) = output else {
            continue;
        };
        for show in shows {
            let local = format!("src:{}:{}:s{}", source.id, show.id, show.season);
            let key = match &show.external_id {
                Some(id)
                    if saved_show != Some(local.as_str())
                        && !ambiguous.contains(&(id.as_str(), show.season)) =>
                {
                    format!("id:{id}:s{}", show.season)
                }
                _ => local,
            };
            groups.entry(key).or_default().push((source, show));
        }
    }
    let mut matched: Vec<_> = groups
        .into_iter()
        .filter(|(key, claims)| visible(key, claims))
        .collect();
    matched.sort_by_cached_key(|(key, claims)| {
        (
            claims[0].1.title.to_lowercase(),
            claims[0].1.season,
            key.clone(),
        )
    });
    report.shows = matched
        .into_iter()
        .take(MAX_RESULTS)
        .map(|(key, claims)| merge_show(key, &claims, saved))
        .collect();
    Ok(report)
}

fn merge_show(key: String, claims: &[Claim<'_>], saved: Option<(&str, &str)>) -> Show {
    let base = claims[0].1;
    let mut seen: HashMap<&str, (HashSet<&str>, u32, bool)> = HashMap::new();
    for (source, show) in claims {
        for ep in &show.episodes {
            if let Some(id) = &ep.match_id {
                let row = seen
                    .entry(id)
                    .or_insert_with(|| (HashSet::new(), ep.number, false));
                if !row.0.insert(&source.id) || row.1 != ep.number {
                    row.2 = true;
                }
            }
        }
    }
    let mut episodes = BTreeMap::<String, Episode>::new();
    for (source, show) in claims {
        for ep in &show.episodes {
            let local = format!("src:{}:{}:e{}", source.id, ep.id, ep.number);
            // A saved ambiguous episode stays local even if the conflicting claim is absent now.
            let identity = match &ep.match_id {
                Some(id)
                    if key.starts_with("id:")
                        && !seen[id.as_str()].2
                        && !saved
                            .is_some_and(|(show, episode)| show == key && episode == local) =>
                {
                    format!("id:{id}:e{}", ep.number)
                }
                _ => local,
            };
            let ep_key = format!("{key}/{identity}");
            let entry = episodes.entry(ep_key.clone()).or_insert_with(|| Episode {
                key: ep_key,
                show_key: key.clone(),
                show_title: base.title.clone(),
                number: ep.number,
                title: ep.title.clone(),
                road_index: None,
                variants: Vec::new(),
                use_legacy_parser: false,
            });
            if entry.title.is_none() {
                entry.title.clone_from(&ep.title);
            }
            entry.variants.push(Variant {
                source_id: source.id.clone(),
                source_name: source.name.clone(),
                media_url: ep.media_url.clone(),
                page_url: None,
                media_type: None,
                user_agent: None, referer: None,
            });
        }
    }
    let mut episodes: Vec<_> = episodes.into_values().collect();
    episodes.sort_by(|a, b| a.number.cmp(&b.number).then_with(|| a.key.cmp(&b.key)));
    Show {
        key,
        title: base.title.clone(),
        season: base.season,
        source_names: claims.iter().map(|(s, _)| s.name.clone()).collect(),
        episodes,
    }
}
