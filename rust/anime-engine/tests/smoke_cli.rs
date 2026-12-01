use std::{fs, process::Command};

#[test]
fn shows_usage_and_exits_nonzero_for_incomplete_input() {
    let result = Command::new(env!("CARGO_BIN_EXE_anime-smoke"))
        .output()
        .unwrap();
    assert!(!result.status.success());
    assert!(String::from_utf8_lossy(&result.stderr).contains("usage: anime-smoke"));
}

#[test]
fn a_pair_of_separate_imports_uses_both_files_before_running_the_gate() {
    let path = std::env::temp_dir();
    let a = path.join(format!("yg-anime-import-a-{}.json", std::process::id()));
    let b = path.join(format!("yg-anime-import-b-{}.json", std::process::id()));
    fs::write(
        &a,
        r#"{"version":1,"sources":[{"id":"a","name":"A","kind":"inline_catalog","shows":[]}]}"#,
    )
    .unwrap();
    fs::write(
        &b,
        r#"{"version":1,"sources":[{"id":"b","name":"B","kind":"inline_catalog","shows":[]}]}"#,
    )
    .unwrap();
    let result = Command::new(env!("CARGO_BIN_EXE_anime-smoke"))
        .arg("--merge")
        .arg(&a)
        .arg(&b)
        .args(["Moon Rabbit", "1", "1", "1000"])
        .output()
        .unwrap();
    fs::remove_file(a).unwrap();
    fs::remove_file(b).unwrap();
    assert!(!result.status.success());
    assert!(String::from_utf8_lossy(&result.stdout).contains("second_import_sources=2"));
    assert!(String::from_utf8_lossy(&result.stderr)
        .contains("gate_requires_two_distinct_https_catalogs"));
}

#[test]
fn controlled_kazumi_fixture_rejects_an_index_without_the_requested_rule() {
    let dir = std::env::temp_dir();
    let fixture = dir.join(format!("yg-kazumi-smoke-{}.json", std::process::id()));
    fs::write(&fixture, r#"{"index_url":"https://fixture.example.org/kazumi/index.json","rule_name":"sample","responses":{"https://fixture.example.org/kazumi/index.json":"[]"}}"#).unwrap();
    let result = Command::new(env!("CARGO_BIN_EXE_anime-smoke"))
        .arg("--kazumi-fixture")
        .arg(&fixture)
        .args(["Film", "1", "1000"])
        .output()
        .unwrap();
    fs::remove_file(fixture).unwrap();
    assert!(!result.status.success());
    assert!(String::from_utf8_lossy(&result.stderr).contains("kazumi_fixture_rule_not_found"));
}

#[test]
fn a_local_catalog_pair_cannot_satisfy_the_live_source_gate() {
    let config_path =
        std::env::temp_dir().join(format!("yg-anime-smoke-config-{}.json", std::process::id()));
    fs::write(&config_path, r#"{"version":1,"sources":[{"id":"a","name":"A","kind":"inline_catalog","shows":[]},{"id":"b","name":"B","kind":"inline_catalog","shows":[]}]}"#).unwrap();
    let result = Command::new(env!("CARGO_BIN_EXE_anime-smoke"))
        .arg(&config_path)
        .args(["Moon Rabbit", "1", "1", "1000"])
        .output()
        .unwrap();
    fs::remove_file(&config_path).unwrap();
    assert!(!result.status.success());
    assert!(String::from_utf8_lossy(&result.stderr)
        .contains("gate_requires_two_distinct_https_catalogs"));
}
