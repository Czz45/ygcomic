//! End-to-end regression for the supported-media playback path:
//!   selected source / road / episode -> site-provided standard media -> identity check -> native playback plan.
//! Controlled fixtures only; they prove the shared pipeline, never that a real episode plays on a device.

use serde_json::{json, Value};
use yg_anime_engine::wire::call;

fn wire(value: Value) -> Value {
    call(&value.to_string())
}

fn import(rule: Value) -> Value {
    let response = wire(json!({"op":"kazumi_import_rule", "body":rule.to_string()}));
    assert!(response.get("error").is_none(), "{response}");
    response["data"].clone()
}

const CHAPTER_HTML: &str = r#"
<ul class='episodes'><li><a href='/play/a/1'>第1集</a></li></ul>
<ul class='episodes'>
  <li><a href='/play/b/1'>第1集</a></li>
  <li><a href='/play/b/2'>第2集</a></li>
</ul>"#;

/// Import a two-road XPath rule, search, then read chapters. Returns (registry, episodes).
fn fixture() -> (Value, Vec<Value>) {
    let installed = import(json!({"api":"5","type":"anime","name":"fixture-pipeline","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchURL":"/find?q=@keyword",
        "searchList":"//li", "searchName":"./a", "searchResult":"./a",
        "chapterRoads":"//ul[@class='episodes']", "chapterResult":"//li/a"}));
    let registry = installed["registry"].clone();
    let plans = wire(json!({"op":"kazumi_search_plans","registry":&registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":&registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"<ul><li><a href='/show/1'>Demo</a></li></ul>"}));
    let key = &found["data"]["shows"][0]["key"];
    let chapters = wire(json!({"op":"kazumi_chapters","registry":&registry,"show_key":key,"page":{
        "url":"https://catalog.example.org/show/1","body":CHAPTER_HTML}}));
    let episodes = chapters["data"]["shows"][0]["episodes"].as_array().unwrap().clone();
    (registry, episodes)
}

fn at<'a>(episodes: &'a [Value], path: &str) -> &'a Value {
    episodes
        .iter()
        .find(|e| e["variants"][0]["page_url"].as_str() == Some(path))
        .unwrap_or_else(|| panic!("no episode with page_url {path}"))
}

#[test]
fn supported_media_result_goes_from_selected_road_and_episode_to_native_plan() {
    let (registry, episodes) = fixture();
    let ep = at(&episodes, "https://catalog.example.org/play/b/2");
    assert_eq!(ep["road_index"], 2, "second road keeps its identity");
    assert_eq!(ep["number"], 2, "real episode number, not list position");
    let page_url = ep["variants"][0]["page_url"].as_str().unwrap();

    // Site explicitly serves a standard media tag to the client.
    let media = wire(json!({"op":"kazumi_media","registry":&registry,"episode":ep,
        "page":{"url":page_url,"contentType":"text/html",
                "body":"<video><source src='/media/b2.mp4' type='video/mp4'></video>"}}));
    assert!(media["error"].is_null(), "{media}");
    let resolved = &media["data"]["episode"];
    assert_eq!(resolved["key"], ep["key"], "identity must survive media resolution");

    // Resolved media enters the original playback plan.
    let plan = wire(json!({"op":"plan","episode":resolved,"history":{"entries":[]},"options":{}}));
    assert_eq!(plan["data"]["media_url"], "https://catalog.example.org/media/b2.mp4", "{plan}");
    assert_eq!(plan["data"]["media_type"], "mp4", "{plan}");
    assert_eq!(plan["data"]["episode_key"], ep["key"], "{plan}");
}

#[test]
fn stale_page_body_cannot_replace_the_selected_episode_media() {
    let (registry, episodes) = fixture();
    let stale_body = "<video><source src='/media/b2.mp4' type='video/mp4'></video>";

    // The user is on road B episode 1, but an in-flight response for episode 2 arrives late.
    let selected = at(&episodes, "https://catalog.example.org/play/b/1");
    let stale = wire(json!({"op":"kazumi_media","registry":&registry,"episode":selected,
        "page":{"url":"https://catalog.example.org/play/b/2","contentType":"text/html","body":stale_body}}));
    assert_eq!(stale["error"], "invalid_episode_key", "stale episode page must not attach media to the current episode: {stale}");

    // Switching road: episode on road A must not take road B's page body.
    let selected_a = at(&episodes, "https://catalog.example.org/play/a/1");
    let cross_road = wire(json!({"op":"kazumi_media","registry":&registry,"episode":selected_a,
        "page":{"url":"https://catalog.example.org/play/b/1","contentType":"text/html","body":stale_body}}));
    assert_eq!(cross_road["error"], "invalid_episode_key", "another road's page must not attach media: {cross_road}");
}

#[test]
fn unsupported_or_cross_authorized_results_are_explicitly_rejected() {
    let (registry, episodes) = fixture();
    let ep = at(&episodes, "https://catalog.example.org/play/b/1");
    let url = ep["variants"][0]["page_url"].as_str().unwrap();

    // WebView/script player page: no standard media tag -> explicitly unsupported, no guessing.
    let unsupported = wire(json!({"op":"kazumi_media","registry":&registry,"episode":ep,
        "page":{"url":url,"contentType":"text/html","body":"<script>player('x.mp4')</script>"}}));
    assert_eq!(unsupported["error"], "kazumi_media_no_standard_tags", "{unsupported}");

    // Cross-origin page target -> never enters the pipeline.
    let cross = wire(json!({"op":"kazumi_media","registry":&registry,"episode":ep,
        "page":{"url":"https://evil.example.org/play/b/1","contentType":"text/html",
                "body":"<video><source src='/media/x.mp4' type='video/mp4'></video>"}}));
    assert_eq!(cross["error"], "kazumi_cross_origin_page", "{cross}");
}
