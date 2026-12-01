use serde_json::{json, Value};
use yg_anime_engine::anich;

fn wire(request: Value) -> Value {
    yg_anime_engine::wire::call(&request.to_string())
}

fn fixture(name: &str) -> Vec<u8> {
    let path = format!("{}/tests/fixtures/{}", env!("CARGO_MANIFEST_DIR"), name);
    std::fs::read(path).expect("fixture")
}

#[test]
fn anich_url_decode_removes_fourth_char_then_base64() {
    // AniCh rawUrl 是 base64 文本，编码时在 base64 串下标 3 插一个哨兵字符；解码删第 4 字符再 base64。
    let plain = "https://x.example/a.m3u8";
    let encoded = base64::Engine::encode(&base64::engine::general_purpose::STANDARD, plain.as_bytes());
    let mut chars: Vec<char> = encoded.chars().collect();
    chars.insert(3, 'Z'); // base64 串第 4 个字符是要被删掉的哨兵
    let raw: String = chars.into_iter().collect();
    assert_eq!(anich::url_decode(&raw).as_deref(), Some(plain));
    assert_eq!(anich::url_decode("abc"), None);
}

#[test]
fn anich_parse_latest_extracts_real_titles_from_fixture() {
    let bytes = fixture("anich_latest.bin");
    let items = anich::parse_latest(&bytes);
    assert!(items.len() >= 100, "expected >=100 latest items, got {}", items.len());
    let first = &items[0];
    assert_eq!(first.id, 37499);
    assert_eq!(first.episode, 155);
    assert_eq!(first.title, "百炼成神3");
    assert_eq!(first.name, "第155集");
    assert!(first.image.as_deref().unwrap_or("").starts_with("https://wework.qpic.cn/"));
    // 每条都必须有 id 和番名，噪音行只过滤 id=0 或空番名
    assert!(items.iter().all(|it| it.id > 0 && !it.title.trim().is_empty()));
}

#[test]
fn anich_parse_vod_filters_ads_and_images() {
    let body = String::from_utf8(fixture("anich_vod_39419_8.json")).expect("utf8");
    let links = anich::parse_vod_json(&body).expect("parse vod");
    assert!(!links.is_empty(), "expected real vod links");
    // 真线路：http(s) + 非广告图片 host + 带 m3u8/mp4/video
    assert!(links.iter().all(|l| {
        let low = l.url.to_ascii_lowercase();
        (low.starts_with("http://") || low.starts_with("https://"))
            && !["adkwai.com", "byteimg.com", "ffnews.cn", "qpic.cn"].iter().any(|h| low.contains(h))
            && (low.contains(".m3u8") || low.contains(".mp4") || low.contains("/video/"))
    }));
    // 学生会也有洞 EP8 实测含 girigirilove 简中线路
    assert!(links.iter().any(|l| l.url.contains("girigirilove.com")),
        "expected a girigirilove real link, got {:?}", links.iter().map(|l| &l.url).collect::<Vec<_>>());
    // 至少有一条 m3u8 或 mp4
    assert!(links.iter().any(|l| l.url.contains(".m3u8") || l.url.contains(".mp4")));
}

#[test]
fn anich_endpoint_order_builtin_first_then_dynamic() {
    let dynamic = vec![
        "https://new.example.org/".to_string(),
        "https://anich.sends.eu.org".to_string(), // 重复，应去重
        "http://insecure.example.org".to_string(), // http 不收
        "not a url".to_string(),
    ];
    let order = anich::endpoint_order(&dynamic);
    assert_eq!(order[0], "https://anich.sends.eu.org");
    assert_eq!(order[1], "https://eo.api.anich.sends.eu.org.cdn.cloudflare.net");
    assert!(order.contains(&"https://new.example.org".to_string()));
    assert_eq!(order.iter().filter(|s| *s == "https://anich.sends.eu.org").count(), 1);
    assert!(!order.iter().any(|s| s.starts_with("http://")));
}

#[test]
fn anich_dynamic_apis_from_json_extracts_base_and_list() {
    let body = r#"{"baseUrl":"https://x.example.org","apis":["https://a.example.org","https://b.example.org",123]}"#;
    let apis = anich::dynamic_apis_from_json(body);
    assert_eq!(apis, vec![
        "https://x.example.org".to_string(),
        "https://a.example.org".to_string(),
        "https://b.example.org".to_string(),
    ]);
}

#[test]
fn anich_wire_ops_decode_latest_and_vod() {
    let latest_bytes = fixture("anich_latest.bin");
    let body = serde_json::to_string(&latest_bytes).unwrap();
    let result = wire(json!({"op":"anich_decode_latest","body":body}));
    assert!(result["error"].is_null(), "wire latest error: {result}");
    let items = result["data"]["items"].as_array().expect("items array");
    assert!(items.len() >= 100);
    assert_eq!(items[0]["title"], "百炼成神3");

    let vod_body = String::from_utf8(fixture("anich_vod_39419_8.json")).unwrap();
    let result = wire(json!({"op":"anich_decode_vod","body":vod_body}));
    assert!(result["error"].is_null(), "wire vod error: {result}");
    let links = result["data"]["links"].as_array().expect("links array");
    assert!(!links.is_empty());
    assert!(links[0]["url"].as_str().unwrap().starts_with("http"));
}

#[test]
fn anich_bad_body_is_reported_not_panicking() {
    let result = wire(json!({"op":"anich_decode_latest","body":"not json"}));
    assert_eq!(result["error"], "anich_bad_body");
    let result = wire(json!({"op":"anich_decode_vod","body":"not json"}));
    assert_eq!(result["error"], "anich_vod_bad_json");
}

#[test]
fn anich_parse_detail_extracts_fields() {
    let body = String::from_utf8(fixture("anich_detail_39419.json")).expect("utf8");
    let detail = anich::parse_detail(&body).expect("parse detail");
    assert_eq!(detail.id, 39419);
    assert_eq!(detail.title, "学生会也有洞！");
    assert_eq!(detail.episode, 8);
    assert_eq!(detail.episodes_total, 12);
    assert_eq!(detail.status, "standard");
    assert!(detail.overview.contains("学生会"));
}

#[test]
fn anich_parse_detail_bad_json_is_error() {
    assert!(anich::parse_detail("not json").is_err());
    assert!(anich::parse_detail(r#"{"id":0,"title":""}"#).is_err());
}

#[test]
fn anich_parse_episodes_extracts_number_status_title() {
    let bytes = fixture("anich_episodes_39419.bin");
    let items = anich::parse_episodes(&bytes);
    assert_eq!(items.len(), 12, "expected 12 episodes, got {}", items.len());
    // 集数 = sort(f2)，从 1 开始；升序排列。
    assert_eq!(items[0].number, 1);
    assert_eq!(items[11].number, 12);
    // 前 8 集已更新（f1=status=1），后 4 集未更新。
    assert!(items[..8].iter().all(|ep| ep.available), "ep 1..8 must be available");
    assert!(items[8..].iter().all(|ep| !ep.available), "ep 9..12 must be unavailable");
    // 分集标题非空（f8）。
    assert!(items[0].title.contains("臭小鬼"));
    // airdate(f3 double) 至少第一集有值。
    assert!(items[0].airdate > 0.0, "ep1 airdate should decode from wire type 1, got {}", items[0].airdate);
}

#[test]
fn anich_parse_latest_airdate_decodes_double() {
    let bytes = fixture("anich_latest.bin");
    let items = anich::parse_latest(&bytes);
    // 至少有一条 airdate 解出非零 double（分星期要用）。
    assert!(items.iter().any(|it| it.airdate > 0.0), "at least one latest item should have airdate");
}

#[test]
fn anich_wire_ops_decode_detail_and_episodes() {
    let detail_body = String::from_utf8(fixture("anich_detail_39419.json")).unwrap();
    let result = wire(json!({"op":"anich_decode_detail","body":detail_body}));
    assert!(result["error"].is_null(), "wire detail error: {result}");
    assert_eq!(result["data"]["detail"]["title"], "学生会也有洞！");
    assert_eq!(result["data"]["detail"]["episodes_total"], 12);

    let ep_bytes = fixture("anich_episodes_39419.bin");
    let body = serde_json::to_string(&ep_bytes).unwrap();
    let result = wire(json!({"op":"anich_decode_episodes","body":body}));
    assert!(result["error"].is_null(), "wire episodes error: {result}");
    let items = result["data"]["items"].as_array().expect("items array");
    assert_eq!(items.len(), 12);
    assert_eq!(items[0]["number"], 1);
}

#[test]
fn anich_parse_list_tv_extracts_titles() {
    let bytes = fixture("anich_list_tv.bin");
    let items = anich::parse_list(&bytes);
    assert!(items.len() >= 20, "expected many list items, got {}", items.len());
    assert!(items.iter().all(|it| it.id > 0 && !it.title.trim().is_empty()));
    // Crossing borders 是实测第一 tv 条目
    assert!(items.iter().any(|it| it.title.contains("Crossing borders")),
        "expected Crossing borders in list, got {:?}", items.iter().take(3).map(|i| &i.title).collect::<Vec<_>>());
}

#[test]
fn anich_parse_search_response_same_shape_as_list() {
    // 307：/bangumi/search 的响应与 /bangumi/list 是同一套 pb（bangumi_list_），
    // 这份 fixture 是实测抓的真响应（keyword=进击&skip=0），确保 parse_list 能吃。
    let bytes = fixture("anich_search.bin");
    let items = anich::parse_list(&bytes);
    assert!(!items.is_empty(), "search fixture should decode to titles");
    assert!(items.iter().all(|it| it.id > 0 && !it.title.trim().is_empty()));
    assert!(items.iter().any(|it| it.title.contains("进击的巨人")),
        "expected 进击的巨人 in search results, got {:?}", items.iter().take(3).map(|i| &i.title).collect::<Vec<_>>());
}

#[test]
fn anich_wire_op_decode_list() {
    let bytes = fixture("anich_list_tv.bin");
    let body = serde_json::to_string(&bytes).unwrap();
    let result = wire(json!({"op":"anich_decode_list","body":body}));
    assert!(result["error"].is_null(), "wire list error: {result}");
    let items = result["data"]["items"].as_array().expect("items array");
    assert!(items.len() >= 20);
    assert_eq!(items[0]["id"].as_u64().unwrap() > 0, true);
}

#[test]
fn anich_wire_resolve_apis_builtin_first_then_dynamic_dedup() {
    let api_json = r#"{"baseUrl":"https://ani.emmmm.eu.org","apis":["https://api.500403.xyz","https://anich.sends.eu.org","http://plain.example.com","https://api.emmmm.eu.org.cdn.cloudflare.net"]}"#;
    let result = wire(json!({"op":"anich_resolve_apis","body":api_json}));
    assert!(result["error"].is_null(), "wire resolve error: {result}");
    let endpoints = result["data"]["endpoints"].as_array().expect("endpoints array");
    let list: Vec<&str> = endpoints.iter().map(|v| v.as_str().unwrap()).collect();
    // 内置活域名排最前；动态同域去重；明文 http 被拒；https 动态域名追加。
    assert_eq!(list[0], "https://anich.sends.eu.org");
    assert_eq!(list[1], "https://eo.api.anich.sends.eu.org.cdn.cloudflare.net");
    assert!(list.contains(&"https://ani.emmmm.eu.org"));
    assert!(list.contains(&"https://api.500403.xyz"));
    assert!(!list.iter().any(|s| s.starts_with("http://")), "plain http must be dropped: {list:?}");
    assert_eq!(list.iter().filter(|s| **s == "https://anich.sends.eu.org").count(), 1, "no dup");
}

#[test]
fn anich_parse_episodes_falls_back_to_ordinal_when_sort_is_zero() {
    // 真机反馈"选集显示 0"：该番 episodes 的 sort(f2)=0/缺失，集号必须按数组序号兜底，
    // 不能丢集、不能是 0。构造 3 条：sort=0 / sort 缺失 / sort=0 且未更新。
    fn episode(status: u8, sort: Option<u8>, title: &str) -> Vec<u8> {
        let mut d = Vec::new();
        d.push(0x08); d.push(status); // f1 status (bool varint)
        if let Some(s) = sort { d.push(0x10); d.push(s); } // f2 sort (varint)
        d.push(0x42); d.push(title.len() as u8); d.extend_from_slice(title.as_bytes()); // f8 title
        let mut out = Vec::new();
        out.push(0x0a); out.push(d.len() as u8); out.extend_from_slice(&d); // 外层 f1 repeated data
        out
    }
    let mut bytes = Vec::new();
    bytes.extend(episode(1, Some(0), "one"));
    bytes.extend(episode(1, None, "two"));
    bytes.extend(episode(0, Some(0), "three"));
    let items = anich::parse_episodes(&bytes);
    assert_eq!(items.len(), 3, "sort=0/缺失的集不能被丢弃，got {}", items.len());
    assert_eq!(items[0].number, 1, "sort=0 用序号兜底为 1");
    assert_eq!(items[1].number, 2, "sort 缺失用序号兜底为 2");
    assert_eq!(items[2].number, 3, "第三集序号兜底为 3");
    assert!(items[0].available && !items[2].available, "status 仍需正确解析");
}
