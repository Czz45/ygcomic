use serde_json::{json, Value};
use yg_anime_engine::{catalog::SourceConfig, wire::call};

fn source(id: &str, name: &str) -> Value {
    json!({"id": id, "name": name, "kind": "https_catalog", "url": format!("https://{id}.example/catalog.json")})
}

fn config(sources: Vec<Value>) -> String {
    json!({"version": 1, "sources": sources}).to_string()
}

#[test]
fn successive_single_imports_and_duplicate_replacement_keep_other_sources() {
    let one = SourceConfig::import(None, &config(vec![source("a", "First")])).unwrap();
    let two = SourceConfig::import(Some(&one), &config(vec![source("b", "Second")])).unwrap();
    assert_eq!(two.source_count(), 2);
    let replaced =
        SourceConfig::import(Some(&two), &config(vec![source("a", "First updated")])).unwrap();
    let sources = serde_json::to_value(replaced).unwrap();
    assert_eq!(
        sources["sources"],
        json!([source("a", "First updated"), source("b", "Second")])
    );
}

#[test]
fn third_distinct_source_or_invalid_bundle_does_not_change_previous_config() {
    let old = config(vec![source("a", "A"), source("b", "B")]);
    let limit = call(
        &json!({"op":"import_sources","current":serde_json::from_str::<Value>(&old).unwrap(),
        "config":config(vec![source("a", "Unwanted replacement"), source("c", "Third")])})
        .to_string(),
    );
    assert_eq!(limit, json!({"error":"too_many_sources"}));
    let original = SourceConfig::parse(&old).unwrap();
    let invalid = config(vec![source("a", "Other"), source("a", "Duplicate ID")]);
    assert!(SourceConfig::import(Some(&original), &invalid).is_err());
    assert_eq!(
        serde_json::to_value(original).unwrap()["sources"],
        json!([source("a", "A"), source("b", "B")])
    );
}

#[test]
fn original_combined_bundle_imports_with_bom_and_survives_serialization() {
    let raw = format!(
        "\u{feff}{}",
        config(vec![source("a", "One"), source("b", "Two")])
    );
    let result = call(&json!({"op":"import_sources","config":raw}).to_string());
    assert_eq!(result["data"]["source_count"], 2);
    let saved = result["data"]["config"].to_string();
    assert_eq!(SourceConfig::parse(&saved).unwrap().source_count(), 2);
}
