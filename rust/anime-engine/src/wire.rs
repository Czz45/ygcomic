use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::{
    catalog::{self, Episode, SearchResult, SourceConfig},
    kazumi::{empty_report, Item, Registry},
    playback::{self, History, PlanOptions},
};

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
enum Request {
    Validate {
        config: String,
    },
    ImportSources {
        current: Option<SourceConfig>,
        config: String,
    },
    KazumiSummary {
        #[serde(default)]
        registry: Registry,
    },
    KazumiPreview {
        #[serde(default)]
        registry: Registry,
        url: String,
    },
    KazumiAddRepository {
        #[serde(default)]
        registry: Registry,
        url: String,
    },
    KazumiInstall {
        #[serde(default)]
        registry: Registry,
        url: String,
        item: Item,
    },
    KazumiSetEnabled {
        #[serde(default)]
        registry: Registry,
        id: String,
        enabled: bool,
    },
    KazumiDownloadPlan {
        #[serde(default)]
        registry: Registry,
        fetch: crate::kazumi::RepositoryFetch,
    },
    KazumiConsumeDownload {
        #[serde(default)]
        registry: Registry,
        fetch: crate::kazumi::RepositoryFetch,
        downloaded_url: String,
        body: String,
    },
    KazumiImportRule {
        #[serde(default)]
        registry: Registry,
        body: String,
    },
    KazumiRemove {
        #[serde(default)]
        registry: Registry,
        id: String,
    },
    Search {
        config: Option<SourceConfig>,
        #[serde(default)]
        registry: Registry,
        query: String,
    },
    KazumiSearchPlans {
        #[serde(default)]
        registry: Registry,
        query: String,
    },
    KazumiConsumeSearch {
        registry: Registry,
        query: String,
        id: String,
        page_url: String,
        body: String,
    },
    KazumiChapters {
        registry: Registry,
        show_key: String,
        episode_key: Option<String>,
        page: Option<crate::kazumi::Page>,
    },
    KazumiMedia {
        registry: Registry,
        episode: Episode,
        page: Option<crate::kazumi::Page>,
    },
    LocateShow {
        config: Option<SourceConfig>,
        #[serde(default)]
        registry: Registry,
        show_key: String,
    },
    Locate {
        config: Option<SourceConfig>,
        #[serde(default)]
        registry: Registry,
        episode_key: String,
    },
    ResolveKazumiEpisode {
        #[serde(default)]
        registry: Registry,
        episode: Episode,
    },
    Plan {
        episode: Episode,
        #[serde(default)]
        history: History,
        #[serde(default)]
        options: PlanOptions,
    },
    Record {
        episode: Episode,
        #[serde(default)]
        history: History,
        source_id: String,
        position_ms: u64,
    },
    /// AniCh 第一阶段：解 /bangumi/latest 的 protobuf 字节为结构化番剧条目。
    /// body 是字节数组的 JSON 文字（Kotlin 侧 OkHttp 拿到 body 后原样传进来），避免二进制过 JNI。
    AnichDecodeLatest {
        body: String,
    },
    /// AniCh 第一阶段：解 /vod/{id}/{ep} 的字节数组 JSON，输出过滤后的真线路。
    AnichDecodeVod {
        body: String,
    },
    /// AniCh 第一阶段：把 api.json 文本交给 Rust 合并域名（内置在前、动态追加去重、只收 https）。
    AnichResolveApis {
        body: String,
    },
    /// AniCh 第二阶段：解 /bangumi/detail/{id} 的 JSON 文本为详情。
    AnichDecodeDetail {
        body: String,
    },
    /// AniCh 第二阶段：解 /bangumi/episodes/{id} 的字节数组 JSON 为剧集列表。
    AnichDecodeEpisodes {
        body: String,
    },
    /// AniCh 第二阶段：解 /bangumi/list?type=tv 的字节数组 JSON 为番剧目录（热门档）。
    AnichDecodeList {
        body: String,
    },
}

fn pack(result: Result<impl Serialize, String>) -> Value {
    match result {
        Ok(payload) => json!({"data": payload}),
        Err(code) => json!({"error": code}),
    }
}

pub fn call(input: &str) -> Value {
    let Ok(request) = serde_json::from_str::<Request>(input) else {
        return json!({"error":"invalid_request"});
    };
    match request {
        Request::Validate { config } => pack(
            SourceConfig::parse(config.trim_start_matches('\u{feff}'))
                .map(|config| json!({"source_count": config.source_count()})),
        ),
        Request::ImportSources { current, config } => pack(
            SourceConfig::import(current.as_ref(), &config)
                .map(|merged| json!({"source_count": merged.source_count(), "config": merged})),
        ),
        Request::KazumiSummary { registry } => {
            pack(registry.validate().map(|()| registry.summary()))
        }
        Request::KazumiPreview { registry, url } => {
            pack(registry.validate().and_then(|()| registry.preview(&url)))
        }
        Request::KazumiAddRepository { mut registry, url } => {
            pack(registry.validate().and_then(|()| {
                let preview = registry.add_repository(&url)?;
                Ok(json!({"registry": registry, "summary": registry.summary(), "preview": preview}))
            }))
        }
        Request::KazumiInstall {
            mut registry,
            url,
            item,
        } => pack(registry.validate().and_then(|()| {
            registry.install(&url, &item)?;
            Ok(mutation(&registry))
        })),
        Request::KazumiDownloadPlan { registry, fetch } => pack(fetch.plan(&registry)),
        Request::KazumiConsumeDownload {
            mut registry,
            fetch,
            downloaded_url,
            body,
        } => pack(fetch.checked_body(&registry, &downloaded_url, body).and_then(|bytes| {
            match fetch {
                crate::kazumi::RepositoryFetch::Preview { url } => {
                    registry.preview_with(&url, |_| Ok(bytes.clone())).map(|preview| json!(preview))
                }
                crate::kazumi::RepositoryFetch::Add { url } => {
                    let preview = registry.add_repository_with(&url, |_| Ok(bytes.clone()))?;
                    Ok(json!({"registry": registry, "summary": registry.summary(), "preview": preview}))
                }
                crate::kazumi::RepositoryFetch::Install { url, item } => {
                    registry.install_with(&url, &item, |_| Ok(bytes.clone()))?;
                    Ok(mutation(&registry))
                }
            }
        })),
        Request::KazumiSetEnabled {
            mut registry,
            id,
            enabled,
        } => pack(registry.validate().and_then(|()| {
            registry.set_enabled(&id, enabled)?;
            Ok(mutation(&registry))
        })),
        Request::KazumiImportRule { mut registry, body } => pack(registry.validate().and_then(|()| {
            registry.import_rule(body.as_bytes())?;
            Ok(mutation(&registry))
        })),
        Request::KazumiRemove { mut registry, id } => pack(registry.validate().and_then(|()| {
            registry.remove(&id)?;
            Ok(mutation(&registry))
        })),
        Request::Search {
            config,
            registry,
            query,
        } => pack(search_all(config.as_ref(), &registry, &query)),
        Request::KazumiSearchPlans { registry, query } => pack(registry.validate().and_then(|()| registry.search_plans(&query))),
        Request::KazumiConsumeSearch { registry, query, id, page_url, body } => {
            pack(registry.validate().and_then(|()| registry.consume_search(&query, &id, &page_url, body)))
        }
        Request::KazumiChapters { registry, show_key, episode_key, page } =>
            pack(registry.validate().and_then(|()| registry.chapters(&show_key, episode_key.as_deref(), page))),
        Request::KazumiMedia { registry, episode, page } =>
            pack(registry.validate().and_then(|()| registry.media(episode, page))),
        Request::LocateShow {
            config,
            registry,
            show_key,
        } => pack(if show_key.starts_with("kazumi:") {
            registry
                .validate()
                .and_then(|()| registry.locate_show(&show_key))
        } else {
            config
                .as_ref()
                .ok_or_else(|| "no_sources".to_owned())
                .and_then(|config| catalog::locate_show(config, &show_key))
        }),
        Request::Locate {
            config,
            registry,
            episode_key,
        } => pack(if episode_key.starts_with("kazumi:") {
            registry
                .validate()
                .and_then(|()| registry.locate_episode(&episode_key))
        } else {
            config
                .as_ref()
                .ok_or_else(|| "no_sources".to_owned())
                .and_then(|config| catalog::locate(config, &episode_key))
        }),
        Request::ResolveKazumiEpisode { registry, episode } => {
            pack(registry.validate().and_then(|()| registry.resolve(episode)))
        }
        Request::Plan {
            episode,
            history,
            options,
        } => pack(playback::plan(&episode, &history, &options)),
        Request::Record {
            episode,
            mut history,
            source_id,
            position_ms,
        } => {
            let updated =
                playback::record(&mut history, &episode, &source_id, position_ms).map(|()| history);
            pack(updated)
        }
        Request::AnichDecodeLatest { body } => pack((|| {
            let bytes: Vec<u8> = serde_json::from_str(&body).map_err(|_| "anich_bad_body")?;
            let items = crate::anich::parse_latest(&bytes);
            Ok(json!({"items": items}))
        })()),
        Request::AnichDecodeVod { body } => {
            pack(crate::anich::parse_vod_json(&body).map(|links| json!({"links": links})))
        }
        Request::AnichResolveApis { body } => {
            let dynamic = crate::anich::dynamic_apis_from_json(&body);
            let endpoints = crate::anich::endpoint_order(&dynamic);
            pack(Ok::<_, String>(json!({"endpoints": endpoints})))
        }
        Request::AnichDecodeDetail { body } => {
            pack(crate::anich::parse_detail(&body).map(|detail| json!({"detail": detail})))
        }
        Request::AnichDecodeEpisodes { body } => pack((|| {
            let bytes: Vec<u8> = serde_json::from_str(&body).map_err(|_| "anich_bad_body")?;
            let items = crate::anich::parse_episodes(&bytes);
            Ok(json!({"items": items}))
        })()),
        Request::AnichDecodeList { body } => pack((|| {
            let bytes: Vec<u8> = serde_json::from_str(&body).map_err(|_| "anich_bad_body")?;
            let items = crate::anich::parse_list(&bytes);
            Ok(json!({"items": items}))
        })()),
    }
}

fn mutation(registry: &Registry) -> Value {
    json!({"registry": registry, "summary": registry.summary()})
}

fn search_all(
    config: Option<&SourceConfig>,
    registry: &Registry,
    query: &str,
) -> Result<SearchResult, String> {
    registry.validate()?;
    std::thread::scope(|scope| {
        let legacy = config.map(|config| {
            std::thread::Builder::new().spawn_scoped(scope, move || catalog::search(config, query))
        });
        let rules = registry.search(query)?;
        let mut report = if let Some(job) = legacy {
            job.map_err(|_| "catalog_worker_unavailable")?
                .join()
                .map_err(|_| "catalog_worker_failed")??
        } else {
            empty_report()
        };
        report.available_sources.extend(rules.available_sources);
        report.problems.extend(rules.problems);
        report.shows.extend(rules.shows);
        Ok(report)
    })
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_com_yg_comic_anime_AnimeNative_nativeCall(
    mut env: jni::JNIEnv<'_>,
    _receiver: jni::objects::JObject<'_>,
    input: jni::objects::JString<'_>,
) -> jni::sys::jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let request: String = env.get_string(&input).map_err(|_| ())?.into();
        Ok::<_, ()>(call(&request).to_string())
    }))
    .ok()
    .and_then(Result::ok)
    .unwrap_or_else(|| String::from(r#"{"error":"native_failure"}"#));
    env.new_string(result)
        .map_or(std::ptr::null_mut(), |string| string.into_raw())
}
