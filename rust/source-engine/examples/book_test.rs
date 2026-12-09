//! 单本书链路探针：直接给「书源 JSON / bookUrl / tocUrl」，跑 detail → toc → content，
//! 打印目录条数、首章地址、正文前 30 字。用来复现「导进去打不开正文」。
//!
//! 用法：cargo run --example book_test -- "源名子串" "bookUrl" "tocUrl" [章序号]
//! 源从 C:\Users\Administrator\.dsh\im\bak_x\bookSource.json 里按名字挑。

use source_engine::api::{self, BookSource};

fn main() {
    let name_filter = std::env::args().nth(1).unwrap_or_default();
    let book_url = std::env::args().nth(2).unwrap_or_default();
    let toc_url = std::env::args().nth(3).unwrap_or_default();
    let ch_idx: usize = std::env::args().nth(4).and_then(|s| s.parse().ok()).unwrap_or(0);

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

    println!("=== source: {} ===", src.name);

    match api::detail(&src, &book_url) {
        Ok(d) => println!("detail: name={:?} toc_url={}", d.name, d.toc_url),
        Err(e) => println!("detail ERR: {}", e),
    }

    let chapters = match api::toc(&src, &toc_url) {
        Ok(c) => {
            println!("toc: {} 章", c.len());
            for (i, ch) in c.iter().take(3).enumerate() {
                println!("  #{} {:?} -> {}", i, ch.title, ch.url);
            }
            c
        }
        Err(e) => {
            println!("toc ERR: {}", e);
            Vec::new()
        }
    };

    if chapters.is_empty() {
        return;
    }
    let idx = ch_idx.min(chapters.len() - 1);
    let ch = &chapters[idx];
    println!("\ncontent 取第 {} 章 {:?}\n  url={}", idx, ch.title, ch.url);
    match api::content(&src, &ch.url) {
        Ok(c) => {
            let t: String = c.text.chars().take(120).collect();
            println!("  text_len={} images={} title={:?}", c.text.chars().count(), c.images.len(), c.title);
            println!("  >>> {}", t.replace('\n', " "));
        }
        Err(e) => println!("  content ERR: {}", e),
    }
}
