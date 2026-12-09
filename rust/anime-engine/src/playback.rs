use serde::{Deserialize, Serialize};

use crate::catalog::{https_url, Episode};

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
pub struct History {
    #[serde(default)]
    pub entries: Vec<Resume>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Resume {
    pub episode_key: String,
    pub show_key: String,
    pub show_title: String,
    pub episode_number: u32,
    pub source_id: String,
    pub position_ms: u64,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
pub struct PlanOptions {
    pub manual_source: Option<String>,
    #[serde(default)]
    pub failed_sources: Vec<String>,
    pub position_ms: Option<u64>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct PlayTarget {
    pub episode_key: String,
    pub source_id: String,
    pub source_name: String,
    pub media_url: String,
    pub position_ms: u64,
}

pub fn plan(
    episode: &Episode,
    history: &History,
    options: &PlanOptions,
) -> Result<PlayTarget, String> {
    let previous = history
        .entries
        .iter()
        .find(|resume| resume.episode_key == episode.key);
    let preferred = previous.or_else(|| {
        history
            .entries
            .iter()
            .find(|resume| resume.show_key == episode.show_key)
    });
    let usable = |variant: &&crate::catalog::Variant| {
        variant.page_url.is_none() && https_url(&variant.media_url).is_ok()
    };
    let variants = episode.variants.iter().filter(usable);
    let chosen = if let Some(manual) = &options.manual_source {
        variants
            .clone()
            .find(|v| v.source_id == *manual)
            .ok_or("no_matching_episode")?
    } else {
        let mut candidates = variants.filter(|v| !options.failed_sources.contains(&v.source_id));
        preferred
            .and_then(|prev| candidates.clone().find(|v| v.source_id == prev.source_id))
            .or_else(|| candidates.next())
            .ok_or("no_matching_episode")?
    };
    Ok(PlayTarget {
        episode_key: episode.key.clone(),
        source_id: chosen.source_id.clone(),
        source_name: chosen.source_name.clone(),
        media_url: chosen.media_url.clone(),
        position_ms: options
            .position_ms
            .or_else(|| previous.map(|prev| prev.position_ms))
            .unwrap_or(0),
    })
}

pub fn record(
    history: &mut History,
    episode: &Episode,
    source_id: &str,
    position_ms: u64,
) -> Result<(), String> {
    if !episode.variants.iter().any(|v| v.source_id == source_id) {
        return Err("no_matching_episode".into());
    }
    history
        .entries
        .retain(|resume| resume.episode_key != episode.key);
    history.entries.insert(
        0,
        Resume {
            episode_key: episode.key.clone(),
            show_key: episode.show_key.clone(),
            show_title: episode.show_title.clone(),
            episode_number: episode.number,
            source_id: source_id.to_owned(),
            position_ms,
        },
    );
    history.entries.truncate(200);
    Ok(())
}
