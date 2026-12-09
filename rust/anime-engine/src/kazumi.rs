use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{
    collections::HashSet,
    io::Read,
    net::{IpAddr, ToSocketAddrs},
    thread,
    time::Duration,
};
use url::Url;

use crate::{
    catalog::{https_url, Episode, SearchResult, SourceProblem},
    kazumi_site::{self as site, Rule},
};

pub const OFFICIAL_INDEX: &str =
    "https://raw.githubusercontent.com/Predidit/KazumiRules/main/index.json";
const MAX_REPOS: usize = 16;
const MAX_INSTALLED: usize = 64;
const MAX_ENABLED: usize = 2;
const MAX_INDEX: usize = 512;
const MAX_RULE_BYTES: usize = 64 * 1024;
const MAX_INDEX_BYTES: usize = 512 * 1024;
const MAX_HTML_BYTES: usize = 1024 * 1024;

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Registry {
    version: u8,
    repositories: Vec<String>,
    installed: Vec<Installed>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct Installed {
    repository: String,
    rule: Rule,
    enabled: bool,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Repository {
    pub url: String,
    pub official: bool,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Item {
    pub name: String,
    pub version: String,
    #[serde(default)]
    pub author: String,
    #[serde(default)]
    pub last_update: u64,
    #[serde(default = "yes")]
    pub use_native_player: bool,
    #[serde(default)]
    pub anti_crawler_enabled: bool,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Preview {
    pub repository: Repository,
    pub items: Vec<Item>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct InstalledSummary {
    pub id: String,
    pub repository: String,
    pub name: String,
    pub version: String,
    pub enabled: bool,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Summary {
    pub repositories: Vec<Repository>,
    pub installed: Vec<InstalledSummary>,
}

fn yes() -> bool {
    true
}

impl Default for Registry {
    fn default() -> Self {
        Self {
            version: 1,
            repositories: Vec::new(),
            installed: Vec::new(),
        }
    }
}

impl Registry {
    pub fn validate(&self) -> Result<(), String> {
        if self.version != 1
            || self.repositories.len() > MAX_REPOS
            || self.installed.len() > MAX_INSTALLED
            || self.enabled_count() > MAX_ENABLED
        {
            return Err("kazumi_invalid_registry".into());
        }
        let mut repos = HashSet::from([OFFICIAL_INDEX]);
        for repo in &self.repositories {
            if index_url(repo)?.as_str() != repo || !repos.insert(repo.as_str()) {
                return Err("kazumi_invalid_registry".into());
            }
        }
        let mut ids = HashSet::new();
        for installed in &self.installed {
            if !repos.contains(installed.repository.as_str()) || !ids.insert(installed.id()) {
                return Err("kazumi_invalid_registry".into());
            }
            installed.rule.validate()?;
        }
        Ok(())
    }

    pub fn summary(&self) -> Summary {
        Summary {
            repositories: std::iter::once(OFFICIAL_INDEX)
                .chain(self.repositories.iter().map(String::as_str))
                .map(|url| Repository {
                    url: url.into(),
                    official: url == OFFICIAL_INDEX,
                })
                .collect(),
            installed: self.installed.iter().map(Installed::summary).collect(),
        }
    }

    pub fn preview(&self, url: &str) -> Result<Preview, String> {
        self.preview_with(url, |url| {
            download(url, MAX_INDEX_BYTES, "application/json")
        })
    }

    pub fn preview_with(
        &self,
        url: &str,
        load: impl Fn(&Url) -> Result<Vec<u8>, String>,
    ) -> Result<Preview, String> {
        let url = index_url(url)?;
        if !self.has_repo(url.as_str()) {
            return Err("kazumi_unknown_repository".into());
        }
        read_index(url, load)
    }

    pub fn add_repository(&mut self, url: &str) -> Result<Preview, String> {
        self.add_repository_with(url, |url| {
            download(url, MAX_INDEX_BYTES, "application/json")
        })
    }

    pub fn add_repository_with(
        &mut self,
        raw: &str,
        load: impl Fn(&Url) -> Result<Vec<u8>, String>,
    ) -> Result<Preview, String> {
        let url = index_url(raw.trim())?;
        if self.has_repo(url.as_str()) {
            return Err("kazumi_duplicate_repository".into());
        }
        if self.repositories.len() == MAX_REPOS {
            return Err("kazumi_repository_limit".into());
        }
        let preview = read_index(url, load)?;
        self.repositories.push(preview.repository.url.clone());
        Ok(preview)
    }

    pub fn install(&mut self, repository: &str, item: &Item) -> Result<InstalledSummary, String> {
        self.install_with(repository, item, |url| {
            download(url, MAX_RULE_BYTES, "application/json")
        })
    }

    pub fn install_with(
        &mut self,
        repository: &str,
        item: &Item,
        load: impl Fn(&Url) -> Result<Vec<u8>, String>,
    ) -> Result<InstalledSummary, String> {
        let repo = index_url(repository)?;
        if !self.has_repo(repo.as_str()) {
            return Err("kazumi_unknown_repository".into());
        }
        if !item.valid() {
            return Err("kazumi_invalid_index".into());
        }
        let id = rule_id(repo.as_str(), &item.name);
        if self.installed.iter().any(|rule| rule.id() == id) {
            return Err("kazumi_already_installed".into());
        }
        if self.installed.len() == MAX_INSTALLED {
            return Err("kazumi_install_limit".into());
        }
        if item.anti_crawler_enabled || !item.use_native_player {
            return Err("kazumi_unsupported_rule".into());
        }
        let url = repo
            .join(&format!("{}.json", item.name))
            .map_err(|_| "kazumi_invalid_index")?;
        let rule = Rule::parse(&load(&url)?, item)?;
        let entry = Installed {
            repository: repo.into(),
            rule,
            enabled: self.enabled_count() < MAX_ENABLED,
        };
        let summary = entry.summary();
        self.installed.push(entry);
        Ok(summary)
    }

    pub fn set_enabled(&mut self, id: &str, enabled: bool) -> Result<(), String> {
        let count = self.enabled_count();
        let rule = self
            .installed
            .iter_mut()
            .find(|item| item.id() == id)
            .ok_or("kazumi_unknown_rule")?;
        if enabled && !rule.enabled && count == MAX_ENABLED {
            return Err("kazumi_active_limit".into());
        }
        rule.enabled = enabled;
        Ok(())
    }

    pub fn remove(&mut self, id: &str) -> Result<(), String> {
        let position = self
            .installed
            .iter()
            .position(|item| item.id() == id)
            .ok_or("kazumi_unknown_rule")?;
        self.installed.remove(position);
        Ok(())
    }

    pub fn search(&self, query: &str) -> Result<SearchResult, String> {
        self.search_with(query, html_download)
    }

    pub fn search_with(
        &self,
        query: &str,
        load: impl Fn(&Url) -> Result<Vec<u8>, String> + Sync,
    ) -> Result<SearchResult, String> {
        let query = query.trim();
        if query.is_empty() || query.chars().count() > 160 {
            return Err("invalid_query".into());
        }
        let load = &load;
        let mut report = empty_report();
        thread::scope(|scope| {
            let jobs: Vec<_> = self
                .installed
                .iter()
                .filter(|item| item.enabled)
                .map(|item| {
                    let id = item.id();
                    let candidate_id = id.clone();
                    let job = thread::Builder::new().spawn_scoped(scope, move || {
                        site::search(&item.rule, &candidate_id, query, load)
                    });
                    (id, item, job)
                })
                .collect();
            for (id, item, job) in jobs {
                let outcome = job
                    .map_err(|_| "kazumi_worker_failed".into())
                    .and_then(|handle| {
                        handle
                            .join()
                            .unwrap_or_else(|_| Err("kazumi_worker_failed".into()))
                    });
                match outcome {
                    Ok(shows) => {
                        report.available_sources.push(id);
                        report.shows.extend(shows);
                    }
                    Err(code) => report.problems.push(SourceProblem {
                        source_id: id,
                        source_name: item.label(),
                        code,
                    }),
                }
            }
        });
        Ok(report)
    }

    pub fn locate_show(&self, key: &str) -> Result<SearchResult, String> {
        self.locate_show_with(key, html_download)
    }

    pub fn locate_show_with(
        &self,
        key: &str,
        load: impl Fn(&Url) -> Result<Vec<u8>, String> + Sync,
    ) -> Result<SearchResult, String> {
        let id = site::source_id(key)?;
        let entry = self.enabled(id)?;
        let mut result = empty_report();
        result.available_sources.push(id.to_owned());
        result
            .shows
            .push(site::locate(&entry.rule, id, key, &load)?);
        Ok(result)
    }

    pub fn locate_episode(&self, key: &str) -> Result<SearchResult, String> {
        self.locate_episode_with(key, html_download)
    }

    pub fn locate_episode_with(
        &self,
        key: &str,
        load: impl Fn(&Url) -> Result<Vec<u8>, String> + Sync,
    ) -> Result<SearchResult, String> {
        let (show_key, _) = key.split_once('/').ok_or("invalid_episode_key")?;
        let mut report = self.locate_show_with(show_key, load)?;
        report.shows.retain_mut(|show| {
            show.episodes.retain(|ep| ep.key == key);
            !show.episodes.is_empty()
        });
        Ok(report)
    }

    pub fn resolve(&self, episode: Episode) -> Result<Episode, String> {
        self.resolve_with(episode, html_download)
    }

    pub fn resolve_with(
        &self,
        episode: Episode,
        load: impl Fn(&Url) -> Result<Vec<u8>, String> + Sync,
    ) -> Result<Episode, String> {
        let id = site::source_id(&episode.show_key)?;
        let rule = &self.enabled(id)?.rule;
        site::resolve(rule, episode, &load)
    }

    fn enabled_count(&self) -> usize {
        self.installed.iter().filter(|item| item.enabled).count()
    }

    fn enabled(&self, id: &str) -> Result<&Installed, String> {
        self.installed
            .iter()
            .find(|item| item.enabled && item.id() == id)
            .ok_or("kazumi_rule_disabled_or_missing".into())
    }

    fn has_repo(&self, url: &str) -> bool {
        url == OFFICIAL_INDEX || self.repositories.iter().any(|repo| repo == url)
    }
}

impl Installed {
    fn id(&self) -> String {
        rule_id(&self.repository, &self.rule.name)
    }
    fn label(&self) -> String {
        self.rule.name.clone()
    }
    fn summary(&self) -> InstalledSummary {
        InstalledSummary {
            id: self.id(),
            repository: self.repository.clone(),
            name: self.label(),
            version: self.rule.version.clone(),
            enabled: self.enabled,
        }
    }
}

impl Item {
    fn valid(&self) -> bool {
        slug(&self.name, 64)
            && release_label(&self.version)
            && self.author.chars().count() <= 128
            && !self.author.chars().any(char::is_control)
    }
}

pub(crate) fn empty_report() -> SearchResult {
    SearchResult {
        available_sources: Vec::new(),
        problems: Vec::new(),
        shows: Vec::new(),
    }
}

pub(crate) fn digest(text: &str) -> String {
    format!("{:x}", Sha256::digest(text.as_bytes()))
}

fn rule_id(repo: &str, name: &str) -> String {
    digest(&format!("{repo}\n{}", name.to_ascii_lowercase()))
}

pub(crate) fn slug(text: &str, max: usize) -> bool {
    !text.is_empty()
        && text.len() <= max
        && text.as_bytes()[0].is_ascii_alphanumeric()
        && text
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-'))
}

pub(crate) fn release_label(text: &str) -> bool {
    !text.is_empty()
        && text.len() <= 40
        && text
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"._+-".contains(&b))
}

pub(crate) fn public_https(raw: &str) -> Result<Url, String> {
    if raw.contains(['\\', ' ', '\r', '\n', '\t']) {
        return Err("kazumi_invalid_url".into());
    }
    let url = https_url(raw).map_err(|_| "kazumi_invalid_url")?;
    if url.port_or_known_default() != Some(443)
        || url.host_str().is_none_or(|host| host.ends_with('.'))
    {
        return Err("kazumi_invalid_url".into());
    }
    Ok(url)
}

fn index_url(raw: &str) -> Result<Url, String> {
    let url = public_https(raw)?;
    let (_, rest) = raw.split_once("://").ok_or("kazumi_invalid_index_url")?;
    let (_, path) = rest.split_once('/').ok_or("kazumi_invalid_index_url")?;
    if url.query().is_some()
        || url.path() != format!("/{path}")
        || path.split('/').any(|part| {
            part.is_empty()
                || part == "."
                || part == ".."
                || !part
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b))
        })
        || path.rsplit('/').next() != Some("index.json")
    {
        return Err("kazumi_invalid_index_url".into());
    }
    Ok(url)
}

fn read_index(url: Url, load: impl Fn(&Url) -> Result<Vec<u8>, String>) -> Result<Preview, String> {
    let bytes = load(&url)?;
    if bytes.len() > MAX_INDEX_BYTES {
        return Err("kazumi_index_too_large".into());
    }
    let items: Vec<Item> =
        serde_json::from_slice(strip_bom(&bytes)).map_err(|_| "kazumi_invalid_index")?;
    let mut names = HashSet::new();
    if items.len() > MAX_INDEX
        || items
            .iter()
            .any(|item| !item.valid() || !names.insert(item.name.to_ascii_lowercase()))
    {
        return Err("kazumi_invalid_index".into());
    }
    Ok(Preview {
        repository: Repository {
            official: url.as_str() == OFFICIAL_INDEX,
            url: url.into(),
        },
        items,
    })
}

pub(crate) fn strip_bom(raw: &[u8]) -> &[u8] {
    raw.strip_prefix(&[0xef, 0xbb, 0xbf]).unwrap_or(raw)
}

fn html_download(url: &Url) -> Result<Vec<u8>, String> {
    download(url, MAX_HTML_BYTES, "text/html, application/xhtml+xml")
}

fn is_public(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(addr) => {
            let [a, b, c, _] = addr.octets();
            !(a == 0
                || a == 10
                || a == 127
                || a >= 224
                || (a == 100 && (64..=127).contains(&b))
                || (a == 169 && b == 254)
                || (a == 172 && (16..=31).contains(&b))
                || (a == 192 && (b == 0 || b == 168))
                || (a == 198 && matches!(b, 18 | 19))
                || (a == 198 && b == 51 && c == 100)
                || (a == 203 && b == 0 && c == 113))
        }
        IpAddr::V6(addr) => (addr.segments()[0] & 0xe000) == 0x2000,
    }
}

fn public_addresses(addr: &str) -> std::io::Result<Vec<std::net::SocketAddr>> {
    let addresses: Vec<_> = addr
        .to_socket_addrs()?
        .filter(|candidate| is_public(candidate.ip()))
        .collect();
    if addresses.is_empty() {
        return Err(std::io::Error::new(
            std::io::ErrorKind::PermissionDenied,
            "non-public address",
        ));
    }
    Ok(addresses)
}

fn download(url: &Url, max: usize, accept: &str) -> Result<Vec<u8>, String> {
    let builder = ureq::AgentBuilder::new()
        .https_only(true)
        .redirects(0)
        .try_proxy_from_env(false)
        .resolver(public_addresses)
        .timeout_connect(Duration::from_secs(5))
        .timeout(Duration::from_secs(10));
    #[cfg(not(target_os = "android"))]
    let builder = match std::env::var("ANIME_HTTPS_PROXY") {
        Ok(proxy) if !proxy.trim().is_empty() => builder
            .resolver(|addr: &str| addr.to_socket_addrs().map(Iterator::collect))
            .proxy(ureq::Proxy::new(proxy).map_err(|_| "kazumi_proxy_invalid")?),
        _ => builder,
    };
    let agent = builder.build();
    let mut target = public_https(url.as_str())?;
    for _ in 0..=2 {
        let response = agent
            .get(target.as_str())
            .set("Accept", accept)
            .call()
            .map_err(|err| match err {
                ureq::Error::Status(401 | 403 | 429, _) => "kazumi_access_restricted".into(),
                ureq::Error::Status(status, _) => format!("kazumi_http_{status}"),
                ureq::Error::Transport(_) => String::from("kazumi_network_error"),
            })?;
        if (300..400).contains(&response.status()) {
            let location = response.header("location").ok_or("kazumi_redirect")?;
            let next = target.join(location).map_err(|_| "kazumi_redirect")?;
            let next = public_https(next.as_str())?;
            if next.origin() != url.origin() {
                return Err("kazumi_redirect".into());
            }
            target = next;
            continue;
        }
        if !(200..300).contains(&response.status()) {
            return Err("kazumi_network_error".into());
        }
        let mut bytes = Vec::new();
        response
            .into_reader()
            .take(max as u64 + 1)
            .read_to_end(&mut bytes)
            .map_err(|_| "kazumi_network_error")?;
        if bytes.len() > max {
            return Err("kazumi_response_too_large".into());
        }
        return Ok(bytes);
    }
    Err("kazumi_redirect".into())
}
