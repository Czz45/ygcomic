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

fn site_reachable(base: &str) -> bool {
    let agent = make_agent(7);
    agent.get(base).set("User-Agent", "Mozilla/5.0").call().is_ok()
}

fn verify_images(agent: &ureq::Agent, images: &[String], chapter_url: &str, header_json: &str) -> (usize, String) {
    let mut good = 0usize;
    let mut first_info = String::new();
    for u in images.iter().filter(|u| u.starts_with("http")).take(5) {
        let mut builder = agent.get(u);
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
        builder = builder.set("Referer", chapter_url);
        match builder.call() {
            Ok(resp) => {
                if resp.status() == 200 {
                    let ct = resp.content_type().to_string();
                    let mut buf = Vec::with_capacity(65536);
                    if resp.into_reader().take(2 * 1024 * 1024).read_to_end(&mut buf).is_ok() {
                        let magic_ok = buf.starts_with(&[0xFF, 0xD8, 0xFF])
                            || buf.starts_with(&[0x89, 0x50, 0x4E, 0x47])
                            || buf.starts_with(b"GIF8")
                            || (buf.len() > 12 && &buf[0..4] == b"RIFF" && &buf[8..12] == b"WEBP")
                            || (buf.len() > 12 && &buf[4..8] == b"ftyp");
                        if magic_ok && buf.len() > 2048 {
                            good += 1;
                            if first_info.is_empty() {
                                first_info = format!("img 200 {}B {} url={}", buf.len(), ct, u.chars().take(75).collect::<String>());
                            }
                        } else if first_info.is_empty() {
                            first_info = format!("bad magic/size ({}B, ct={})", buf.len(), ct);
                        }
                    }
                } else if first_info.is_empty() {
                    first_info = format!("img HTTP {}", resp.status());
                }
            }
            Err(e) => {
                if first_info.is_empty() {
                    first_info = format!("img err {}", e.to_string().chars().take(40).collect::<String>());
                }
            }
        }
        if good >= 2 {
            break;
        }
    }
    (good, first_info)
}

fn probe_one(src_json: &str, keywords: &[&str], is_comic: bool) -> (bool, String, usize, usize, String) {
    let src: BookSource = match BookSource::from_json(src_json) {
        Ok(s) => s,
        Err(e) => return (false, format!("parse err: {e}"), 0, 0, String::new()),
    };
    // 不做裸首页可达性拦截：漫画站首页常对默认 UA 回 403，但带规则的 searchUrl 可正常用。
    let agent = make_agent(10);
    let mut pass_books = HashSet::new();
    let mut total_good_ch = 0usize;
    let mut last_err = String::from("no search results");
    let mut evidences: Vec<String> = Vec::new();

    for kw in keywords {
        if pass_books.len() >= 2 {
            break;
        }
        let list = match api::search(&src, kw, 1) {
            Ok(l) if !l.is_empty() => l,
            Ok(_) => {
                last_err = format!("search '{kw}' 0 results");
                continue;
            }
            Err(e) => {
                last_err = format!("search '{kw}' err: {e}");
                continue;
            }
        };
        for b in list.iter().take(3) {
            if pass_books.len() >= 2 {
                break;
            }
            if b.name.trim().is_empty() || b.book_url.trim().is_empty() || pass_books.contains(&b.book_url) {
                continue;
            }
            let d = match api::detail(&src, &b.book_url) {
                Ok(d) => d,
                Err(e) => {
                    last_err = format!("detail err: {e}");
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
                    last_err = format!("toc err: {e}");
                    continue;
                }
            };
            let n = toc.len();
            if n < 6 {
                last_err = format!("toc only {} chapters", n);
                continue;
            }
            let picks: Vec<usize> = if n <= 4 { (0..n).collect() } else { vec![n / 4, n / 2, (n * 3) / 4] };
            let mut book_good = 0usize;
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
                        let ok = if is_comic {
                            let (good_img, info) = verify_images(&agent, &c.images, &ch.url, &src.header);
                            if good_img >= 1 {
                                if evidences.len() < 2 {
                                    evidences.push(format!("《{}》/{}: 图{}张, 下载验证 {}", b.name, ch.title, c.images.len(), info));
                                }
                                last_err = format!("imgOK sample={}", info);
                            } else {
                                last_err = format!("chapter '{}' imgs={} download failed ({})", ch.title, c.images.len(), info);
                            }
                            good_img >= 1
                        } else {
                            let ok_t = looks_like_real_text(&c.text);
                            if ok_t {
                                if evidences.len() < 2 {
                                    evidences.push(format!("《{}》-{}({}字): {}", b.name, ch.title, c.text.chars().count(), c.text.chars().take(60).collect::<String>().replace('\n', " ")));
                                }
                                last_err = format!("textOK {}字", c.text.chars().count());
                            } else {
                                last_err = format!("chapter '{}' text {}字 too short/noise", ch.title, c.text.chars().count());
                            }
                            ok_t
                        };
                        if ok {
                            book_good += 1;
                            total_good_ch += 1;
                        }
                    }
                    Err(e) => {
                        last_err = format!("content err: {e}");
                    }
                }
            }
            if book_good >= 1 {
                pass_books.insert(b.book_url.clone());
            }
        }
    }
    let ev = if evidences.is_empty() { last_err.clone() } else { evidences.join(" || ") };
    (pass_books.len() >= 2, format!("passBooks={}/2 goodCh={} ({})", pass_books.len(), total_good_ch, last_err), pass_books.len(), total_good_ch, ev)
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

    let novel_kws: Vec<&str> = vec![
        "重生", "穿越", "斗罗大陆", "斗破苍穹", "诡秘之主",
    ];
    let comic_kws: Vec<&str> = vec![
        "海贼王", "鬼灭之刃", "斗罗大陆", "斗破苍穹", "火影忍者", "一拳超人", "重生",
    ];

    let results: std::sync::Arc<Mutex<Vec<Option<serde_json::Value>>>> =
        std::sync::Arc::new(Mutex::new((start..end).map(|_| None).collect()));
    let next = std::sync::Arc::new(AtomicUsize::new(0));
    let done = std::sync::Arc::new(AtomicUsize::new(0));
    let total = end - start;

    std::thread::scope(|s| {
        for _ in 0..24 {
            let arr = &arr;
            let results = results.clone();
            let next = next.clone();
            let done = done.clone();
            let novel_kws = &novel_kws;
            let comic_kws = &comic_kws;
            s.spawn(move || loop {
                let idx = next.fetch_add(1, Ordering::SeqCst);
                if idx >= total {
                    break;
                }
                let item = &arr[start + idx];
                let name = item.get("bookSourceName").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let url = item.get("bookSourceUrl").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let stype = item.get("bookSourceType").and_then(|v| v.as_i64()).unwrap_or(0);
                let is_comic = stype == 2;
                let s_json = serde_json::to_string(item).unwrap();
                let kws = if is_comic { comic_kws.as_slice() } else { novel_kws.as_slice() };
                let (pass, info, books, chs, evidence) = probe_one(&s_json, kws, is_comic);
                {
                    let mut guard = results.lock().unwrap();
                    guard[idx] = Some(serde_json::json!({
                        "name": name, "url": url, "type": stype,
                        "pass": pass, "info": info, "books": books, "chapters": chs,
                        "evidence": evidence,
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
