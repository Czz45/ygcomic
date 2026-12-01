use serde::{Deserialize, Serialize};

use crate::catalog::{https_url, Episode, Variant};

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
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub media_type: Option<String>,
    // b/301: rule-level UA/Referer forwarded to the media layer (controlled passthrough).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub user_agent: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub referer: Option<String>,
    pub position_ms: u64,
}

fn kazumi_media_kind(variant: &Variant) -> Option<&'static str> {
    let url = crate::kazumi::public_https(&variant.media_url).ok()?;
    match variant.media_type.as_deref() {
        Some("mp4") => Some("mp4"),
        Some("hls") => Some("hls"),
        None => crate::kazumi_site::media_type(&url),
        _ => None,
    }
}

/// AniCh 第二阶段：非 kazumi 直链按 URL 后缀推媒体类型。
/// AnimeVideo 靠这个选 HlsMediaSource(m3u8) 还是 ProgressiveMediaSource(mp4)。
pub fn infer_play_media_type(media_url: &str) -> Option<&'static str> {
    let lower = media_url.split('?').next().unwrap_or(media_url).to_ascii_lowercase();
    if lower.contains(".m3u8") { Some("hls") }
    else if lower.contains(".mp4") { Some("mp4") }
    else { None }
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
        variant.page_url.is_none() && if episode.show_key.starts_with("kazumi:") {
            kazumi_media_kind(variant).is_some()
        } else { https_url(&variant.media_url).is_ok() }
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
        media_type: if episode.show_key.starts_with("kazumi:") {
            kazumi_media_kind(chosen).map(str::to_owned)
        } else {
            // AniCh 第二阶段：非 kazumi 直链也要按 URL 后缀推 hls/mp4，
            // 否则 AnimeVideo 无法选 HlsMediaSource（m3u8 会当 progressive 播失败）。
            infer_play_media_type(&chosen.media_url).map(str::to_owned)
        },
        user_agent: chosen.user_agent.clone(),
        referer: chosen.referer.clone(),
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
