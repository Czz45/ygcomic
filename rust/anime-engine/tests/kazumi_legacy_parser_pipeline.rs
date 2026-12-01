//! 293 回归：useLegacyParser=true 的规则不再被判 unsupported_player，
//! Episode 带 use_legacy_parser 标记进入播放链路，安全闸保持。
//! 全部受控 fixture，证明的是链路接线，不是真源实播。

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
<ul class='episodes'><li><a href='/play/b/1'>第1集</a></li></ul>"#;

/// useLegacyParser=true + useNativePlayer=true + referer 空 + xpath 章节，
/// 与真实 legacy 规则(xfdmneo)同形；legacy 参数可切换做对照。
fn legacy_rule(legacy: bool) -> Value {
    json!({"api":"6","type":"anime","name":"legacy-pipeline","version":"1.0",
        "useNativePlayer":true,"useLegacyParser":legacy,"referer":"","userAgent":"",
        "baseURL":"https://catalog.example.org/", "searchURL":"/find?q=@keyword",
        "searchList":"//li", "searchName":"./a", "searchResult":"./a",
        "chapterRoads":"//ul[@class='episodes']", "chapterResult":"//li/a"})
}

fn fixture(legacy: bool) -> (Value, Vec<Value>) {
    let installed = import(legacy_rule(legacy));
    let registry = installed["registry"].clone();
    let plans = wire(json!({"op":"kazumi_search_plans","registry":&registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":&registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"<ul><li><a href='/show/1'>Demo</a></li></ul>"}));
    let key = &found["data"]["shows"][0]["key"];
    let chapters = wire(json!({"op":"kazumi_chapters","registry":&registry,"show_key":key,"page":{
        "url":"https://catalog.example.org/show/1","body":CHAPTER_HTML}}));
    assert!(chapters.get("error").is_none(), "legacy rule must reach chapters: {chapters}");
    let episodes = chapters["data"]["shows"][0]["episodes"].as_array().unwrap().clone();
    (registry, episodes)
}

#[test]
fn legacy_rule_is_not_tagged_unsupported_player() {
    let installed = import(legacy_rule(true));
    let registry = installed["registry"].clone();
    let plans = wire(json!({"op":"kazumi_search_plans","registry":&registry,"query":"demo"}));
    assert!(
        plans["data"][0]["playbackProblem"].is_null(),
        "legacy rule must not be tagged unsupported_player: {plans}"
    );
}

#[test]
fn legacy_episode_carries_flag_and_reaches_native_plan() {
    let (registry, episodes) = fixture(true);
    let ep = &episodes[0];
    assert_eq!(ep["use_legacy_parser"], true, "episode must carry legacy flag: {ep}");
    let page_url = ep["variants"][0]["page_url"].as_str().unwrap();
    let media = wire(json!({"op":"kazumi_media","registry":&registry,"episode":ep,
        "page":{"url":page_url,"contentType":"text/html",
                "body":"<video><source src='/media/ep1.mp4' type='video/mp4'></video>"}}));
    assert!(media["error"].is_null(), "legacy rule must reach media: {media}");
    let plan = wire(json!({"op":"plan","episode":&media["data"]["episode"],"history":{"entries":[]},"options":{}}));
    assert_eq!(plan["data"]["media_url"], "https://catalog.example.org/media/ep1.mp4", "{plan}");
}

#[test]
fn non_legacy_episode_keeps_existing_behavior() {
    let (_registry, episodes) = fixture(false);
    let ep = &episodes[0];
    assert!(!ep["use_legacy_parser"].as_bool().unwrap_or(false), "non-legacy episode must not carry legacy flag: {ep}");
}

#[test]
fn legacy_rule_security_guards_still_reject() {
    let (registry, episodes) = fixture(true);
    let ep = &episodes[0];
    let url = ep["variants"][0]["page_url"].as_str().unwrap();
    // no standard media tag -> still explicitly unsupported, no guessing
    let unsupported = wire(json!({"op":"kazumi_media","registry":&registry,"episode":ep,
        "page":{"url":url,"contentType":"text/html","body":"<script>player('x.mp4')</script>"}}));
    assert_eq!(unsupported["error"], "kazumi_media_no_standard_tags", "{unsupported}");
    // cross-origin page -> never enters the pipeline
    let cross = wire(json!({"op":"kazumi_media","registry":&registry,"episode":ep,
        "page":{"url":"https://evil.example.org/play/b/1","contentType":"text/html",
                "body":"<video><source src='/media/x.mp4' type='video/mp4'></video>"}}));
    assert_eq!(cross["error"], "kazumi_cross_origin_page", "{cross}");
}
