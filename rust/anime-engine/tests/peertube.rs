use std::sync::Mutex;
use yg_anime_engine::catalog::{locate_show_with, locate_with, search_with, SourceConfig};

#[test]
fn shelf_reopens_the_exact_season_and_lists_its_episodes_without_searching_titles() {
    let mut input = serde_json::to_value(config()).unwrap();
    input["sources"][0]["shows"][0]["episodes"]
        .as_array_mut()
        .unwrap()
        .push(serde_json::json!({
            "video_id":"00000000-0000-4000-8000-000000000004", "number":4
        }));
    let config = SourceConfig::parse(&input.to_string()).unwrap();
    let report = locate_show_with(&config, "id:archive:moon:s1", |url| {
        let uuid = url.path().strip_prefix("/api/v1/videos/").unwrap();
        Ok(detail(uuid, url.host_str().unwrap(), 1))
    })
    .unwrap();
    assert_eq!(report.shows.len(), 1);
    assert_eq!(report.shows[0].key, "id:archive:moon:s1");
    assert_eq!(
        report.shows[0]
            .episodes
            .iter()
            .map(|ep| (ep.number, ep.variants.len()))
            .collect::<Vec<_>>(),
        [(3, 2), (4, 1)]
    );
    let missing = locate_show_with(&config, "id:archive:moon:s2", |_| {
        panic!("must not fetch another season")
    })
    .unwrap();
    assert!(missing.shows.is_empty());
}

#[test]
fn shelf_reopens_a_saved_source_local_show_without_joining_another_source() {
    let report = locate_show_with(&config(), "src:b:moon:s1", |url| {
        assert_eq!(url.host_str(), Some("b.example"));
        Ok(detail(B, "b.example", 1))
    })
    .unwrap();
    assert!(report.problems.is_empty());
    assert_eq!(report.shows[0].key, "src:b:moon:s1");
    assert_eq!(report.shows[0].episodes[0].variants.len(), 1);
    assert_eq!(report.shows[0].episodes[0].variants[0].source_id, "b");
}

const A: &str = "00000000-0000-4000-8000-000000000001";
const B: &str = "00000000-0000-4000-8000-000000000002";

fn config() -> SourceConfig {
    config_with_episode_numbers(3, 3)
}

fn config_with_episode_numbers(a: u32, b: u32) -> SourceConfig {
    fn source(id: &str, uuid: &str, number: u32) -> serde_json::Value {
        serde_json::json!({
            "id": id, "name": id, "kind": "peertube", "base_url": format!("https://{id}.example"),
            "shows": [{
                "id": "moon", "title": "Lunar Journey", "season": 1, "external_id": "archive:moon",
                "aliases": ["Lunar Journey"], "episodes": [{
                    "video_id": uuid, "number": number, "match_id": "cut:three"
                }]
            }]
        })
    }
    SourceConfig::parse(
        &serde_json::json!({"version": 1, "sources": [source("a", A, a), source("b", B, b)]})
            .to_string(),
    )
    .unwrap()
}

fn detail(uuid: &str, host: &str, privacy: u32) -> Vec<u8> {
    serde_json::json!({"uuid": uuid, "privacy": {"id": privacy}, "files": [
        {"resolution": {"id": 1080}, "fileUrl": format!("https://{host}/large.mp4")},
        {"resolution": {"id": 720}, "fileUrl": format!("https://{host}/normal.mp4")},
        {"resolution": {"id": 480}, "fileUrl": format!("https://{host}/small.mp4")},
        {"resolution": {"id": 0}, "fileUrl": format!("https://{host}/only-audio.mp4")}
    ]})
    .to_string()
    .into_bytes()
}

#[test]
fn search_uses_both_live_apis_and_resolves_their_exact_mapped_videos() {
    let paths = Mutex::new(Vec::new());
    let config = config();
    config.verify_two_remote_catalogs().unwrap();
    let report = search_with(&config, "Lunar Journey", |url| {
        let host = url.host_str().unwrap();
        let uuid = if host == "a.example" { A } else { B };
        paths
            .lock()
            .unwrap()
            .push((host.to_owned(), url.path().to_owned()));
        if url.path() == "/api/v1/search/videos" {
            assert!(url
                .query_pairs()
                .any(|(key, value)| key == "search" && value == "Lunar Journey"));
            Ok(
                serde_json::json!({"data": [{"uuid": uuid}, {"uuid": "unmapped"}]})
                    .to_string()
                    .into_bytes(),
            )
        } else {
            assert_eq!(url.path(), format!("/api/v1/videos/{uuid}"));
            Ok(detail(uuid, host, 1))
        }
    })
    .unwrap();
    assert!(report.problems.is_empty());
    assert_eq!(paths.into_inner().unwrap().len(), 4);
    assert_eq!(report.shows.len(), 1);
    let episode = &report.shows[0].episodes[0];
    assert_eq!(episode.key, "id:archive:moon:s1/id:cut:three:e3");
    assert_eq!(
        episode
            .variants
            .iter()
            .map(|v| v.media_url.as_str())
            .collect::<Vec<_>>(),
        [
            "https://a.example/normal.mp4",
            "https://b.example/normal.mp4"
        ]
    );
}

#[test]
fn private_and_wrong_details_do_not_become_playable_variants() {
    let report = search_with(&config(), "Lunar Journey", |url| {
        let host = url.host_str().unwrap();
        let uuid = if host == "a.example" { A } else { B };
        if url.path() == "/api/v1/search/videos" {
            Ok(serde_json::json!({"data": [{"uuid": uuid}]})
                .to_string()
                .into_bytes())
        } else {
            Ok(detail(
                if host == "a.example" { A } else { A },
                host,
                if host == "a.example" { 3 } else { 1 },
            ))
        }
    })
    .unwrap();
    assert_eq!(report.problems.len(), 2);
    assert!(report.shows.is_empty());
}

#[test]
fn resume_resolves_details_by_stable_episode_key_without_a_title_guess() {
    let key = "id:archive:moon:s1/id:cut:three:e3";
    let report = locate_with(&config(), key, |url| {
        let host = url.host_str().unwrap();
        let uuid = if host == "a.example" { A } else { B };
        assert_eq!(url.path(), format!("/api/v1/videos/{uuid}"));
        Ok(detail(uuid, host, 1))
    })
    .unwrap();
    assert_eq!(report.shows[0].episodes[0].key, key);
    assert_eq!(report.shows[0].episodes[0].variants.len(), 2);
}

#[test]
fn reopening_a_source_local_episode_never_remaps_it_to_a_conflicting_claim() {
    let config = config_with_episode_numbers(3, 4);
    let search = search_with(&config, "Lunar Journey", |url| {
        let host = url.host_str().unwrap();
        let uuid = if host == "a.example" { A } else { B };
        if url.path().ends_with("/search/videos") {
            Ok(serde_json::json!({"data": [{"uuid": uuid}]})
                .to_string()
                .into_bytes())
        } else {
            Ok(detail(uuid, host, 1))
        }
    })
    .unwrap();
    let episode = search.shows[0]
        .episodes
        .iter()
        .find(|episode| episode.number == 3)
        .unwrap();
    assert_eq!(episode.variants.len(), 1);
    assert!(episode.key.contains("/src:a:"));
    let resumed = locate_with(&config, &episode.key, |url| {
        assert_eq!(url.host_str(), Some("a.example"));
        assert_eq!(url.path(), format!("/api/v1/videos/{A}"));
        Ok(detail(A, "a.example", 1))
    })
    .unwrap();
    assert_eq!(resumed.problems.len(), 0);
    assert_eq!(resumed.shows[0].episodes[0].key, episode.key);
    assert_eq!(resumed.shows[0].episodes[0].variants.len(), 1);
    assert_eq!(resumed.shows[0].episodes[0].variants[0].source_id, "a");
}
