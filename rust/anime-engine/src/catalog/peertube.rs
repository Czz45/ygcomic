use super::{
    https_url, identifier, label, namespaced, CatalogEpisode, CatalogShow, Lookup,
    MAX_CATALOG_BYTES, MAX_EPISODES, MAX_SHOWS,
};
use serde::{de::DeserializeOwned, Deserialize, Serialize};
use std::{collections::HashSet, thread};
use url::Url;

#[derive(Clone, Debug, Deserialize, Serialize)]
pub(super) struct MappedShow {
    id: String,
    title: String,
    season: u16,
    external_id: Option<String>,
    #[serde(default)]
    aliases: Vec<String>,
    episodes: Vec<MappedEpisode>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct MappedEpisode {
    video_id: String,
    number: u32,
    title: Option<String>,
    match_id: Option<String>,
}

#[derive(Deserialize)]
struct SearchResponse {
    data: Vec<VideoId>,
}

#[derive(Deserialize)]
struct VideoId {
    uuid: String,
}

#[derive(Deserialize)]
struct VideoResponse {
    uuid: String,
    privacy: PeerTubeId,
    #[serde(default)]
    files: Vec<VideoFile>,
}

#[derive(Deserialize)]
struct PeerTubeId {
    id: i32,
}

#[derive(Deserialize)]
struct VideoFile {
    resolution: PeerTubeId,
    #[serde(rename = "fileUrl")]
    file_url: String,
}

const SEARCH_LIMIT: usize = 12;
const DETAIL_THREADS: usize = 3;

pub(super) fn base_url(raw: &str) -> Result<Url, String> {
    let url = https_url(raw)?;
    if url.path() != "/" || url.query().is_some() {
        return Err("invalid_peertube_origin".into());
    }
    Ok(url)
}

pub(super) fn validate(base: &str, shows: &[MappedShow]) -> Result<(), String> {
    base_url(base)?;
    if shows.is_empty() || shows.len() > MAX_SHOWS {
        return Err("invalid_peertube_mapping".into());
    }
    let mut shows_seen = HashSet::new();
    let mut canonical_shows = HashSet::new();
    let mut video_ids = HashSet::new();
    for show in shows {
        if !identifier(&show.id)
            || !label(&show.title)
            || show.season == 0
            || !shows_seen.insert(&show.id)
            || !show
                .external_id
                .as_ref()
                .is_none_or(|id| namespaced(id) && canonical_shows.insert((id, show.season)))
            || show.aliases.len() > 16
            || !show.aliases.iter().all(|s| label(s))
            || show.episodes.is_empty()
            || show.episodes.len() > MAX_EPISODES
        {
            return Err("invalid_peertube_mapping".into());
        }
        let mut matches = HashSet::new();
        for episode in &show.episodes {
            if !is_uuid(&episode.video_id)
                || !video_ids.insert(&episode.video_id)
                || episode.number == 0
                || !episode.title.as_deref().is_none_or(label)
                || !episode
                    .match_id
                    .as_ref()
                    .is_none_or(|id| namespaced(id) && matches.insert(id))
            {
                return Err("invalid_peertube_mapping".into());
            }
        }
    }
    Ok(())
}

fn is_uuid(value: &str) -> bool {
    value.len() == 36
        && value.bytes().enumerate().all(|(i, byte)| {
            if [8, 13, 18, 23].contains(&i) {
                byte == b'-'
            } else {
                byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte)
            }
        })
}

pub(super) fn load(
    source_id: &str,
    base: &str,
    shows: &[MappedShow],
    lookup: Lookup<'_>,
    fetch: &(impl Fn(&Url) -> Result<Vec<u8>, String> + Sync),
) -> Result<Vec<CatalogShow>, String> {
    let base = base_url(base)?;
    let ids: HashSet<String> = match lookup {
        Lookup::Search(query) => {
            let mut search = base
                .join("api/v1/search/videos")
                .map_err(|_| "invalid_peertube_origin")?;
            search
                .query_pairs_mut()
                .append_pair("search", query)
                .append_pair("count", "12");
            let response: SearchResponse = json(&search, fetch)?;
            response
                .data
                .into_iter()
                .take(SEARCH_LIMIT)
                .map(|item| item.uuid)
                .collect()
        }
        Lookup::Episode(_) | Lookup::Show(_) => HashSet::new(),
    };
    let requested = match lookup {
        Lookup::Search(_) => None,
        Lookup::Show(key) => Some((key, None)),
        Lookup::Episode(key) => Some(
            key.split_once('/')
                .map(|(show, ep)| (show, Some(ep)))
                .ok_or("invalid_episode_key")?,
        ),
    };
    let mut candidates = Vec::new();
    for (index, show) in shows.iter().enumerate() {
        let local_show = format!("src:{source_id}:{}:s{}", show.id, show.season);
        let canonical_show = show
            .external_id
            .as_ref()
            .map(|id| format!("id:{id}:s{}", show.season));
        if requested
            .is_some_and(|(key, _)| key != local_show && canonical_show.as_deref() != Some(key))
        {
            continue;
        }
        for episode in &show.episodes {
            let relevant = match requested {
                None => ids.contains(&episode.video_id),
                Some((_, None)) => true,
                Some((key, Some(requested_episode))) => {
                    requested_episode
                        == format!("src:{source_id}:{}:e{}", episode.video_id, episode.number)
                        || (key != local_show
                            && episode.match_id.as_ref().is_some_and(|id| {
                                requested_episode == format!("id:{id}:e{}", episode.number)
                            }))
                }
            };
            if relevant {
                candidates.push((index, episode));
            }
        }
    }
    let mut resolved = vec![Vec::new(); shows.len()];
    let mut detail_error = None;
    for batch in candidates.chunks(DETAIL_THREADS) {
        let results = thread::scope(|scope| {
            let mut workers = Vec::new();
            for &(index, episode) in batch {
                let base = &base;
                workers.push((
                    index,
                    thread::Builder::new()
                        .spawn_scoped(scope, move || resolve(base, episode, fetch)),
                ));
            }
            workers
                .into_iter()
                .map(|(index, worker)| {
                    (
                        index,
                        worker
                            .map_err(|_| "catalog_worker_unavailable".to_owned())
                            .and_then(|worker| {
                                worker
                                    .join()
                                    .unwrap_or_else(|_| Err("catalog_worker_failed".into()))
                            }),
                    )
                })
                .collect::<Vec<_>>()
        });
        for (index, detail) in results {
            match detail {
                Ok(episode) => resolved[index].push(episode),
                Err(error) => detail_error = Some(error),
            }
        }
    }
    let report: Vec<_> = shows
        .iter()
        .zip(resolved)
        .filter(|(_, episodes)| !episodes.is_empty())
        .map(|(show, episodes)| CatalogShow {
            id: show.id.clone(),
            title: show.title.clone(),
            season: show.season,
            external_id: show.external_id.clone(),
            aliases: show.aliases.clone(),
            episodes,
        })
        .collect();
    if report.is_empty() {
        if let Some(error) = detail_error {
            return Err(error);
        }
    }
    Ok(report)
}

fn resolve(
    base: &Url,
    episode: &MappedEpisode,
    fetch: &impl Fn(&Url) -> Result<Vec<u8>, String>,
) -> Result<CatalogEpisode, String> {
    let endpoint = base
        .join(&format!("api/v1/videos/{}", episode.video_id))
        .map_err(|_| "invalid_peertube_origin")?;
    let video: VideoResponse = json(&endpoint, fetch)?;
    if video.uuid != episode.video_id || video.privacy.id != 1 {
        return Err("peertube_video_not_public_or_mismatched".into());
    }
    let media_url = video
        .files
        .into_iter()
        .filter(|file| file.resolution.id > 0)
        .filter_map(|file| {
            let url = https_url(&file.file_url).ok()?;
            if !url.path().to_ascii_lowercase().ends_with(".mp4") {
                return None;
            }
            let height = file.resolution.id;
            Some(((height > 720, (i64::from(height) - 720).abs()), url))
        })
        .min_by_key(|(score, _)| *score)
        .ok_or("peertube_no_public_mp4")?
        .1;
    Ok(CatalogEpisode {
        id: episode.video_id.clone(),
        number: episode.number,
        title: episode.title.clone(),
        match_id: episode.match_id.clone(),
        media_url: media_url.to_string(),
    })
}

fn json<T: DeserializeOwned>(
    url: &Url,
    fetch: &impl Fn(&Url) -> Result<Vec<u8>, String>,
) -> Result<T, String> {
    let bytes = fetch(url)?;
    if bytes.len() > MAX_CATALOG_BYTES {
        return Err("catalog_too_large".into());
    }
    serde_json::from_slice(&bytes).map_err(|_| "invalid_peertube_json".into())
}
