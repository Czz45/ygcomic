use serde_json::{json, Value};
use yg_anime_engine::wire::call;

fn wire(op: Value) -> Value {
    call(&op.to_string())
}

fn data(op: Value) -> Value {
    let response = wire(op);
    assert!(response.get("error").is_none(), "{response}");
    response["data"].clone()
}

fn empty() -> Value {
    json!({"version":1,"repositories":[],"installed":[]})
}

fn rule(name: &str, base: &str, api: &str) -> Value {
    json!({
        "api":"8","type":"anime","name":name,"version":"1.0",
        "baseURL":base,"searchMode":"api","chapterMode":"api",
        "searchApiConfig":{"request":{"method":"GET","url":api,"query":{"q":"@keyword"}},
            "listPath":"$.data[*]","namePath":"$.name","sourcePath":"$.id"}
    })
}

#[test]
fn trusted_api_host_pairs_install_plan_and_parse() {
    for (name, base, api) in [
        ("giri", "https://ani.girigirilove.com", "https://m3u8.girigirilove.com/api.php/Vod/get_list"),
        ("xfdm", "https://next.xifanacg.com", "https://api.xifanacg.com/rest/v1/rpc/search_animes"),
        ("sorani", "https://www.sorani.net", "https://api.sorani.cc/sorani-cms/api/video"),
    ] {
        let imported = data(json!({"op":"kazumi_import_rule","registry":empty(),
            "body":rule(name, base, api).to_string()}));
        let installed = &imported["summary"]["installed"];
        assert_eq!(installed[0]["rule_problem"], Value::Null, "{name} should install cleanly: {installed}");

        let reg = imported["registry"].clone();
        let plans = data(json!({"op":"kazumi_search_plans","registry":reg,"query":"test"}));
        let plan_url = plans[0]["url"].as_str().unwrap();
        assert!(plan_url.starts_with(api) && plan_url.contains("q=test"),
            "{name} plan url must be the trusted api target with rendered query: {plan_url}");

        let consumed = data(json!({"op":"kazumi_consume_search","registry":reg,"query":"test",
            "id":plans[0]["id"],"page_url":plans[0]["url"],"body":r#"{"data":[{"name":"Demo","id":"7"}]}"#}));
        assert_eq!(consumed["shows"][0]["title"], "Demo", "{name} response must parse across the trusted pair");
    }
}

#[test]
fn non_allowlisted_cross_origin_targets_stay_blocked() {
    for (name, api) in [
        ("arbitrary", "https://evil.example.org/find"),
        ("lookalike", "https://api.sorani.cc.evil.example.org/find"),
        ("private", "https://10.0.0.5/find"),
        ("loopback", "https://127.0.0.1/find"),
        ("vpn_alias", "https://198.18.0.9/find"),
        ("other_subdomain", "https://pl.girigirilove.com/find"),
    ] {
        let response = wire(json!({"op":"kazumi_import_rule","registry":empty(),
            "body":rule(name, "https://www.sorani.net", api).to_string()}));
        assert_eq!(response["error"], "kazumi_unsupported_search_api", "{name} must stay blocked: {response}");
    }
}
