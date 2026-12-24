use std::collections::HashSet;
use std::io::Read;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Mutex;

use source_engine::api::{self, BookSource};

const NOISE_HINTS: &[&str] = &[
    "安全验证", "滑动", "滑块验证", "登录后阅读", "请登录", "本章需", "访问受限", "403 forbidden",
    "captcha", "cloudflare", "人机验证", "开启javascript", "js开启", "开启浏览器", "地址栏输入",
];

fn looks_like_real_text(text: &str) -> bool {
    let t = text.trim();
    if t.chars().count() < 350 {
        return false;
    }
    let lower = t.to_lowercase();
    let head: String = lower.chars().take(300).collect();
    !NOISE_HINTS.iter().any(|h| head.contains(h))
}

fn make_agent(timeout_secs: u64) -> ureq::Agent {
    let mut b = ureq::AgentBuilder::new().timeout(std::time::Duration::from_secs(timeout_secs));
    if let Ok(p) = std::env::var("YG_PROXY") {
        if !p.trim().is_empty() {
            if let Ok(proxy) = ureq::Proxy::new(p.trim()) {
                b = b.proxy(proxy);
            }
        }
    }
    b.build()
}

fn fetch_first_bytes(agent: &ureq::Agent, u: &str, referer: &str, header_json: &str, max_bytes: usize) -> (u16, String, Vec<u8>) {
    let mut builder = agent
        .get(u)
        .set("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Mobile Safari/537.36")
        .set("Range", "bytes=0-131071");
    if !header_json.is_empty() {
        if let Ok(v) = serde_json::from_str::<serde_json::Value>(header_json) {
            if let Some(obj) = v.as_object() {
                for (k, val) in obj {
                    if let Some(s) = val.as_str() {
                        builder = builder.set(k, s);
                    }
                }
            }
        }
    }
    if !referer.is_empty() {
        builder = builder.set("Referer", referer);
    }
    match builder.call() {
        Ok(resp) => {
            let st = resp.status();
            let ct = resp.content_type().to_string();
            let mut buf = Vec::with_capacity(65536);
            let _ = resp.into_reader().take(max_bytes as u64).read_to_end(&mut buf);
            (st, ct, buf)
        }
        Err(e) => (0, format!("err: {}", e.to_string().chars().take(60).collect::<String>()), Vec::new()),
    }
}

fn verify_images(agent: &ureq::Agent, images: &[String], chapter_url: &str, header_json: &str) -> (usize, String) {
    let mut good = 0usize;
    let mut first_info = String::new();
    for u in images.iter().filter(|u| u.starts_with("http")).take(6) {
        let (st, ct, buf) = fetch_first_bytes(agent, u, chapter_url, header_json, 2 * 1024 * 1024);
        if st == 200 || st == 206 {
            let magic_ok = buf.starts_with(&[0xFF, 0xD8, 0xFF])
                || buf.starts_with(&[0x89, 0x50, 0x4E, 0x47])
                || buf.starts_with(b"GIF8")
                || (buf.len() > 12 && &buf[0..4] == b"RIFF" && &buf[8..12] == b"WEBP")
                || (buf.len() > 12 && &buf[4..8] == b"ftyp");
            if magic_ok && buf.len() > 2048 {
                good += 1;
                if first_info.is_empty() {
                    let host = u.split("://").nth(1).and_then(|s| s.split('/').next()).unwrap_or("").to_string();
                    first_info = format!("img {st} {}B {ct} host={host}", buf.len());
                }
            } else if first_info.is_empty() {
                first_info = format!("bad magic/size ({}B, ct={})", buf.len(), ct);
            }
        } else if first_info.is_empty() {
            first_info = if st == 0 { ct } else { format!("img HTTP {st}") };
        }
        if good >= 2 {
            break;
        }
    }
    (good, first_info)
}

fn is_audio_bytes(buf: &[u8]) -> Option<&'static str> {
    if buf.len() < 4096 {
        return None;
    }
    if buf.starts_with(b"ID3") {
        return Some("MP3(ID3)");
    }
    if buf.len() > 12 && &buf[4..8] == b"ftyp" {
        return Some("M4A(fyp)");
    }
    if buf.starts_with(b"OggS") {
        return Some("Ogg");
    }
    if buf.starts_with(b"RIFF") && &buf[8..12] == b"WAVE" {
        return Some("WAV");
    }
    if buf[0] == 0xFF && (buf[1] & 0xE0) == 0xE0 {
        return Some("MP3/AAC-sync");
    }
    if buf[0] == 0x47 && buf.len() > 376 && buf[188] == 0x47 {
        return Some("MPEG-TS");
    }
    None
}

fn extract_urls(text_in: &str) -> Vec<String> {
    let mut out = Vec::new();
    let unescaped = text_in.replace("\\/", "/");
    let text = unescaped.as_str();
    let bytes = text.as_bytes();
    let mut i = 0;
    while i + 8 < bytes.len() {
        if &bytes[i..i + 7] == b"http://" || &bytes[i..i + 8] == b"https://" {
            let start = i;
            while i < bytes.len() && !matches!(bytes[i], b' ' | b'\n' | b'\r' | b'\t' | b'"' | b'\'' | b'<' | b'>' | b'\\' | b')' | b']') {
                i += 1;
            }
            let s = &text[start..i];
            if s.len() > 12 && !out.contains(&s.to_string()) {
                out.push(s.to_string());
            }
        } else {
            i += 1;
        }
    }
    out
}

fn verify_audio(agent: &ureq::Agent, urls: &[String], ch_url: &str, header_json: &str) -> (bool, String) {
    let mut tried = 0;
    let mut last = String::new();
    for u in urls {
        if tried >= 10 {
            break;
        }
        let ul = u.to_lowercase();
        if ul.ends_with(".jpg") || ul.ends_with(".png") || ul.ends_with(".webp") || ul.contains("logo") || ul.contains("cover") || ul.contains("avatar") {
            continue;
        }
        tried += 1;
        let (st, ct, buf) = fetch_first_bytes(agent, u, ch_url, header_json, 262144);
        if st == 200 || st == 206 {
            if let Some(kind) = is_audio_bytes(&buf) {
                let host = u.split("://").nth(1).and_then(|s| s.split('/').next()).unwrap_or("").to_string();
                return (true, format!("audio {kind} {st} {}B ct={ct} host={host} url={}", buf.len(), u.chars().take(90).collect::<String>()));
            }
            if ul.contains("m3u8") || buf.windows(7).any(|w| w == b"#EXTM3U") {
                if let Ok(mtext) = String::from_utf8(buf.clone()) {
                    for seg in extract_urls(&mtext) {
                        if seg.ends_with(".ts") || seg.contains(".ts?") || seg.ends_with(".aac") {
                            let (s2, _, b2) = fetch_first_bytes(agent, &seg, u, header_json, 262144);
                            if (s2 == 200 || s2 == 206) && is_audio_bytes(&b2).is_some() {
                                return (true, format!("m3u8->seg audio OK {}B {}", b2.len(), seg.chars().take(80).collect::<String>()));
                            }
                            break;
                        }
                    }
                }
            }
            last = format!("non-audio body {}B ct={} magic={:02x?}", buf.len(), ct, &buf[..buf.len().min(4)]);
        } else {
            last = if st == 0 { ct } else { format!("HTTP {st}") };
        }
    }
    (false, if last.is_empty() { "no audio candidate url in content".into() } else { last })
}

fn probe_one(src_json: &str, keywords: &[&str], stype: i64) -> (bool, String, usize, usize, String, String) {
    let src: BookSource = match BookSource::from_json(src_json) {
        Ok(s) => s,
        Err(e) => return (false, format!("parse err: {e}"), 0, 0, String::new(), String::new()),
    };
    let agent = make_agent(12);
    let mut pass_books: Vec<String> = Vec::new();
    let mut pass_book_names: Vec<String> = Vec::new();
    let mut total_good_ch = 0usize;
    let mut last_err = String::from("no search results");
    let mut evidences: Vec<String> = Vec::new();
    let mut first_img_url = String::new();

    let mut items: Vec<source_engine::model::SearchBook> = Vec::new();
    for kw in keywords {
        if items.len() >= 8 {
            break;
        }
        match api::search(&src, kw, 1) {
            Ok(l) if !l.is_empty() => {
                for b in l.iter().take(4) {
                    if !b.book_url.trim().is_empty() && !items.iter().any(|x: &source_engine::model::SearchBook| x.book_url == b.book_url) {
                        items.push(b.clone());
                    }
                }
            }
            Ok(_) => { last_err = format!("search '{kw}' 0 results"); }
            Err(e) => { last_err = format!("search '{kw}' err: {}", e.to_string().chars().take(90).collect::<String>()); }
        }
    }
    if items.len() < 3 && !src.explore_url.trim().is_empty() {
        let mut kind_urls: Vec<String> = Vec::new();
        let et = src.explore_url.trim();
        if et.starts_with('[') {
            if let Ok(serde_json::Value::Array(arr)) = serde_json::from_str::<serde_json::Value>(et) {
                for it in arr.iter().take(12) {
                    let mut u = String::new();
                    if let Some(obj) = it.as_object() {
                        for key in ["url", "URL", "link", "href"] {
                            if let Some(v) = obj.get(key).and_then(|x| x.as_str()) {
                                u = v.to_string();
                                break;
                            }
                        }
                    } else if let Some(v) = it.as_str() {
                        u = v.to_string();
                    }
                    let u = u.trim().to_string();
                    if !u.is_empty() && !kind_urls.contains(&u) {
                        kind_urls.push(u);
                    }
                    if kind_urls.len() >= 6 { break; }
                }
            }
        }
        if kind_urls.is_empty() {
            for line in et.split('\n') {
                let t = line.trim();
                if t.is_empty() || t.starts_with('{') || t.starts_with('[') { continue; }
                let part = if let Some((_, rhs)) = t.rsplit_once("::") { rhs } else { t };
                let u = part.split(',').next().unwrap_or(part).trim();
                if !u.is_empty() && !kind_urls.iter().any(|k| k == u) {
                    kind_urls.push(u.to_string());
                }
                if kind_urls.len() >= 6 { break; }
            }
        }
        for ku in kind_urls {
            if items.len() >= 12 { break; }
            match api::explore(&src, &ku, 1) {
                Ok(l) => {
                    for b in l.iter().take(5) {
                        if !b.book_url.trim().is_empty() && !items.iter().any(|x: &source_engine::model::SearchBook| x.book_url == b.book_url) {
                            items.push(b.clone());
                        }
                    }
                }
                Err(e) => { last_err = format!("explore '{ku}' err: {}", e.to_string().chars().take(70).collect::<String>()); }
            }
        }
    }
    for b in items.iter() {
        {
            if pass_books.len() >= 2 {
                break;
            }
            if pass_books.len() >= 2 {
                break;
            }
            if b.name.trim().is_empty() || b.book_url.trim().is_empty() || pass_books.contains(&b.book_url) {
                continue;
            }
            let d = match api::detail(&src, &b.book_url) {
                Ok(d) => d,
                Err(e) => {
                    last_err = format!("detail err: {}", e.to_string().chars().take(70).collect::<String>());
                    continue;
                }
            };
            let toc_url = if d.toc_url.is_empty() { b.book_url.clone() } else { d.toc_url.clone() };
            let toc = match api::toc(&src, &toc_url) {
                Ok(t) if !t.is_empty() => t,
                Ok(_) => {
                    last_err = "toc 0 chapters".to_string();
                    continue;
                }
                Err(e) => {
                    last_err = format!("toc err: {}", e.to_string().chars().take(70).collect::<String>());
                    continue;
                }
            };
            let n = toc.len();
            let min_toc = if stype == 1 { 2 } else { 6 };
            if n < min_toc {
                last_err = format!("toc only {n} chapters");
                continue;
            }
            let picks: Vec<usize> = if n <= 3 { (0..n).collect() } else { vec![n / 4, n / 2, (n * 3) / 4] };
            let mut book_good = 0usize;
            let mut first_ch_title = String::new();
            let mut first_char_count = 0usize;
            for idx in picks {
                if book_good >= 1 {
                    break;
                }
                let ch = &toc[idx];
                if ch.is_vip || ch.title.contains("VIP") || ch.url.trim().is_empty() {
                    continue;
                }
                match api::content(&src, &ch.url) {
                    Ok(c) => {
                        let ok = if stype == 2 {
                            let (good_img, info) = verify_images(&agent, &c.images, &ch.url, &src.header);
                            if good_img >= 1 {
                                if first_img_url.is_empty() {
                                    if let Some(u) = c.images.iter().find(|u| u.starts_with("http")) {
                                        first_img_url = u.clone();
                                    }
                                }
                                last_err = format!("imgOK {info}");
                            } else {
                                last_err = format!("chapter '{}' imgs={} dl failed ({})", ch.title, c.images.len(), info);
                            }
                            good_img >= 1
                        } else if stype == 1 {
                            let mut urls = extract_urls(&c.text);
                            urls.extend(c.images.iter().filter(|u| u.starts_with("http")).cloned());
                            urls.push(ch.url.clone());
                            let (ok_a, info) = verify_audio(&agent, &urls, &ch.url, &src.header);
                            if ok_a {
                                if evidences.len() < 2 {
                                    evidences.push(format!("《{}》-{} 目录{}集: {}", b.name, ch.title, n, info));
                                }
                                last_err = format!("audioOK {info}");
                            } else {
                                last_err = format!("chapter '{}' audio fail ({})", ch.title, info);
                            }
                            ok_a
                        } else {
                            let ok_t = looks_like_real_text(&c.text);
                            if ok_t {
                                last_err = format!("textOK {}字", c.text.chars().count());
                            } else {
                                last_err = format!("chapter '{}' text {}字 short/noise", ch.title, c.text.chars().count());
                            }
                            ok_t
                        };
                        if ok {
                            book_good += 1;
                            total_good_ch += 1;
                            if first_ch_title.is_empty() {
                                first_ch_title = ch.title.clone();
                                first_char_count = c.text.chars().count();
                            }
                        }
                    }
                    Err(e) => {
                        last_err = format!("content err: {}", e.to_string().chars().take(70).collect::<String>());
                    }
                }
            }
            if book_good >= 1 {
                if stype != 1 && evidences.len() < 2 {
                    if stype == 2 {
                        evidences.push(format!("《{}》-{} (目录{}话, 图像已验证下载)", b.name, first_ch_title, n));
                    } else {
                        evidences.push(format!("《{}》-{} (正文{}字): {}", b.name, first_ch_title, first_char_count, ""));
                    }
                }
                pass_books.push(b.book_url.clone());
                pass_book_names.push(b.name.clone());
            }
        }
    }
    let ev = if evidences.is_empty() { last_err.clone() } else { format!("{} || {}", evidences.join(" || "), last_err) };
    (pass_books.len() >= 2, format!("passBooks={}/2 goodCh={} ({})", pass_books.len(), total_good_ch, last_err), pass_books.len(), total_good_ch, ev, format!("{} | firstImg={}", pass_book_names.join("、"), first_img_url))
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let input_path = &args[1];
    let out_path = &args[2];
    let limit: usize = args.get(3).and_then(|s| s.parse().ok()).unwrap_or(1000);
    let start: usize = args.get(4).and_then(|s| s.parse().ok()).unwrap_or(0);

    let raw = std::fs::read_to_string(input_path).unwrap();
    let arr: Vec<serde_json::Value> = serde_json::from_str(&raw).unwrap();
    let end = (start + limit).min(arr.len());

    let novel_kws: Vec<&str> = vec!["斗罗大陆", "斗破苍穹", "诡秘之主", "凡人修仙传", "重生"];
    let comic_kws: Vec<&str> = vec!["海贼王", "鬼灭之刃", "斗罗大陆", "斗破苍穹", "火影忍者", "咒术回战", "名侦探柯南"];
    let audio_kws: Vec<&str> = vec!["鬼吹灯", "盗墓笔记", "斗罗大陆", "斗破苍穹", "玄幻", "修仙", "有声小说", "三体", "庆余年", "全职高手"];

    let results: std::sync::Arc<Mutex<Vec<Option<serde_json::Value>>>> =
        std::sync::Arc::new(Mutex::new((start..end).map(|_| None).collect()));
    let next = std::sync::Arc::new(AtomicUsize::new(0));
    let done = std::sync::Arc::new(AtomicUsize::new(0));
    let total = end - start;

    std::thread::scope(|s| {
        for _ in 0..40 {
            let arr = &arr;
            let results = results.clone();
            let next = next.clone();
            let done = done.clone();
            let novel_kws = &novel_kws;
            let comic_kws = &comic_kws;
            let audio_kws = &audio_kws;
            s.spawn(move || loop {
                let idx = next.fetch_add(1, Ordering::SeqCst);
                if idx >= total {
                    break;
                }
                let item = &arr[start + idx];
                let name = item.get("bookSourceName").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let url = item.get("bookSourceUrl").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let stype = item.get("bookSourceType").and_then(|v| v.as_i64()).unwrap_or(0);
                let s_json = serde_json::to_string(item).unwrap();
                let kws = if stype == 2 { comic_kws.as_slice() } else if stype == 1 { audio_kws.as_slice() } else { novel_kws.as_slice() };
                let (pass, info, books, chs, evidence, extra) = probe_one(&s_json, kws, stype);
                {
                    let mut guard = results.lock().unwrap();
                    guard[idx] = Some(serde_json::json!({
                        "name": name, "url": url, "type": stype,
                        "pass": pass, "info": info, "books": books, "chapters": chs,
                        "evidence": evidence, "extra": extra,
                        "source": item,
                    }));
                }
                let d = done.fetch_add(1, Ordering::SeqCst) + 1;
                if d % 25 == 0 || pass {
                    println!("[{}/{}] {} {} -> pass={} ({})", d, total, name, url, pass, info);
                }
            });
        }
    });

    let guard = results.lock().unwrap();
    let out: Vec<serde_json::Value> = guard.iter().filter_map(|x| x.clone()).collect();
    std::fs::write(out_path, serde_json::to_string_pretty(&out).unwrap()).unwrap();
    let pass_n = out.iter().filter(|v| v.get("pass").and_then(|p| p.as_bool()) == Some(true)).count();
    println!("DONE: {}/{} passed", pass_n, out.len());
}
