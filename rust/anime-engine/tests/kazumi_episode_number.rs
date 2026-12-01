use serde_json::{json, Value};
use yg_anime_engine::wire::call;

fn wire(value: Value) -> Value { call(&value.to_string()) }

fn import(rule: Value) -> Value {
    let response = wire(json!({"op":"kazumi_import_rule", "body":rule.to_string()}));
    assert!(response.get("error").is_none(), "{response}");
    response["data"].clone()
}

fn number_at(episodes: &[Value], url: &str) -> u64 {
    episodes.iter()
        .find(|e| e["variants"][0]["page_url"].as_str() == Some(url))
        .unwrap_or_else(|| panic!("missing episode for {url}"))["number"]
        .as_u64().unwrap()
}

#[test]
fn titled_labels_yield_episode_number_while_ambiguous_ones_stay_zero() {
    let installed = import(json!({"api":"5","type":"anime","name":"fixture-num","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchURL":"/find?q=@keyword",
        "searchList":"//li", "searchName":"./a", "searchResult":"./a",
        "chapterRoads":"//ul[@class='episodes']", "chapterResult":"//li/a"}));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"<ul><li><a href='/show/1'>Demo</a></li></ul>"}));
    let key = &found["data"]["shows"][0]["key"];
    let out = wire(json!({"op":"kazumi_chapters","registry":registry,"show_key":key,"page":{
        "url":"https://catalog.example.org/show/1",
        "body":r#"<ul class='episodes'>
          <li><a href='/p/1'>第01话 启程</a></li>
          <li><a href='/p/2'>02 战斗</a></li>
          <li><a href='/p/3'>EP03 终章</a></li>
          <li><a href='/p/4'>Special 1</a></li>
          <li><a href='/p/5'>1.5</a></li>
          <li><a href='/p/6'>第2集</a></li>
          <li><a href='/p/7'>第01集</a></li>
        </ul>"#}}));
    let episodes = out["data"]["shows"][0]["episodes"].as_array().expect("HTML chapters must parse");
    assert_eq!(number_at(episodes, "https://catalog.example.org/p/1"), 1, "第01话 启程");
    assert_eq!(number_at(episodes, "https://catalog.example.org/p/2"), 2, "02 战斗");
    assert_eq!(number_at(episodes, "https://catalog.example.org/p/3"), 3, "EP03 终章");
    assert_eq!(number_at(episodes, "https://catalog.example.org/p/4"), 0, "Special 1 must stay 0");
    assert_eq!(number_at(episodes, "https://catalog.example.org/p/5"), 0, "1.5 must stay 0");
    assert_eq!(number_at(episodes, "https://catalog.example.org/p/6"), 2, "第2集");
    assert_eq!(number_at(episodes, "https://catalog.example.org/p/7"), 1, "第01集");
}
