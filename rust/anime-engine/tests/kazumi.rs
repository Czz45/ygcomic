use serde_json::{json, Value};
use url::Url;
use yg_anime_engine::kazumi::Registry;

const REPO_A: &str = "https://repo.example.org/a/index.json";
const REPO_B: &str = "https://repo.example.org/b/index.json";
const FILM: &str = "https://catalog.example.org/watch/one.mp4";

fn index(names: &[&str]) -> Value {
    json!(names.iter().map(|name| json!({"name":name,"version":"1.0","useNativePlayer":true,"antiCrawlerEnabled":false,"author":"Fixture","lastUpdate":1})).collect::<Vec<_>>())
}

fn rule(name: &str) -> Value {
    json!({"api":"5","type":"anime","name":name,"version":"1.0","useNativePlayer":true,
        "baseURL":"https://catalog.example.org/", "searchURL":"/find?q=@keyword",
        "searchList":"//li[@class='hit']", "searchName":"//h2/a", "searchResult":"//h2/a",
        "chapterRoads":"//ul[@class='episodes']", "chapterResult":"//li/a"})
}

fn load(url: &Url) -> Result<Vec<u8>, String> {
    let content = match (url.host_str().unwrap(), url.path()) {
        ("repo.example.org", "/a/index.json") => index(&["sample", "extra"]),
        ("repo.example.org", "/b/index.json") => index(&["sample"]),
        ("repo.example.org", "/a/sample.json" | "/b/sample.json") => rule("sample"),
        ("repo.example.org", "/a/extra.json") => rule("extra"),
        ("catalog.example.org", "/find") => {
            assert_eq!(url.query_pairs().next().unwrap().1, "Film & story");
            return Ok(br#"<ul><li class="hit"><h2><a href="/show/1">Film &amp; story</a></h2></li><li class="hit"><h2><a href="/show/2">Other result</a></h2></li></ul>"#.to_vec());
        }
        ("catalog.example.org", "/show/1") => return Ok(br#"<ul class="episodes"><li><a href="/episode/1">Episode 1</a></li></ul><ul class="elsewhere"><li><a href="/should-not-use">wrong</a></li></ul>"#.to_vec()),
        ("catalog.example.org", "/episode/1") => return Ok(format!("<script>runThis()</script><video><source src=\"{FILM}\" type=\"video/mp4\"></video>").into_bytes()),
        _ => return Err("unexpected_request".into()),
    };
    Ok(content.to_string().into_bytes())
}

#[test]
fn default_repository_is_listed_without_downloading_or_installing() {
    let registry = Registry::default();
    let summary = registry.summary();
    assert_eq!(summary.repositories.len(), 1);
    assert!(summary.repositories[0].official);
    assert!(summary.installed.is_empty());
}

#[test]
fn different_repositories_keep_same_named_rules_and_enable_at_most_two() {
    let mut registry = Registry::default();
    let a = registry.add_repository_with(REPO_A, load).unwrap();
    let b = registry.add_repository_with(REPO_B, load).unwrap();
    let first = registry
        .install_with(&a.repository.url, &a.items[0], load)
        .unwrap();
    let second = registry
        .install_with(&b.repository.url, &b.items[0], load)
        .unwrap();
    let third = registry
        .install_with(&a.repository.url, &a.items[1], load)
        .unwrap();
    assert_ne!(first.id, second.id);
    assert!(first.enabled && second.enabled && !third.enabled);
    assert_eq!(
        registry.set_enabled(&third.id, true).unwrap_err(),
        "kazumi_active_limit"
    );
    registry.set_enabled(&first.id, false).unwrap();
    registry.set_enabled(&third.id, true).unwrap();
    registry.remove(&first.id).unwrap();
    let reopened: Registry =
        serde_json::from_str(&serde_json::to_string(&registry).unwrap()).unwrap();
    assert_eq!(
        reopened
            .summary()
            .installed
            .iter()
            .map(|item| (&item.id, item.enabled))
            .collect::<Vec<_>>(),
        vec![(&second.id, true), (&third.id, true)]
    );
}

#[test]
fn invalid_indexes_duplicates_and_unsafe_paths_leave_local_state_intact() {
    let mut registry = Registry::default();
    let a = registry.add_repository_with(REPO_A, load).unwrap();
    registry.install_with(REPO_A, &a.items[0], load).unwrap();
    let before = serde_json::to_value(&registry).unwrap();
    assert_eq!(
        registry
            .add_repository_with("https://REPO.example.org:443/a/index.json", |_| panic!(
                "duplicate must not fetch"
            ))
            .unwrap_err(),
        "kazumi_duplicate_repository"
    );
    assert!(registry
        .add_repository_with("https://repo.example.org/a/%2e%2e/index.json", |_| panic!(
            "invalid path must not fetch"
        ))
        .is_err());
    assert!(registry
        .add_repository_with(REPO_B, |_| Ok(index(&["../elsewhere"])
            .to_string()
            .into_bytes()))
        .is_err());
    assert!(registry
        .add_repository_with(REPO_B, |_| Ok(index(&["Rule", "rule"])
            .to_string()
            .into_bytes()))
        .is_err());
    assert!(registry
        .add_repository_with(REPO_B, |_| Ok(b"{".to_vec()))
        .is_err());
    assert!(registry
        .preview_with(REPO_A, |_| Err("timeout".into()))
        .is_err());
    assert_eq!(
        registry
            .install_with(REPO_A, &a.items[0], |_| panic!(
                "installed rule must not be overwritten"
            ))
            .unwrap_err(),
        "kazumi_already_installed"
    );
    assert_eq!(serde_json::to_value(&registry).unwrap(), before);
}

#[test]
fn unsupported_or_mismatched_rules_are_not_installed() {
    let mut registry = Registry::default();
    let a = registry.add_repository_with(REPO_A, load).unwrap();
    let wrong_name = |_: &Url| Ok(rule("foreign").to_string().into_bytes());
    assert_eq!(
        registry
            .install_with(REPO_A, &a.items[0], wrong_name)
            .unwrap_err(),
        "kazumi_rule_mismatch"
    );
    let script_rule = |_: &Url| {
        let mut value = rule("sample");
        value["searchMode"] = json!("api");
        value["antiCrawlerConfig"] =
            json!({"enabled":true,"captchaScript":"never execute repository content"});
        Ok(value.to_string().into_bytes())
    };
    assert_eq!(
        registry
            .install_with(REPO_A, &a.items[0], script_rule)
            .unwrap_err(),
        "kazumi_unsupported_rule"
    );
    assert!(registry.summary().installed.is_empty());
}

#[test]
fn installed_xpath_rule_resolves_an_exact_show_episode_and_direct_video() {
    let mut registry = Registry::default();
    let a = registry.add_repository_with(REPO_A, load).unwrap();
    registry.install_with(REPO_A, &a.items[0], load).unwrap();
    let report = registry.search_with("Film & story", load).unwrap();
    assert_eq!(report.shows.len(), 2);
    let key = &report
        .shows
        .iter()
        .find(|s| s.title == "Film & story")
        .unwrap()
        .key;
    assert!(report.shows[0].episodes.is_empty());
    let show = registry
        .locate_show_with(key, load)
        .unwrap()
        .shows
        .remove(0);
    assert_eq!(show.episodes.len(), 1);
    let ep = show.episodes.into_iter().next().unwrap();
    assert!(
        yg_anime_engine::playback::plan(&ep, &Default::default(), &Default::default()).is_err()
    );
    let ep = registry
        .locate_episode_with(&ep.key, load)
        .unwrap()
        .shows
        .remove(0)
        .episodes
        .remove(0);
    let resolved = registry.resolve_with(ep, load).unwrap();
    let play = yg_anime_engine::playback::plan(&resolved, &Default::default(), &Default::default())
        .unwrap();
    assert_eq!(play.media_url, FILM);
}

#[test]
fn same_titles_in_two_rules_do_not_merge_and_disabled_rules_are_not_called() {
    let mut registry = Registry::default();
    let a = registry.add_repository_with(REPO_A, load).unwrap();
    let b = registry.add_repository_with(REPO_B, load).unwrap();
    let first = registry.install_with(REPO_A, &a.items[0], load).unwrap();
    registry.install_with(REPO_B, &b.items[0], load).unwrap();
    let report = registry.search_with("Film & story", load).unwrap();
    let keys: Vec<_> = report
        .shows
        .iter()
        .filter(|s| s.title == "Film & story")
        .map(|show| &show.key)
        .collect();
    assert_eq!(keys.len(), 2);
    assert_ne!(keys[0], keys[1]);
    let saved = keys.iter().find(|key| key.contains(&first.id)).unwrap();
    registry.set_enabled(&first.id, false).unwrap();
    assert!(registry
        .locate_show_with(saved, |_| panic!("disabled rule fetched"))
        .is_err());
    assert_eq!(
        registry
            .search_with("Film & story", load)
            .unwrap()
            .available_sources
            .len(),
        1
    );
}

#[test]
fn rules_never_let_dynamic_markup_or_html_be_reported_as_media() {
    let mut registry = Registry::default();
    let a = registry.add_repository_with(REPO_A, load).unwrap();
    registry.install_with(REPO_A, &a.items[0], load).unwrap();
    let show = registry
        .search_with("Film & story", load)
        .unwrap()
        .shows
        .remove(0);
    let ep = registry
        .locate_show_with(&show.key, load)
        .unwrap()
        .shows
        .remove(0)
        .episodes
        .remove(0);
    let error = registry.resolve_with(ep, |_: &Url| Ok(br#"<script>var movie = 'https://elsewhere.example.org/a.mp4'</script><video src="/playlist.m3u8"></video>"#.to_vec())).unwrap_err();
    assert_eq!(error, "kazumi_unsupported_media");
}
