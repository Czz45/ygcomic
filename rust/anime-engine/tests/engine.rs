use std::sync::{Arc, Barrier};
use yg_anime_engine::{
    catalog::{search, search_with, SourceConfig},
    playback::{infer_play_media_type, plan, record, History, PlanOptions},
};

fn sources(a: &str, b: &str) -> SourceConfig {
    SourceConfig::parse(&format!(
        r#"{{"version":1,"sources":[
      {{"id":"a","name":"Studio A","kind":"inline_catalog","shows":[{a}]}},
      {{"id":"b","name":"Studio B","kind":"inline_catalog","shows":[{b}]}}
    ]}}"#
    ))
    .unwrap()
}

fn show(id: &str, title: &str, season: u16, work: &str, episodes: &str) -> String {
    format!(
        r#"{{"id":"{id}","title":"{title}","season":{season},"external_id":{work},"episodes":[{episodes}]}}"#
    )
}

fn ep(id: &str, number: u32, identity: &str, host: &str) -> String {
    format!(
        r#"{{"id":"{id}","number":{number},"match_id":{identity},"media_url":"https://{host}.example/{id}.mp4"}}"#
    )
}

#[test]
fn a_failed_remote_catalog_does_not_block_the_other_source() {
    let config = SourceConfig::parse(
        r#"{"version":1,"sources":[
      {"id":"a","name":"First","kind":"https_catalog","url":"https://a.example/catalog"},
      {"id":"b","name":"Second","kind":"https_catalog","url":"https://b.example/catalog"}
    ]}"#,
    )
    .unwrap();
    let second = format!(
        r#"{{"version":1,"shows":[{}]}}"#,
        show("bb", "Polar Express", 1, "null", &ep("two", 2, "null", "b"))
    );
    let workers = Arc::new(Barrier::new(2));
    let report = search_with(&config, "polar", |url| {
        workers.wait();
        if url.host_str() == Some("a.example") {
            Err("could not load catalog".into())
        } else {
            Ok(second.as_bytes().to_vec())
        }
    })
    .unwrap();
    assert_eq!(report.available_sources, ["b"]);
    assert_eq!(report.problems[0].source_id, "a");
    assert_eq!(report.shows[0].episodes[0].variants[0].source_id, "b");
}

#[test]
fn alias_search_includes_the_other_sources_reliably_matched_episode() {
    let a = show(
        "studio-film",
        "Moon Rabbit",
        1,
        "\"archive:moon\"",
        &ep("A1", 1, "\"cut:one\"", "a"),
    );
    let b = show(
        "archive-film",
        "Lunar Story",
        1,
        "\"archive:moon\"",
        &ep("B1", 1, "\"cut:one\"", "b"),
    );
    let report = search(&sources(&a, &b), "MOON rabbit").unwrap();
    assert_eq!(report.shows.len(), 1);
    let episode = &report.shows[0].episodes[0];
    assert_eq!(episode.key, "id:archive:moon:s1/id:cut:one:e1");
    assert_eq!(
        episode
            .variants
            .iter()
            .map(|v| v.source_id.as_str())
            .collect::<Vec<_>>(),
        ["a", "b"]
    );
}

#[test]
fn same_title_different_seasons_or_missing_identity_stay_separate() {
    let skill = ep("movie", 1, "\"cut:one\"", "a");
    let a = show("a1", "Same Title", 1, "\"archive:same\"", &skill);
    for (season, work) in [(2, "\"archive:same\""), (1, "null")] {
        let b = show("b1", "Same Title", season, work, &skill);
        let report = search(&sources(&a, &b), "same").unwrap();
        assert_eq!(report.shows.len(), 2);
        assert!(report
            .shows
            .iter()
            .all(|s| s.episodes[0].variants.len() == 1));
    }
}

#[test]
fn ambiguous_show_claim_is_not_hidden_by_the_search_filter() {
    let a = show(
        "a1",
        "Moon",
        1,
        "\"archive:moon\"",
        &ep("A1", 1, "\"cut:one\"", "a"),
    );
    let duplicate = show(
        "a2",
        "Unknown Cut",
        1,
        "\"archive:moon\"",
        &ep("AX", 1, "\"cut:one\"", "a"),
    );
    let b = show(
        "b1",
        "Moon",
        1,
        "\"archive:moon\"",
        &ep("B1", 1, "\"cut:one\"", "b"),
    );
    let report = search(&sources(&format!("{a},{duplicate}"), &b), "moon").unwrap();
    assert_eq!(report.shows.len(), 2);
    assert!(report
        .shows
        .iter()
        .all(|s| s.episodes[0].variants.len() == 1));
}

#[test]
fn conflicting_episode_number_or_duplicate_claim_never_matches() {
    let a = show(
        "a1",
        "Moon",
        1,
        "\"archive:moon\"",
        &ep("A1", 1, "\"cut:one\"", "a"),
    );
    for b_episodes in [
        ep("B1", 2, "\"cut:one\"", "b"),
        format!(
            "{},{}",
            ep("B1", 1, "\"cut:one\"", "b"),
            ep("B2", 2, "\"cut:one\"", "b")
        ),
        ep("B1", 1, "null", "b"),
    ] {
        let report = search(
            &sources(&a, &show("b1", "Moon", 1, "\"archive:moon\"", &b_episodes)),
            "moon",
        )
        .unwrap();
        assert_eq!(report.shows.len(), 1);
        assert!(report.shows[0]
            .episodes
            .iter()
            .all(|e| e.variants.len() == 1));
    }
}

#[test]
fn fallback_preserves_episode_and_position_and_does_not_retry_failed_sources() {
    let a = show(
        "a1",
        "Moon",
        1,
        "\"archive:moon\"",
        &ep("A1", 1, "\"cut:one\"", "a"),
    );
    let b = show(
        "b1",
        "Moon",
        1,
        "\"archive:moon\"",
        &format!(
            "{},{}",
            ep("B2", 2, "\"cut:two\"", "b"),
            ep("B1", 1, "\"cut:one\"", "b")
        ),
    );
    let r = search(&sources(&a, &b), "moon").unwrap();
    let hero = &r.shows[0].episodes[0];
    let history = History::default();
    let changed = plan(
        hero,
        &history,
        &PlanOptions {
            failed_sources: vec!["a".into()],
            position_ms: Some(7350),
            ..Default::default()
        },
    )
    .unwrap();
    assert_eq!(changed.source_id, "b");
    assert_eq!(changed.episode_key, "id:archive:moon:s1/id:cut:one:e1");
    assert_eq!(changed.media_url, "https://b.example/B1.mp4");
    assert_eq!(changed.position_ms, 7350);
    assert!(plan(
        hero,
        &history,
        &PlanOptions {
            failed_sources: vec!["a".into(), "b".into()],
            ..Default::default()
        }
    )
    .is_err());
    assert!(plan(
        &r.shows[0].episodes[1],
        &history,
        &PlanOptions {
            manual_source: Some("a".into()),
            ..Default::default()
        }
    )
    .is_err());
}

#[test]
fn history_round_trip_restores_by_episode_and_manual_selection_overrides_preference() {
    let a = show(
        "a1",
        "Moon",
        1,
        "\"archive:moon\"",
        &format!(
            "{},{}",
            ep("A1", 1, "\"cut:one\"", "a"),
            ep("A2", 2, "\"cut:two\"", "a")
        ),
    );
    let b = show(
        "b1",
        "Moon",
        1,
        "\"archive:moon\"",
        &ep("B1", 1, "\"cut:one\"", "b"),
    );
    let report = search(&sources(&a, &b), "moon").unwrap();
    let episodes = &report.shows[0].episodes;
    let mut h = History::default();
    assert!(record(&mut h, &episodes[1], "b", 100).is_err());
    record(&mut h, &episodes[0], "b", 7350).unwrap();
    let reloaded: History = serde_json::from_str(&serde_json::to_string(&h).unwrap()).unwrap();
    let played = plan(&episodes[0], &reloaded, &Default::default()).unwrap();
    assert_eq!((played.source_id.as_str(), played.position_ms), ("b", 7350));
    assert_eq!(
        plan(&episodes[1], &reloaded, &Default::default())
            .unwrap()
            .position_ms,
        0
    );
    let manual = plan(
        &episodes[0],
        &reloaded,
        &PlanOptions {
            manual_source: Some("a".into()),
            ..Default::default()
        },
    )
    .unwrap();
    assert_eq!((manual.source_id.as_str(), manual.position_ms), ("a", 7350));
}

#[test]
fn rejects_duplicate_source_ids_and_insecure_catalog_or_media() {
    for raw in [
        r#"{"version":1,"sources":[{"id":"a","name":"A","kind":"https_catalog","url":"http://a.example/list"}]}"#,
        r#"{"version":1,"sources":[{"id":"a","name":"A","kind":"https_catalog","url":"https://a.example/list"},{"id":"a","name":"B","kind":"https_catalog","url":"https://b.example/list"}]}"#,
        r#"{"version":1,"sources":[{"id":"a","name":"A","kind":"https_catalog","url":"https://user@a.example/list"}]}"#,
        r#"{"version":1,"sources":[{"id":"a","name":"A","kind":"inline_catalog","shows":[{"id":"x","title":"X","season":1,"episodes":[{"id":"x1","number":1,"media_url":"file:///tmp/unsafe.mp4"}]}]}]}"#,
    ] {
        assert!(SourceConfig::parse(raw).is_err());
    }
}

#[test]
fn wire_search_and_plan_preserve_the_shared_episode_id() {
    let config = sources(
        &show(
            "a1",
            "Moon",
            1,
            "\"archive:moon\"",
            &ep("A1", 1, "\"cut:one\"", "a"),
        ),
        &show(
            "b1",
            "Moon",
            1,
            "\"archive:moon\"",
            &ep("B1", 1, "\"cut:one\"", "b"),
        ),
    );
    let lookup = yg_anime_engine::wire::call(
        &serde_json::json!({"op":"search","config":config,"query":"moon"}).to_string(),
    );
    let episode = &lookup["data"]["shows"][0]["episodes"][0];
    assert_eq!(episode["key"], "id:archive:moon:s1/id:cut:one:e1");
    let choice = yg_anime_engine::wire::call(&serde_json::json!({"op":"plan","episode":episode,"history":{},"options":{"failed_sources":["a"],"position_ms":7350}}).to_string());
    assert_eq!(choice["data"]["source_id"], "b");
    assert_eq!(choice["data"]["position_ms"], 7350);
}

/// AniCh 第二阶段：非 kazumi 直链必须推 hls/mp4，AnimeVideo 才能选对 MediaSource。
#[test]
fn anich_direct_link_media_type_is_inferred() {
    assert_eq!(infer_play_media_type("https://cdn.example/a/08/playlist.m3u8"), Some("hls"));
    assert_eq!(infer_play_media_type("https://cdn.example/x.mp4"), Some("mp4"));
    assert_eq!(infer_play_media_type("https://cdn.example/x.mp4?token=abc"), Some("mp4"));
    assert_eq!(infer_play_media_type("https://cdn.example/index.m3u8?a=1"), Some("hls"));
    assert_eq!(infer_play_media_type("https://cdn.example/video/12345"), None);
    // wire plan：非 kazumi show_key 的直链也要带 media_type=hls。
    let episode = serde_json::json!({
        "key":"anich:39419:8","show_key":"anich:39419","show_title":"学生会也有洞！",
        "number":8,"variants":[{"source_id":"anich:0","source_name":"简中",
            "media_url":"https://akua.example/08/playlist.m3u8","page_url":null}]
    });
    let choice = yg_anime_engine::wire::call(
        &serde_json::json!({"op":"plan","episode":episode,"history":{},"options":{}}).to_string(),
    );
    assert!(choice["error"].is_null(), "plan error: {choice}");
    assert_eq!(choice["data"]["media_type"], "hls");
    assert_eq!(choice["data"]["media_url"], "https://akua.example/08/playlist.m3u8");
}
