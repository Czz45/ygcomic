use serde_json::{json, Value};
use yg_anime_engine::wire::call;

const REPO: &str = "https://rules.example.org/custom/index.json";
const SEARCH_URL: &str = "https://catalog.example.org/base/api/search?q=demo";

fn wire(op: Value) -> Value {
    call(&op.to_string())
}

fn data(op: Value) -> Value {
    let response = wire(op);
    assert!(response.get("error").is_none(), "{response}");
    response["data"].clone()
}

fn old_rule(name: &str, enabled: bool, endpoint: &str) -> Value {
    json!({"repository":REPO,"enabled":enabled,"rule":{
        "name":name,"version":"1.0","base_url":"https://catalog.example.org/base/",
        "search_url":"","search_list":"","search_name":"","search_result":"",
        "chapter_roads":"//","chapter_result":"//li/a",
        "search_api":{"request":{"method":"GET","url":endpoint,"query":{"q":"@keyword"}},
            "listPath":"$.data[*]","namePath":"$.name","sourcePath":"$.id","sourceTemplate":"show/@source"}
    }})
}

#[test]
fn old_relative_api_paths_keep_base_directory_and_stay_same_origin() {
    let registry = json!({"version":1,"repositories":[REPO],"installed":[old_rule("ready", true, "api/search")]});
    let plans = data(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    assert_eq!(plans[0]["url"], SEARCH_URL);
    let results = data(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo","id":plans[0]["id"],
        "page_url":SEARCH_URL,"body":r#"{"data":[{"name":"Demo","id":"123"}]}"#}));
    let chapters = data(json!({"op":"kazumi_chapters","registry":registry,"show_key":results["shows"][0]["key"]}));
    assert_eq!(chapters["url"], "https://catalog.example.org/base/show/123");

    let bad = json!({"api":"5","type":"anime","name":"new-rule","version":"1.0",
        "baseURL":"https://catalog.example.org/base/","searchMode":"api",
        "searchApiConfig":{"request":{"method":"GET","url":"https://other.example.org/find","query":{"q":"@keyword"}},
        "listPath":"$.data[*]","namePath":"$.name","sourcePath":"$.id","sourceTemplate":"show/@source"}});
    assert_eq!(wire(json!({"op":"kazumi_import_rule","registry":registry,"body":bad.to_string()}))["error"], "kazumi_unsupported_search_api");
}

#[test]
fn single_incompatible_old_rule_is_manageable_but_never_runs() {
    let legacy_endpoint = format!("/{}", "a".repeat(1100)); // Fits v256's URL budget, but not the current template budget.
    let installed = [("ready", true, "/api/search"), ("old-pattern", true, legacy_endpoint.as_str()),
        ("paused", false, "/api/search")].map(|(name, enabled, endpoint)| {
        let mut entry = old_rule(name, enabled, endpoint);
        entry["rule"]["search_api"]["sourceTemplate"] = json!("/show/@source");
        entry
    });
    let registry = json!({"version":1,"repositories":[REPO],"installed":installed});
    let original = &registry["installed"][1];
    let summary = data(json!({"op":"kazumi_summary","registry":registry}));
    assert_eq!(summary["repositories"][1]["url"], REPO);
    let rules = summary["installed"].as_array().unwrap();
    assert_eq!(rules.len(), 3);
    let blocked = &rules[1];
    let blocked_id = &blocked["id"];
    assert_eq!(blocked["name"], "old-pattern");
    assert_eq!(blocked["enabled"], true);
    assert_eq!(blocked["rule_problem"], "kazumi_unsupported_search_api");
    assert_eq!(rules[2]["enabled"], false);

    let plans = data(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    assert_eq!(plans.as_array().unwrap().len(), 2);
    assert_eq!(plans[0]["url"], "https://catalog.example.org/api/search?q=demo");
    assert!(plans[1]["url"].is_null());
    assert_eq!(plans[1]["error"], "kazumi_unsupported_search_api");
    let consumed = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo","id":blocked_id,
        "page_url":"https://catalog.example.org/","body":"{}"}));
    assert_eq!(consumed["error"], "kazumi_unsupported_search_api");

    let preview = data(json!({"op":"kazumi_consume_download","registry":registry,
        "fetch":{"action":"preview","url":REPO},"downloaded_url":REPO,"body":"[]"}));
    assert_eq!(preview["repository"]["url"], REPO);
    let off = data(json!({"op":"kazumi_set_enabled","registry":registry,"id":blocked_id,"enabled":false}));
    let updated = &off["registry"];
    assert_eq!(updated["repositories"], registry["repositories"]);
    assert_eq!(off["summary"]["installed"].as_array().unwrap().len(), 3);
    assert_eq!(off["summary"]["installed"][0]["enabled"], true);
    assert_eq!(off["summary"]["installed"][1]["enabled"], false);
    assert_eq!(off["summary"]["installed"][2]["enabled"], false);
    assert_eq!(updated["installed"][1]["repository"], original["repository"]);
    for (name, value) in original["rule"].as_object().unwrap() {
        if name == "search_api" {
            assert_eq!(updated["installed"][1]["rule"][name]["request"]["url"], legacy_endpoint);
            assert_eq!(updated["installed"][1]["rule"][name]["sourceTemplate"], value["sourceTemplate"]);
        } else {
            assert_eq!(updated["installed"][1]["rule"][name], *value);
        }
    }
    assert_eq!(wire(json!({"op":"kazumi_set_enabled","registry":updated,"id":blocked_id,"enabled":true}))["error"], "kazumi_unsupported_search_api");
    let removed = data(json!({"op":"kazumi_remove","registry":updated,"id":blocked_id}));
    assert_eq!(removed["registry"]["repositories"], registry["repositories"]);
    assert_eq!(removed["registry"]["installed"].as_array().unwrap().len(), 2);
    assert_eq!(removed["summary"]["installed"][0]["enabled"], true);
    assert_eq!(removed["summary"]["installed"][1]["enabled"], false);
}
