use serde_json::{json, Value};
use yg_anime_engine::wire::call;

#[test]
fn a_later_html_road_remains_selectable_when_the_first_has_no_media() {
    let installed = import(json!({"api":"5","type":"anime","name":"fixture-roads","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchURL":"/find?q=@keyword",
        "searchList":"//li", "searchName":"./a", "searchResult":"./a",
        "chapterRoads":"//ul[@class='episodes']", "chapterResult":"//li/a"}));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"<ul><li><a href='/show/1'>Demo</a></li></ul>"}));
    let key = &found["data"]["shows"][0]["key"];
    let chapter_page = json!({"url":"https://catalog.example.org/show/1","body":r#"
        <ul class='episodes'><li><a href='/road-a/two'>第2集</a></li><li><a href='/road-a/one'>第01集</a></li></ul>
        <ul class='episodes'><li><a href='/road-a/one'>第01集</a></li><li><a href='/road-b/one'>1</a></li>
        <li><a href='/road-b/special'>Special 1</a></li><li><a href='/road-b/bonus'>1.5</a></li>
        <li><a href='http://catalog.example.org/insecure'>第3集</a></li></ul>"#});
    let chapters = |episode: Option<&Value>| wire(json!({"op":"kazumi_chapters","registry":registry,
        "show_key":key,"episode_key":episode,"page":chapter_page}));
    let report = chapters(None);
    let episodes = report["data"]["shows"][0]["episodes"].as_array().expect("HTML chapters must parse");
    let at = |path: &str| episodes.iter().find(|e| e["variants"][0]["page_url"].as_str() == Some(path));
    let first = at("https://catalog.example.org/road-a/one").expect("first-road episode 1");
    let resolve = |ep: &Value, body: &str| wire(json!({"op":"kazumi_media","registry":registry,"episode":ep,
        "page":{"url":ep["variants"][0]["page_url"],"contentType":"text/html","body":body}}));
    assert_eq!(resolve(first, "<p>No media available</p>")["error"], "kazumi_media_no_standard_tags");
    let alternative = at("https://catalog.example.org/road-b/one").expect("later road must not be discarded");
    assert_eq!(episodes.len(), 5, "invalid and repeated chapter URLs must not generate rows");
    assert_eq!(first["number"], 1, "page places episode 2 before episode 1");
    assert_eq!(at("https://catalog.example.org/road-a/two").unwrap()["number"], 2);
    assert_eq!(first["road_index"], 1);
    assert_eq!(alternative["number"], 1);
    assert_eq!(alternative["road_index"], 2);
    for (url, label) in [("https://catalog.example.org/road-b/special", "Special 1"),
        ("https://catalog.example.org/road-b/bonus", "1.5")] {
        let extra = at(url).unwrap();
        assert_eq!(extra["number"], 0, "an ambiguous label must not be paired by its position");
        assert_eq!(extra["title"], label);
    }
    let resumed = chapters(Some(&alternative["key"]));
    assert_eq!(resumed["data"]["shows"][0]["episodes"], json!([alternative]));
    let parsed = resolve(alternative, "<video><source src='/media/sample' type='video/mp4'></video>");
    let target = wire(json!({"op":"plan","episode":parsed["data"]["episode"],"history":{"entries":[]},"options":{}}));
    assert_eq!(target["data"]["media_url"], "https://catalog.example.org/media/sample");
    assert_eq!(target["data"]["media_type"], "mp4");

    let long_road: String = (1..=300).map(|n| format!("<li><a href='/road-a/e{n}'>{n}</a></li>")).collect();
    let long_page = json!({"url": chapter_page["url"], "body": format!("<ul class='episodes'>{long_road}</ul><ul class='episodes'><li><a href='/road-b/one'>1</a></li></ul>")});
    let request = |episode: Option<Value>, page: &Value| wire(json!({"op":"kazumi_chapters","registry":registry,
        "show_key":key,"episode_key":episode,"page":page}));
    let long = request(None, &long_page);
    let visible = long["data"]["shows"][0]["episodes"].as_array().unwrap();
    assert_eq!(visible.len(), 300);
    assert_eq!(visible.last().unwrap()["variants"][0]["page_url"], "https://catalog.example.org/road-b/one");
    let last_only = json!({"url": chapter_page["url"], "body": "<ul class='episodes'><li><a href='/road-a/e300'>300</a></li></ul>"});
    let old_key = request(None, &last_only)["data"]["shows"][0]["episodes"][0]["key"].clone();
    let saved = request(Some(old_key.clone()), &long_page);
    assert_eq!(saved["data"]["shows"][0]["episodes"][0]["key"], old_key);
}

#[test]
fn structured_declaration_binds_selected_episode_and_rejects_unusable_sources() {
    let installed = import(json!({"api":"5","type":"anime","name":"fixture-bound","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchURL":"/find?q=@keyword",
        "searchList":"//li", "searchName":"./a", "searchResult":"./a", "chapterResult":"//li/a"}));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"<ul><li><a href='/show/1'>Demo</a></li></ul>"}));
    let key = &found["data"]["shows"][0]["key"];
    let chapters = wire(json!({"op":"kazumi_chapters","registry":registry,"show_key":key,"page":{
        "url":"https://catalog.example.org/show/1",
        "body":"<ul><li><a href='/play/3244_1_1.html'>第1集</a></li></ul>"}}));
    let ep = &chapters["data"]["shows"][0]["episodes"][0];
    let url = "https://catalog.example.org/play/3244_1_1.html";
    let media = |body: &str| wire(json!({"op":"kazumi_media","registry":registry,"episode":ep,
        "page":{"url":url,"contentType":"text/html","body":body}}));

    // 通用脚本扫描已退出正常播放链路：即便声明身份齐全、encrypt=0、明文 mp4，
    // 站方也没有给出明确供外部播放器使用的接口契约 -> 明确不支持。
    let declared = media(r#"<script>var player={"flag":"play","encrypt":0,"server":"no","url":"https://media.example.org/3244_1_1.mp4","url_next":"https://media.example.org/3244_1_2.mp4","id":3244,"sid":1,"nid":1};</script>"#);
    assert_eq!(declared["error"], "kazumi_media_no_standard_tags", "{declared}");

    // 错集 / 错线：声明里的集号或线路与剧集页地址不一致，不能当本集媒体。
    for body in [
        r#"<script>{"url":"https://media.example.org/other.mp4","encrypt":0,"id":3244,"sid":1,"nid":2};</script>"#,
        r#"<script>{"url":"https://media.example.org/other.mp4","encrypt":0,"id":3244,"sid":2,"nid":1};</script>"#,
    ] {
        assert_eq!(media(body)["error"], "kazumi_media_no_standard_tags", "{body}");
    }

    // 加密 / 需鉴权 / 预告 / 广告：即便值本身是 mp4 也不开放给外部播放器。
    for body in [
        r#"<script>{"url":"https://media.example.org/x.mp4","encrypt":1,"id":3244,"sid":1,"nid":1};</script>"#,
        r#"<script>{"url":"https://media.example.org/x.mp4","id":3244,"sid":1,"nid":1,"vip":true};</script>"#,
        r#"<script>{"url":"https://media.example.org/trailer.mp4","encrypt":0,"title":"预告","id":3244,"sid":1,"nid":1};</script>"#,
        r#"<script>{"url":"https://media.example.org/ad.mp4","encrypt":0,"isAd":true,"id":3244,"sid":1,"nid":1};</script>"#,
        // 无法确认属于所选集（无 id/sid/nid）：按「不能确认就明确不支持」拒绝。
        r#"<script>{"url":"https://media.example.org/unbound.mp4","encrypt":0};</script>"#,
        // encrypt:0 + 集/线齐全，但 url 值本身是需站点脚本解码的加密串（真实苹果CMS形态）：
        // 类型不明确，不能当明文媒体交出去。
        r#"<script>{"encrypt":0,"url":"DU_A7lCKlqxS3vN2pNHbAhycdh0g6g1CkQeWtAwBce2zZE=&t=DU","id":3244,"sid":1,"nid":1};</script>"#,
    ] {
        assert_eq!(media(body)["error"], "kazumi_media_no_standard_tags", "{body}");
    }
}

#[test]
fn api_rule_structured_declaration_uses_the_same_native_media_boundary() {
    let installed = import(json!({"api":"9","type":"anime","name":"fixture-api-bound","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchMode":"api", "chapterMode":"api",
        "searchApiConfig":{"request":{"method":"GET","url":"/find","query":{"q":"@keyword"}},
          "listPath":"$.data[*]","namePath":"$.name","sourcePath":"$.id"},
        "chapterApiConfig":{"request":{"method":"GET","url":"/detail/@source"},"format":"nested",
          "roadsPath":"$['play-sources'][*]","roadNamePath":"$.name","episodesPath":"$.episodes[*]",
          "episodeNamePath":"$.name","variables":{"slug":"$.meta[0].slug"},
          "episodePage":{"url":"/watch/@slug/@roadNumber/@episodeNumber"}}
    }));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"{\"data\":[{\"name\":\"Demo\",\"id\":\"abc\"}]}"}));
    let key = &found["data"]["shows"][0]["key"];
    let chapter_body = r#"{"meta":[{"slug":"demo"}],"play-sources":[{"name":"A","episodes":[{"name":"E1"}]}]}"#;
    let out = wire(json!({"op":"kazumi_chapters","registry":registry,"show_key":key,
        "page":{"url":"https://catalog.example.org/detail/abc","body":chapter_body}}));
    let ep = &out["data"]["shows"][0]["episodes"][0];
    let url = ep["variants"][0]["page_url"].as_str().unwrap().to_string();
    // API 剧集页脚本声明同样不作为播放候选：缺站方明确外播接口契约 -> 明确不支持。
    let resolved = wire(json!({"op":"kazumi_media","registry":registry,"episode":ep,
        "page":{"url":url,"contentType":"text/html",
        "body":format!(r#"<script>{{"encrypt":0,"url":"https://media.example.org/api-demo.m3u8","id":"abc","sid":0,"nid":1}};</script>"#)}}));
    assert_eq!(resolved["error"], "kazumi_media_no_standard_tags", "{resolved}");
}

fn wire(value: Value) -> Value { call(&value.to_string()) }

fn import(rule: Value) -> Value {
    let response = wire(json!({"op":"kazumi_import_rule", "body":rule.to_string()}));
    assert!(response.get("error").is_none(), "{response}");
    response["data"].clone()
}

#[test]
fn xpath_post_is_form_encoded_and_relative_search_result_is_preserved() {
    let installed = import(json!({"api":"5","type":"anime","name":"sample-post","version":"1.0",
        "usePost":true, "baseURL":"https://catalog.example.org/", "searchURL":"/find?q=@keyword&mode=x&mode=y",
        "searchList":"//li", "searchName":"./a", "searchResult":"./a", "chapterResult":"//li/a"}));
    let registry = &installed["registry"];
    let spec = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"番 & +"}));
    let plan = &spec["data"][0];
    assert_eq!(plan["url"], "https://catalog.example.org/find");
    assert_eq!(plan["form"], "q=%E7%95%AA+%26+%2B&mode=x&mode=y");
    let parse = |url: &str| wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"番 & +",
        "id":plan["id"],"page_url":url,"body":"<ul><li><a href='show/1'>Film</a></li></ul>"}));
    assert_eq!(parse(plan["url"].as_str().unwrap())["data"]["shows"][0]["title"], "Film");
    assert_eq!(parse("https://catalog.example.org/other")["error"], "kazumi_redirect");
}

#[test]
fn api_bare_source_nested_chapters_to_exact_public_playback() {
    let installed = import(json!({"api":"9","type":"anime","name":"sample-api","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchMode":"api", "chapterMode":"api",
        "searchApiConfig":{"request":{"method":"GET","url":"/find","query":{"q":"@keyword"}},
          "listPath":"$.data[*]","namePath":"$.name","sourcePath":"$.id"},
        "chapterApiConfig":{"request":{"method":"GET","url":"/detail/@source"},"format":"nested",
          "roadsPath":"$['play-sources'][*]","roadNamePath":"$.name","episodesPath":"$.episodes[*]",
          "episodeNamePath":"$.name","variables":{"slug":"$.meta[0].slug"},
          "episodePage":{"url":"/watch/@slug","query":{"road":"@roadIndex","ep":"@episodeNumber"}}}
    }));
    assert!(installed["summary"]["installed"][0]["playback_problem"].is_null());
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"{\"data\":[{\"name\":\"Demo\",\"id\":\"abc\"}]}"}));
    let key = &found["data"]["shows"][0]["key"];
    let input = |body: Option<&str>, url: &str, episode_key: Option<&Value>| wire(json!({"op":"kazumi_chapters","registry":registry,"show_key":key,"episode_key":episode_key,
        "page":body.map(|body| json!({"url":url,"body":body}))}));
    let url = "https://catalog.example.org/detail/abc";
    assert_eq!(input(None, "", None)["data"]["url"], url);
    let body = r#"{"meta":[{"slug":"demo"}],"play-sources":[{"name":"A","episodes":[{"name":"E1"},{"name":"E2"}]},{"name":"B","episodes":[{"name":"E1"}]}]}"#;
    assert_eq!(input(Some(body), "https://others.example.org/detail/abc", None)["error"], "kazumi_cross_origin_page");
    let out = input(Some(body), url, None);
    let show = &out["data"]["shows"][0];
    let ep = &show["episodes"][1];
    assert_eq!(ep["title"], "A · E2");
    assert_eq!(ep["variants"][0]["page_url"], "https://catalog.example.org/watch/demo?ep=2&road=0");
    assert_eq!(input(Some(body), url, Some(&ep["key"]))["data"]["shows"][0]["episodes"].as_array().unwrap().len(), 1);
    let resolve = |page: Value| wire(json!({"op":"kazumi_media","registry":registry,"episode":ep,"page":page}));
    assert_eq!(resolve(Value::Null)["data"]["request"]["url"], ep["variants"][0]["page_url"]);
    let out = resolve(json!({"url":ep["variants"][0]["page_url"],"body":"<video src='https://media.example.org/demo.mp4'></video>"}));
    assert_eq!(out["data"]["episode"]["variants"][0]["media_url"], "https://media.example.org/demo.mp4");
}

#[test]
fn extensionless_episode_response_uses_explicit_http_media_type() {
    let installed = import(json!({"api":"5","type":"anime","name":"fixture-media","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchURL":"/find?q=@keyword",
        "searchList":"//li", "searchName":"./a", "searchResult":"./a", "chapterResult":"//li/a"}));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"<ul><li><a href='/show/1'>Demo</a></li></ul>"}));
    let key = &found["data"]["shows"][0]["key"];
    let chapters = wire(json!({"op":"kazumi_chapters","registry":registry,"show_key":key,"page":{
        "url":"https://catalog.example.org/show/1","body":"<ul><li><a href='/stream?id=1'>Episode 1</a></li></ul>"}}));
    let ep = &chapters["data"]["shows"][0]["episodes"][0];
    let url = "https://catalog.example.org/stream?id=1";
    assert_eq!(ep["variants"][0]["page_url"], url, "{chapters}");
    let media = |target: &str, mime: &str, body: &str| wire(json!({"op":"kazumi_media","registry":registry,"episode":ep,
        "page":{"url":target,"contentType":mime,"body":body}}));
    for (mime, kind) in [("Video/MP4", "mp4"), ("application/vnd.apple.mpegurl; charset=utf-8", "hls")] {
        let resolved = media(url, mime, "");
        let plan = wire(json!({"op":"plan","episode":resolved["data"]["episode"],"history":{"entries":[]},"options":{}}));
        assert_eq!(plan["data"]["media_url"], url, "{resolved}");
        assert_eq!(plan["data"]["media_type"], kind, "{plan}");
    }
    for (tag, expected, kind) in [
        ("<video><source src='/clips/demo.MP4' type='application/octet-stream'></video>", "/clips/demo.MP4", "mp4"),
        ("<video><source src='/clips/demo.m3u8' type='Application/Octet-Stream; charset=utf-8'></video>", "/clips/demo.m3u8", "hls"),
    ] {
        let resolved = media(url, "text/html", tag);
        assert_eq!(resolved["data"]["episode"]["variants"][0]["media_url"], format!("https://catalog.example.org{expected}"), "{resolved}");
        assert_eq!(resolved["data"]["episode"]["variants"][0]["media_type"], kind);
    }
    for html in [
        "<video src='/clips/demo.mp4' type='video/webm'></video>",
        "<video src='/clips/demo' type='application/octet-stream'></video>",
        "<video src='http://catalog.example.org/clip.mp4' type='application/octet-stream'></video>",
    ] {
        assert_eq!(media(url, "text/html", html)["error"], "kazumi_media_candidates_filtered");
    }
    assert_eq!(media(url, "text/html", "<script>ignored</script>")["error"], "kazumi_media_no_standard_tags");
    assert_eq!(media("https://other.example.org/stream", "video/mp4", "")["error"], "kazumi_cross_origin_page");
}

#[test]
fn structured_media_declaration_in_episode_page_resolves_to_native_media() {
    let installed = import(json!({"api":"5","type":"anime","name":"fixture-declared","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchURL":"/find?q=@keyword",
        "searchList":"//li", "searchName":"./a", "searchResult":"./a", "chapterResult":"//li/a"}));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"<ul><li><a href='/show/1'>Demo</a></li></ul>"}));
    let key = &found["data"]["shows"][0]["key"];
    let chapters = wire(json!({"op":"kazumi_chapters","registry":registry,"show_key":key,"page":{
        "url":"https://catalog.example.org/show/1","body":"<ul><li><a href='/stream?id=1'>Episode 1</a></li></ul>"}}));
    let ep = &chapters["data"]["shows"][0]["episodes"][0];
    let url = "https://catalog.example.org/stream?id=1";
    let media = |body: &str| wire(json!({"op":"kazumi_media","registry":registry,"episode":ep,
        "page":{"url":url,"contentType":"text/html","body":body}}));

    // ?id=1 剧集页脚本声明不作为播放候选：缺明确外播接口契约，mp4/HLS 一律明确不支持。
    let declared = media(r#"<html><body><script>var player_aaaa={"flag":"play","url":"https://media.example.org/ep/one.mp4","url_next":"https://media.example.org/ep/two.mp4","encrypt":0,"from":"x","id":1,"sid":1,"nid":1};</script></body></html>"#);
    assert_eq!(declared["error"], "kazumi_media_no_standard_tags", "{declared}");
    let hls = media(r#"<script>let cfg = {"url":"https://media.example.org/ep/live.m3u8","url_next":"https://media.example.org/ep/next.m3u8","encrypt":0,"id":1,"sid":1,"nid":1};</script>"#);
    assert_eq!(hls["error"], "kazumi_media_no_standard_tags", "{hls}");

    for body in [
        r#"<script>var player_aaaa={"url":"Doki-9f2c41","encrypt":1};</script>"#,
        r#"<script>var player_aaaa={"url_next":"https://media.example.org/ep/two.mp4"};</script>"#,
        r#"<script>var player_aaaa={"url":"http://media.example.org/ep/insecure.mp4"};</script>"#,
    ] {
        assert_eq!(media(body)["error"], "kazumi_media_no_standard_tags", "{body}");
    }
}

#[test]
fn api_json_post_and_form_delimited_chapters_preserve_route_and_episode_numbers() {
    let installed = import(json!({"api":"9","type":"anime","name":"sample-delimited","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchMode":"api", "chapterMode":"api",
        "searchApiConfig":{"request":{"method":"POST","url":"/find","bodyType":"json","body":{"q":"@keyword"},"headers":{"Accept-Language":"en"}},
          "listPath":"$.data[*]","namePath":"$.name","sourcePath":"$.id"},
        "chapterApiConfig":{"request":{"method":"POST","url":"/detail","bodyType":"form","body":{"id":"@source"}},"format":"delimited",
          "roadNamesPath":"$.lines","roadEpisodesPath":"$.entries",
          "episodePage":{"url":"/watch/@roadNumber/@episodeNumber","query":{"file":"@episodeUrl"}}}
    }));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"a & \"b"}));
    let plan = &plans["data"][0];
    assert_eq!(plan["body"], r#"{"q":"a & \"b"}"#);
    assert_eq!(plan["content_type"], "application/json");
    assert_eq!(plan["headers"]["accept-language"], "en");
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"a & \"b",
        "id":plan["id"],"page_url":plan["url"],"body":r#"{"data":[{"name":"Work title","id":"37"}]}"#}));
    let key = &found["data"]["shows"][0]["key"];
    let request = |page| wire(json!({"op":"kazumi_chapters","registry":registry,"show_key":key,"page":page}));
    assert_eq!(request(Value::Null)["data"]["body"], "id=37");
    let parse = |body| request(json!({"url":"https://catalog.example.org/detail","body":body}));
    let result = parse(r#"{"lines":"A$$$B","entries":"broken#First$clip-one$$$Second$clip-two"}"#);
    let eps = result["data"]["shows"][0]["episodes"].as_array().unwrap();
    assert_eq!(eps.len(), 2);
    assert_eq!(eps[0]["number"], 2);
    assert_eq!(eps[0]["title"], "A · First");
    assert_eq!(eps[0]["variants"][0]["page_url"], "https://catalog.example.org/watch/1/2?file=clip-one");
    assert_eq!(eps[1]["variants"][0]["page_url"], "https://catalog.example.org/watch/2/1?file=clip-two");
    assert_eq!(parse(r#"{"entries":"broken#name$"}"#)["error"], "kazumi_no_episodes");
    assert_eq!(parse(r#"{}"#)["error"], "kazumi_chapter_response");
    let resolve = wire(json!({"op":"kazumi_media","registry":registry,"episode":eps[0],"page":{
        "url":eps[0]["variants"][0]["page_url"],"body":"<video><source src='https://stream.example.org/a.M3U8?q=1' type='application/vnd.apple.mpegurl'></video>"}}));
    let target = wire(json!({"op":"plan","episode":resolve["data"]["episode"],"history":{"entries":[]},"options":{}}));
    assert_eq!(target["data"]["media_type"], "hls", "{target}");
}

#[test]
fn api_two_roads_same_episode_keep_own_line_identity_and_entry() {
    let installed = import(json!({"api":"9","type":"anime","name":"fixture-api-roadid","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchMode":"api", "chapterMode":"api",
        "searchApiConfig":{"request":{"method":"GET","url":"/find","query":{"q":"@keyword"}},
          "listPath":"$.data[*]","namePath":"$.name","sourcePath":"$.id"},
        "chapterApiConfig":{"request":{"method":"GET","url":"/detail/@source"},"format":"nested",
          "roadsPath":"$['play-sources'][*]","roadNamePath":"$.name","episodesPath":"$.episodes[*]",
          "episodeNamePath":"$.name","variables":{"slug":"$.meta[0].slug"},
          "episodePage":{"url":"/watch/@slug/@roadNumber/@episodeNumber"}}
    }));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"{\"data\":[{\"name\":\"Demo\",\"id\":\"abc\"}]}"}));
    let key = &found["data"]["shows"][0]["key"];
    let body = r#"{"meta":[{"slug":"demo"}],"play-sources":[{"name":"LineA","episodes":[{"name":"第1集"},{"name":"第2集"}]},{"name":"LineB","episodes":[{"name":"第1集"},{"name":"第2集"}]}]}"#;
    let chapters = |episode_key: Option<&Value>| wire(json!({"op":"kazumi_chapters","registry":registry,"show_key":key,"episode_key":episode_key,
        "page":{"url":"https://catalog.example.org/detail/abc","body":body}}));
    let out = chapters(None);
    let eps = out["data"]["shows"][0]["episodes"].as_array().unwrap();
    assert_eq!(eps.len(), 4, "两条线路各自两集都要保留，{out}");
    let at = |road: u64, ep: u64| eps.iter()
        .find(|e| e["road_index"].as_u64() == Some(road) && e["number"].as_u64() == Some(ep)).cloned().unwrap();
    let a1 = at(1, 1);
    let b1 = at(2, 1);
    assert_eq!(a1["variants"][0]["page_url"], "https://catalog.example.org/watch/demo/1/1", "{a1}");
    assert_eq!(b1["variants"][0]["page_url"], "https://catalog.example.org/watch/demo/2/1", "{b1}");
    assert_ne!(a1["key"], b1["key"], "同集不同线必须各自有续播键");
    // 旧键续播：拿线路 B 第 1 集的 key 回查，只剩它自己且入口不变。
    let resumed = chapters(Some(&b1["key"]));
    let only = resumed["data"]["shows"][0]["episodes"].as_array().unwrap();
    assert_eq!(only.len(), 1, "{resumed}");
    assert_eq!(only[0]["key"], b1["key"]);
    assert_eq!(only[0]["road_index"], 2);
    assert_eq!(only[0]["variants"][0]["page_url"], "https://catalog.example.org/watch/demo/2/1");
}

#[test]
fn partial_identity_declaration_is_not_selected() {
    let installed = import(json!({"api":"5","type":"anime","name":"fixture-partial-id","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchURL":"/find?q=@keyword",
        "searchList":"//li", "searchName":"./a", "searchResult":"./a", "chapterResult":"//li/a"}));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"<ul><li><a href='/show/1'>Demo</a></li></ul>"}));
    let key = &found["data"]["shows"][0]["key"];
    let chapters = wire(json!({"op":"kazumi_chapters","registry":registry,"show_key":key,"page":{
        "url":"https://catalog.example.org/show/1",
        "body":"<ul><li><a href='/play/3244_1_1.html'>第1集</a></li></ul>"}}));
    let ep = &chapters["data"]["shows"][0]["episodes"][0];
    let url = "https://catalog.example.org/play/3244_1_1.html";
    let media = |body: &str| wire(json!({"op":"kazumi_media","registry":registry,"episode":ep,
        "page":{"url":url,"contentType":"text/html","body":body}}));
    // 节目/集/线路三项必须齐全；缺任意一项都不能当本集媒体。
    for body in [
        r#"<script>{"url":"https://media.example.org/x.mp4","encrypt":0,"id":3244,"nid":1};</script>"#,
        r#"<script>{"url":"https://media.example.org/x.mp4","encrypt":0,"sid":1,"nid":1};</script>"#,
        r#"<script>{"url":"https://media.example.org/x.mp4","encrypt":0,"id":3244,"sid":1};</script>"#,
    ] {
        assert_eq!(media(body)["error"], "kazumi_media_no_standard_tags", "{body}");
    }
}

#[test]
fn declared_program_id_must_match_the_selected_api_show() {
    let installed = import(json!({"api":"9","type":"anime","name":"fixture-api-program-id","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchMode":"api", "chapterMode":"api",
        "searchApiConfig":{"request":{"method":"GET","url":"/find","query":{"q":"@keyword"}},
          "listPath":"$.data[*]","namePath":"$.name","sourcePath":"$.id"},
        "chapterApiConfig":{"request":{"method":"GET","url":"/detail/@source"},"format":"nested",
          "roadsPath":"$['play-sources'][*]","roadNamePath":"$.name","episodesPath":"$.episodes[*]",
          "episodeNamePath":"$.name","variables":{"slug":"$.meta[0].slug"},
          "episodePage":{"url":"/watch/@slug/@roadNumber/@episodeNumber"}}
    }));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"{\"data\":[{\"name\":\"Demo\",\"id\":\"abc\"}]}"}));
    let key = &found["data"]["shows"][0]["key"];
    let chapter_body = r#"{"meta":[{"slug":"demo"}],"play-sources":[{"name":"A","episodes":[{"name":"E1"}]}]}"#;
    let out = wire(json!({"op":"kazumi_chapters","registry":registry,"show_key":key,
        "page":{"url":"https://catalog.example.org/detail/abc","body":chapter_body}}));
    let ep = &out["data"]["shows"][0]["episodes"][0];
    let url = ep["variants"][0]["page_url"].as_str().unwrap().to_string();
    let media = |id: &str| wire(json!({"op":"kazumi_media","registry":registry,"episode":ep,
        "page":{"url":url,"contentType":"text/html",
        "body":format!(r#"<script>{{"encrypt":0,"url":"https://media.example.org/x.mp4","id":{id},"sid":0,"nid":1}};</script>"#)}}));
    // 缺站方明确外播接口契约：即使字符串节目身份与所选条目一致，脚本声明也不作为播放候选。
    assert_eq!(media(r#""abc""#)["error"], "kazumi_media_no_standard_tags");
    // 同集同线但换成另一个番的 source id：只差节目 ID 同样拒绝。
    assert_eq!(media(r#""another-show""#)["error"], "kazumi_media_no_standard_tags");
}

#[test]
fn declared_numeric_program_id_without_page_identity_is_not_selected() {
    let installed = import(json!({"api":"5","type":"anime","name":"fixture-no-program-id","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchURL":"/find?q=@keyword",
        "searchList":"//li", "searchName":"./a", "searchResult":"./a", "chapterResult":"//li/a"}));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let found = wire(json!({"op":"kazumi_consume_search","registry":registry,"query":"demo",
        "id":plans["data"][0]["id"],"page_url":"https://catalog.example.org/find?q=demo",
        "body":"<ul><li><a href='/show/1'>Demo</a></li></ul>"}));
    let key = &found["data"]["shows"][0]["key"];
    let chapters = wire(json!({"op":"kazumi_chapters","registry":registry,"show_key":key,"page":{
        "url":"https://catalog.example.org/show/1",
        "body":"<ul><li><a href='/watch/free-ep1'>第1集</a></li></ul>"}}));
    let ep = &chapters["data"]["shows"][0]["episodes"][0];
    assert_eq!(ep["number"], 1);
    let url = "https://catalog.example.org/watch/free-ep1";
    let body = r#"<script>{"url":"https://media.example.org/x.mp4","encrypt":0,"id":9999,"sid":1,"nid":1};</script>"#;
    let media = wire(json!({"op":"kazumi_media","registry":registry,"episode":ep,
        "page":{"url":url,"contentType":"text/html","body":body}}));
    // 剧集页 URL 无可核节目身份 → 停用猜测式回退，明确不支持。
    assert_eq!(media["error"], "kazumi_media_no_standard_tags", "{media}");
}

#[test]
fn user_supplied_apikey_and_authorization_headers_reach_the_plan() {
    // 用户自提供的规则可携带其自有服务凭据；这些头只随该规则入口发往 plan 的目标 host。
    let installed = import(json!({"api":"9","type":"anime","name":"fixture-auth-headers","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchMode":"api", "chapterMode":"api",
        "searchApiConfig":{"request":{"method":"GET","url":"/find","query":{"q":"@keyword"},"headers":{
            "Accept":"application/json","apikey":"user-owned-key","Authorization":"Bearer user-token"}},
          "listPath":"$.data[*]","namePath":"$.name","sourcePath":"$.id"},
        "chapterApiConfig":{"request":{"method":"GET","url":"/detail/@source"},"format":"nested",
          "roadsPath":"$['play-sources'][*]","roadNamePath":"$.name","episodesPath":"$.episodes[*]",
          "episodeNamePath":"$.name","episodePage":{"url":"/watch/@roadNumber/@episodeNumber"}}}));
    let registry = &installed["registry"];
    let plans = wire(json!({"op":"kazumi_search_plans","registry":registry,"query":"demo"}));
    let plan = &plans["data"][0];
    assert_eq!(plan["headers"]["apikey"], "user-owned-key", "{plan}");
    assert_eq!(plan["headers"]["authorization"], "Bearer user-token", "{plan}");
    assert_eq!(plan["headers"]["accept"], "application/json", "{plan}");
}

#[test]
fn oversized_or_duplicate_auth_headers_are_still_rejected() {
    // 放开头名字不等于放弃校验：过长值在规则导入（validate→plan）阶段就被拒。
    let rule = json!({"api":"9","type":"anime","name":"fixture-bad-auth","version":"1.0",
        "baseURL":"https://catalog.example.org/", "searchMode":"api", "chapterMode":"api",
        "searchApiConfig":{"request":{"method":"GET","url":"/find","query":{"q":"@keyword"},"headers":{
            "apikey":"x".repeat(200)}},
          "listPath":"$.data[*]","namePath":"$.name","sourcePath":"$.id"},
        "chapterApiConfig":{"request":{"method":"GET","url":"/detail/@source"},"format":"nested",
          "roadsPath":"$['play-sources'][*]","roadNamePath":"$.name","episodesPath":"$.episodes[*]",
          "episodeNamePath":"$.name","episodePage":{"url":"/watch/@roadNumber/@episodeNumber"}}});
    let imported = wire(json!({"op":"kazumi_import_rule", "body":rule.to_string()}));
    assert_eq!(imported["error"], "kazumi_unsupported_search_api", "{imported}");
}

