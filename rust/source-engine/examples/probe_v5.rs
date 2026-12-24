use std::collections::HashSet;
use std::io::{Read, Write};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Mutex;

use source_engine::api::{self, BookSource};

const NOISE_HINTS: &[&str] = &[
    "安全验证", "滑动", "滑块验证", "登录后阅读", "请登录", "本章需", "访问受限", "403 forbidden",
    "captcha", "cloudflare", "人机验证", "开启javascript", "js开启", "开启浏览器", "地址栏输入",
    "验证码", "点击验证", "反爬", "请稍候", "正在加载中",
];

const SOURCE_BAD_WORDS: &[&str] = &[
    "御宅", "yuzhai", "ibbxs", "rourou", "肉肉", "肉屋", "肉文", "rouwen", "po18", "海棠", "haitang",
    "废文", "feiwen", "情人", "qingren", "色情", "情色", "成人", "无码", "乱伦", "调教", "性爱", "淫",
    "伦理", "luanlun", "乡土", "少妇", "熟妇", "嫂子", "岳母", "耽美", "danmei", "boylove", "纯爱",
    "chunai", "百合", "yuri", "腐女", "腐向", "福利姬", "啪啪", "蜜桃", "娇喘",
    "🔞", "里番", "韩漫", "h漫", "禁验", "无修", "本子", "涩", "擦边", "nsfw", "污漫", "r18", "污",
];

const BOOK_BAD_WORDS: &[&str] = &[
    "淫", "肉文", "肉戏", "乱伦", "调教", "性爱", "情色", "色情", "无码", "h文", "少妇", "熟妇", "性奴",
    "爆乳", "巨乳", "嫂子", "岳母", "母子", "父女", "公媳", "绿帽", "ntr", "耽美", "纯爱", "百合", "腐向",
    "rou", "18禁",
];

fn has_any(text: &str, words: &[&str]) -> bool {
    let l = text.to_lowercase();
    words.iter().any(|w| l.contains(&w.to_lowercase()))
}

fn is_source_clean(item: &serde_json::Value) -> bool {
    let name = item.get("bookSourceName").and_then(|v| v.as_str()).unwrap_or("");
    let group = item.get("bookSourceGroup").and_then(|v| v.as_str()).unwrap_or("");
    let url = item.get("bookSourceUrl").and_then(|v| v.as_str()).unwrap_or("");
    if name.trim().is_empty() || url.trim().is_empty() {
        return false;
    }
    if has_any(name, SOURCE_BAD_WORDS) || has_any(group, SOURCE_BAD_WORDS) || has_any(url, SOURCE_BAD_WORDS) {
        return false;
    }
    let gl = group.to_lowercase();
    if gl.contains("18+") || gl.contains("福利") || gl.contains("耽") || gl.contains("腐") || gl.contains("肉") {
        return false;
    }
    // URL 里独立成段的 bl 标记（如 /bl/、_bl_）
    let ul = url.to_lowercase();
    for pat in ["/bl/", "/bl?", "_bl_", "-bl-", ".bl."] {
        if ul.contains(pat) {
            return false;
        }
    }
    true
}

fn is_book_clean(name: &str, kind: &str, intro: &str) -> bool {
    if name.trim().len() < 2 {
        return false;
    }
    if has_any(name, BOOK_BAD_WORDS) || has_any(kind, BOOK_BAD_WORDS) {
        return false;
    }
    let kl = kind.to_lowercase();
    for tag in ["bl", "danmei", "耽", "腐", "纯爱", "百合", "肉"] {
        if kl.contains(tag) {
            return false;
        }
    }
    // 简介里出现露骨性描写高频词才剔除（避免误杀正常书）
    if has_any(intro, &["做爱", "性爱", "肉棒", "阴部", "娇喘", "淫荡", "调教"]) {
        return false;
    }
    true
}

/// 搜索相关性：书名必须包含搜索词至少一个连续 2 字片段（防止假搜索/搜A出B的成人跳转源）
fn name_matches_kw(name: &str, kw: &str) -> bool {
    let clean = |s: &str| -> String {
        s.chars()
            .filter(|c| c.is_alphanumeric() || ('\u{4e00}'..='\u{9fa5}').contains(c))
            .collect::<String>()
            .to_lowercase()
    };
    let n = clean(name);
    let k = clean(kw);
    if n.is_empty() || k.is_empty() {
        return false;
    }
    if k == "海贼王" && (n.contains("航海王") || n.contains("海贼")) {
        return true;
    }
    if n.contains(&k) {
        return true;
    }
    let kc: Vec<char> = k.chars().collect();
    if kc.len() < 2 {
        return n.contains(&k);
    }
    for i in 0..kc.len() - 1 {
        let bg: String = [kc[i], kc[i + 1]].iter().collect();
        if n.contains(&bg) {
            return true;
        }
    }
    false
}

fn looks_like_real_text(text: &str) -> bool {
    let t = text.trim();
    if t.chars().count() < 500 {
        return false;
    }
    let lower = t.to_lowercase();
    let head: String = lower.chars().take(350).collect();
    if NOISE_HINTS.iter().any(|h| head.contains(h)) {
        return false;
    }
    // 纯名字源/假正文源常见重复字符或乱码：独立汉字数需 >= 100
    let unique_cjk: HashSet<char> = t
        .chars()
        .filter(|c| ('\u{4e00}'..='\u{9fa5}').contains(c))
        .collect();
    unique_cjk.len() >= 100
}

fn shingles(text: &str) -> HashSet<String> {
    let clean: Vec<char> = text
        .chars()
        .filter(|c| ('\u{4e00}'..='\u{9fa5}').contains(c))
        .take(1500)
        .collect();
    let mut set = HashSet::new();
    if clean.len() < 4 {
        return set;
    }
    for i in 0..=clean.len() - 4 {
        set.insert(clean[i..i + 4].iter().collect());
    }
    set
}

fn text_similarity(a: &str, b: &str) -> f64 {
    let sa = shingles(a);
    let sb = shingles(b);
    if sa.is_empty() || sb.is_empty() {
        return 1.0;
    }
    let inter = sa.intersection(&sb).count() as f64;
    let uni = sa.len().max(sb.len()) as f64;
    inter / uni
}

fn clean_excerpt(text: &str, n: usize) -> String {
    text.chars()
        .filter(|c| *c != '\n' && *c != '\r' && *c != '\t')
        .collect::<String>()
        .trim()
        .chars()
        .take(n)
        .collect()
}

fn make_agent(timeout_secs: u64) -> ureq::Agent {
    let mut b = ureq::AgentBuilder::new()
        .timeout(std::time::Duration::from_secs(timeout_secs))
        .try_proxy_from_env(false);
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
        .set("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Mobile Safari/537.36");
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
        let (st, ct, buf) = fetch_first_bytes(agent, u, chapter_url, header_json, 3 * 1024 * 1024);
        if st == 200 || st == 206 {
            let magic_ok = buf.starts_with(&[0xFF, 0xD8, 0xFF])
                || buf.starts_with(&[0x89, 0x50, 0x4E, 0x47])
                || buf.starts_with(b"GIF8")
                || (buf.len() > 12 && &buf[0..4] == b"RIFF" && &buf[8..12] == b"WEBP");
            if magic_ok && buf.len() > 4096 {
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

struct BookResult {
    ok: bool,
    name: String,
    author: String,
    chapters: usize,
    good_ch: usize,
    evidence: Vec<String>,
    last_err: String,
}

fn verify_book(src: &BookSource, agent: &ureq::Agent, b: &source_engine::model::SearchBook, stype: i64) -> BookResult {
    let mut r = BookResult {
        ok: false,
        name: b.name.clone(),
        author: b.author.clone(),
        chapters: 0,
        good_ch: 0,
        evidence: Vec::new(),
        last_err: String::new(),
    };
    let d = match api::detail(src, &b.book_url) {
        Ok(d) => d,
        Err(e) => {
            r.last_err = format!("detail err: {}", e.to_string().chars().take(70).collect::<String>());
            return r;
        }
    };
    let d_name = if d.name.trim().is_empty() { b.name.clone() } else { d.name.clone() };
    let d_kind = if d.kind.trim().is_empty() { b.kind.clone() } else { d.kind.clone() };
    if !is_book_clean(&d_name, &d_kind, &d.intro) {
        r.last_err = format!("detail dirty name/kind: {} / {}", d_name, d_kind);
        return r;
    }
    r.name = d_name;
    if r.author.is_empty() {
        r.author = d.author.clone();
    }

    let toc_url = if d.toc_url.is_empty() { b.book_url.clone() } else { d.toc_url.clone() };
    let toc = match api::toc(src, &toc_url) {
        Ok(t) if !t.is_empty() => t,
        Ok(_) => {
            r.last_err = "toc 0 chapters".to_string();
            return r;
        }
        Err(e) => {
            r.last_err = format!("toc err: {}", e.to_string().chars().take(70).collect::<String>());
            return r;
        }
    };
    let n = toc.len();
    r.chapters = n;
    let min_toc = if stype == 2 { 8 } else { 15 };
    if n < min_toc {
        r.last_err = format!("toc only {n} chapters");
        return r;
    }

    let candidates_idx: Vec<usize> = if n <= 4 {
        (0..n).collect()
    } else {
        vec![n / 5, n / 2, (n * 4) / 5, (n * 2) / 3]
    };
    let mut texts: Vec<String> = Vec::new();
    let mut ch_titles: Vec<String> = Vec::new();
    let mut last_err = String::new();
    let need_good = 2;

    for idx in candidates_idx {
        if r.good_ch >= need_good {
            break;
        }
        let ch = &toc[idx];
        if ch.is_vip || ch.is_volume || ch.title.contains("VIP") || ch.title.contains("付费") || ch.url.trim().is_empty() {
            continue;
        }
        match api::content(src, &ch.url) {
            Ok(c) => {
                if stype == 2 {
                    let (good_img, info) = verify_images(agent, &c.images, &ch.url, &src.header);
                    if good_img >= 2 {
                        r.good_ch += 1;
                        ch_titles.push(ch.title.clone());
                        if r.evidence.len() < 2 {
                            r.evidence.push(format!(
                                "《{}》目录{}话 · 「{}」图片{}张可下载（{}）",
                                r.name, n, ch.title, c.images.len(), info
                            ));
                        }
                    } else {
                        last_err = format!("chapter '{}' imgs={} dl failed ({})", ch.title, c.images.len(), info);
                    }
                } else {
                    if looks_like_real_text(&c.text) {
                        let is_dup = texts.iter().any(|prev| text_similarity(prev, &c.text) > 0.85);
                        if is_dup {
                            last_err = format!("chapter '{}' text near-duplicate (fake content)", ch.title);
                        } else {
                            r.good_ch += 1;
                            texts.push(c.text.clone());
                            ch_titles.push(ch.title.clone());
                            if r.evidence.len() < 2 {
                                r.evidence.push(format!(
                                    "《{}》目录{}章 · 「{}」正文{}字：{}…",
                                    r.name, n, ch.title, c.text.chars().count(), clean_excerpt(&c.text, 50)
                                ));
                            }
                        }
                    } else {
                        last_err = format!("chapter '{}' text {}字 short/noise", ch.title, c.text.chars().count());
                    }
                }
            }
            Err(e) => {
                last_err = format!("content err: {}", e.to_string().chars().take(70).collect::<String>());
            }
        }
    }
    r.last_err = last_err;
    r.ok = r.good_ch >= need_good;
    r
}

fn probe_one(src_json: &str, keywords: &[&str], stype: i64) -> serde_json::Value {
    let src: BookSource = match BookSource::from_json(src_json) {
        Ok(s) => s,
        Err(e) => {
            return serde_json::json!({
                "pass": false, "info": format!("parse err: {e}"), "books": 0,
                "evidence": [], "bookDetails": [],
            })
        }
    };
    let agent = make_agent(12);
    let mut items: Vec<(source_engine::model::SearchBook, String)> = Vec::new();
    let mut last_err = String::from("no search results");

    let t0 = std::time::Instant::now();
    for kw in keywords.iter().take(6) {
        if t0.elapsed().as_secs() > 30 {
            break;
        }
        let kw = *kw;
        if items.len() >= 10 {
            break;
        }
        match api::search(&src, kw, 1) {
            Ok(l) if !l.is_empty() => {
                let mut matched = 0;
                for b in l.iter().take(8) {
                    if b.book_url.trim().is_empty() {
                        continue;
                    }
                    if !is_book_clean(&b.name, &b.kind, &b.intro) {
                        continue;
                    }
                    if !name_matches_kw(&b.name, kw) {
                        continue;
                    }
                    if !items.iter().any(|(x, _): &(source_engine::model::SearchBook, String)| x.book_url == b.book_url) {
                        items.push((b.clone(), kw.to_string()));
                        matched += 1;
                    }
                    if items.len() >= 12 {
                        break;
                    }
                }
                if matched == 0 {
                    last_err = format!("search '{kw}' {} results but 0 match keyword/clean", l.len());
                }
            }
            Ok(_) => { last_err = format!("search '{kw}' 0 results"); }
            Err(e) => { last_err = format!("search '{kw}' err: {}", e.to_string().chars().take(90).collect::<String>()); }
        }
    }

    // 不用 explore 兜底：防止排到成人/耽美书架推荐；只认与主流关键词搜索匹配的书
    let mut pass_books: Vec<(String, String, usize)> = Vec::new(); // (book_url, name, chapters)
    let mut evidences: Vec<String> = Vec::new();
    let mut book_details: Vec<serde_json::Value> = Vec::new();

    for (b, kw) in items.iter() {
        if pass_books.len() >= 2 || t0.elapsed().as_secs() > 75 {
            break;
        }
        if pass_books.iter().any(|(u, _, _)| u == &b.book_url) {
            continue;
        }
        let r = verify_book(&src, &agent, b, stype);
        if r.ok {
            evidences.extend(r.evidence.clone());
            book_details.push(serde_json::json!({
                "keyword": kw,
                "name": r.name,
                "author": r.author,
                "bookUrl": b.book_url,
                "chapters": r.chapters,
                "verifiedChapters": r.good_ch,
            }));
            pass_books.push((b.book_url.clone(), r.name.clone(), r.chapters));
        } else {
            last_err = r.last_err;
        }
    }

    let pass = pass_books.len() >= 2;
    serde_json::json!({
        "pass": pass,
        "info": format!("passBooks={}/2 ({})", pass_books.len(), last_err),
        "books": pass_books.len(),
        "evidence": evidences,
        "bookDetails": book_details,
    })
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let input_path = &args[1];
    let out_prefix = &args[2];
    let limit: usize = args.get(3).and_then(|s| s.parse().ok()).unwrap_or(1000);
    let start: usize = args.get(4).and_then(|s| s.parse().ok()).unwrap_or(0);
    let threads: usize = args.get(5).and_then(|s| s.parse().ok()).unwrap_or(28);

    let raw = std::fs::read_to_string(input_path).unwrap();
    let all_arr: Vec<serde_json::Value> = serde_json::from_str(&raw).unwrap();
    let filtered: Vec<serde_json::Value> = all_arr.into_iter().filter(|it| {
        let t = it.get("bookSourceType").and_then(|v| v.as_i64()).unwrap_or(0);
        (t == 0 || t == 2) && is_source_clean(it)
    }).collect();
    eprintln!("after source cleanliness filter: {} candidates", filtered.len());
    let end = (start + limit).min(filtered.len());

    let novel_kws: Vec<&str> = vec!["诡秘之主", "斗破苍穹", "凡人修仙传", "全职高手", "斗罗大陆", "遮天", "庆余年", "诛仙"];
    let comic_kws: Vec<&str> = vec!["海贼王", "鬼灭之刃", "斗罗大陆", "斗破苍穹", "火影忍者", "咒术回战", "名侦探柯南", "进击的巨人"];

    let jsonl_path = format!("{}.jsonl", out_prefix);
    let file = std::fs::OpenOptions::new().create(true).append(true).open(&jsonl_path).unwrap();
    let writer = std::sync::Arc::new(Mutex::new(file));

    let results: std::sync::Arc<Mutex<Vec<Option<serde_json::Value>>>> =
        std::sync::Arc::new(Mutex::new((start..end).map(|_| None).collect()));
    let next = std::sync::Arc::new(AtomicUsize::new(0));
    let done = std::sync::Arc::new(AtomicUsize::new(0));
    let total = end - start;

    let t_start = std::time::Instant::now();
    let deadline_secs: u64 = std::env::var("YG_PROBE_DEADLINE_SECS")
        .ok().and_then(|v| v.parse().ok()).unwrap_or(240);
    std::thread::scope(|s| {
        for _ in 0..threads {
            let arr = &filtered;
            let results = results.clone();
            let next = next.clone();
            let done = done.clone();
            let writer = writer.clone();
            let out_prefix = out_prefix.clone();
            let novel_kws = &novel_kws;
            let comic_kws = &comic_kws;
            s.spawn(move || loop {
                if t_start.elapsed().as_secs() >= deadline_secs {
                    break;
                }
                let idx = next.fetch_add(1, Ordering::SeqCst);
                if idx >= total {
                    break;
                }
                let item = &arr[start + idx];
                let name = item.get("bookSourceName").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let url = item.get("bookSourceUrl").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let stype = item.get("bookSourceType").and_then(|v| v.as_i64()).unwrap_or(0);
                let s_json = serde_json::to_string(item).unwrap();
                let kws = if stype == 2 { comic_kws.as_slice() } else { novel_kws.as_slice() };

                let r = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    probe_one(&s_json, kws, stype)
                })).unwrap_or_else(|_| serde_json::json!({
                    "pass": false, "info": "probe panic", "books": 0, "evidence": [], "bookDetails": []
                }));

                let pass = r.get("pass").and_then(|v| v.as_bool()).unwrap_or(false);
                let info = r.get("info").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let row = serde_json::json!({
                    "name": name, "url": url, "type": stype,
                    "pass": pass, "info": info,
                    "books": r.get("books").cloned().unwrap_or(serde_json::json!(0)),
                    "evidence": r.get("evidence").cloned().unwrap_or(serde_json::json!([])),
                    "bookDetails": r.get("bookDetails").cloned().unwrap_or(serde_json::json!([])),
                    "source": item,
                });
                {
                    let mut g = writer.lock().unwrap();
                    let line = serde_json::to_string(&row).unwrap() + "\n";
                    let _ = g.write_all(line.as_bytes());
                    let _ = g.flush();
                }
                {
                    let mut guard = results.lock().unwrap();
                    guard[idx] = Some(row);
                    let d = done.fetch_add(1, Ordering::SeqCst) + 1;
                    if d % 10 == 0 || d == total {
                        let snapshot: Vec<serde_json::Value> = guard.iter().filter_map(|x| x.clone()).collect();
                        let tmp = format!("{}_results.tmp", out_prefix);
                        if std::fs::write(&tmp, serde_json::to_string(&snapshot).unwrap_or_default()).is_ok() {
                            let _ = std::fs::rename(&tmp, format!("{}_results.json", out_prefix));
                        }
                    }
                    if d % 20 == 0 || pass {
                        println!("[{}/{}] {} {} -> pass={} ({})", d, total, name, url, pass, info);
                        use std::io::Write as _;
                        let _ = std::io::stdout().flush();
                    }
                }
            });
        }
    });

    let guard = results.lock().unwrap();
    let out: Vec<serde_json::Value> = guard.iter().filter_map(|x| x.clone()).collect();
    std::fs::write(format!("{}_results.json", out_prefix), serde_json::to_string_pretty(&out).unwrap()).unwrap();
    let pass_n = out.iter().filter(|v| v.get("pass").and_then(|p| p.as_bool()) == Some(true)).count();
    println!("DONE: {}/{} passed -> {}_results.json", pass_n, out.len(), out_prefix);
}
