//! 目录全量导出：把某本书的目录（章节标题 + 地址）逐行打出来，
//! 用来核对「备份章号 vs 我们目录里的位置」到底差在哪。
//!
//! 用法：cargo run --example toc_list -- "源名子串" "tocUrl"

use source_engine::api::{self, BookSource};

fn main() {
    let name_filter = std::env::args().nth(1).unwrap_or_default();
    let toc_url = std::env::args().nth(2).unwrap_or_default();

    let raw = std::fs::read_to_string(r"C:\Users\Administrator\.dsh\im\bak_x\bookSource.json")
        .expect("read bookSource.json failed");
    let arr: serde_json::Value = serde_json::from_str(&raw).expect("parse failed");
    let mut src = None;
    for item in arr.as_array().expect("not array") {
        let n = item.get("bookSourceName").and_then(|v| v.as_str()).unwrap_or("");
        if n.contains(&name_filter) {
            src = Some(BookSource::from_json(&item.to_string()).expect("source parse failed"));
            break;
        }
    }
    let src = src.expect("没有匹配的书源");

    let chapters = api::toc(&src, &toc_url).expect("toc failed");
    println!("TOTAL\t{}", chapters.len());
    for (i, ch) in chapters.iter().enumerate() {
        println!("{}\t{}", i, ch.title);
    }
}
