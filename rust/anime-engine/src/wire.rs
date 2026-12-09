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
        Request::KazumiSetEnabled {
            mut registry,
            id,
            enabled,
        } => pack(registry.validate().and_then(|()| {
            registry.set_enabled(&id, enabled)?;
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
