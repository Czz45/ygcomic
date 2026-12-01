package com.yg.comic.anime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Kotlin port of Kazumi's WebView video sniffing parse boundary.
 *
 * The app loads the selected episode page in a headless WebView, injects
 * [injectionJs] at document start, and the injected code hooks the page's own
 * video element (`HTMLMediaElement.src` / `setAttribute` / `<source>`). When the
 * site's player sets a video source, the hook posts one JSON payload to the
 * bridge. [parse] is the only entry that turns such a payload into a native
 * media target; it accepts a result only when it is for the current request
 * (stale callbacks from a replaced episode are dropped) and points at a public
 * HTTPS origin with a supported, non-protected format.
 *
 * This deliberately does not trust the page-complete URL alone and does not
 * expose an unbounded bridge the site can call to "hand over" arbitrary media:
 * the bridge payload is produced by our own injected hook and is validated here.
 */
internal object KazumiSniff {
    const val BRIDGE_NAME = "YGAnimeSniff"
    const val FORMAT_MP4 = "mp4"
    const val FORMAT_HLS = "hls"

    data class Media(val url: String, val mediaType: String, val offsetMs: Long)

    /** 只用于定位日志:把 hook 的 via 标签映射成白名单 engine 码,不参与任何播放决策。 */
    fun viaEngine(via: String?): String = when (via) {
        "xhr" -> "kazumi_sniff_via_xhr"
        "fetch" -> "kazumi_sniff_via_fetch"
        "response" -> "kazumi_sniff_via_response"
        "video" -> "kazumi_sniff_via_video"
        "iframe" -> "kazumi_sniff_via_iframe"
        "intercept" -> "kazumi_sniff_via_intercept"
        "parse_api" -> "kazumi_sniff_via_parse_api"
        else -> "kazumi_sniff_via_unknown"
    }

    /**
     * 从一段响应体里认出候选媒体直链,专供"解析型 API"用:真链藏在 JSON 字段里
     * (Win 实测 `/api/parse` 返回 `{"code":200,"url":".../index.m3u8"}`),不是 #EXTM3U 开头、
     * URL 里也没有 .m3u8,所以旧的 manifest 钩子抓不到。
     *
     * 只做提取,不做安全校验 —— 结果仍要经 [parse] 走 requestId 绑定 + public https + 格式白名单。
     * JSON 解析失败、没有 url 字段、或 url 不是 http(s)+媒体后缀,都返回 null。
     */
    fun extractMediaUrl(body: String, requestUrl: String? = null): String? {
        val text = body.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("#EXTM3U")) return requestUrl?.takeIf(::looksLikeMedia)
        val candidate = runCatching {
            Json.parseToJsonElement(text).jsonObject.let { obj ->
                listOfNotNull(
                    obj["url"]?.jsonPrimitive?.content,
                    obj["data"]?.jsonObject?.get("url")?.jsonPrimitive?.content,
                ).firstOrNull()
            }
        }.getOrNull()
        return candidate?.takeIf(::looksLikeMedia)
    }

    private fun looksLikeMedia(value: String): Boolean {
        val url = value.toHttpUrlOrNull() ?: return false
        if (url.scheme != "http" && url.scheme != "https") return false
        val path = url.encodedPath
        return path.contains(".m3u8", ignoreCase = true) ||
            path.contains("/m3u8", ignoreCase = true) ||
            path.contains(".mp4", ignoreCase = true)
    }

    /**
     * JS injected at document start; reports the first usable video source.
     *
     * Two parsers, mirroring Kazumi upstream:
     *  - modern ([useLegacyParser]=false): besides the video-tag hooks, hooks the
     *    page's own network layer (XHR open/send + Response.text + fetch). Any
     *    response body starting with `#EXTM3U` is an HLS manifest and its URL is
     *    reported with an explicit `hls` format — this is what reaches hls.js
     *    manifests generated inside a cross-origin player iframe.
     *  - legacy ([useLegacyParser]=true): a MutationObserver + interval watch all
     *    iframe src attributes (older sites point an iframe straight at media).
     *
     * Both funnel through [report] -> the bridge -> [parse], which still binds the
     * requestId and enforces public-HTTPS + format whitelist. All hooks skip
     * `blob:` sources (not a usable direct link).
     */
    fun injectionJs(requestId: Long, useLegacyParser: Boolean = false): String = (
"""
(function(){
  var rid = $requestId;
  var done = false;
  function fmt(u, t){
    var p = (u || '').split('?')[0].split('#')[0].toLowerCase();
    if (t && String(t).toLowerCase().indexOf('mpegurl') >= 0) return '$FORMAT_HLS';
    if (p.indexOf('.m3u8') >= 0) return '$FORMAT_HLS';
    if (p.indexOf('.mp4') >= 0) return '$FORMAT_MP4';
    return '';
  }
  function emit(u, kind, via){
    if (done || !u || !kind) return;
    done = true;
    try {
      window.$BRIDGE_NAME && window.$BRIDGE_NAME.onResult(JSON.stringify({
        url: String(u), format: kind, offsetMs: 0, requestId: rid,
        via: String(via || 'unknown')
      }));
    } catch (e) {}
  }
  function report(u, t, via){
    if (!u) return;
    var s = String(u);
    if (s.toLowerCase().indexOf('blob:') === 0) return;
    emit(s, fmt(s, t), via);
  }
  function reportHls(u, via){
    if (!u) return;
    var s = String(u);
    if (s.toLowerCase().indexOf('blob:') === 0) return;
    emit(s, '$FORMAT_HLS', via);
  }
  function isManifest(t){
    return !!t && String(t).replace(/^\s+/, '').indexOf('#EXTM3U') === 0;
  }
  function looksMedia(u){
    var p = (u || '').split('?')[0].split('#')[0].toLowerCase();
    return p.indexOf('.m3u8') >= 0 || p.indexOf('/m3u8') >= 0 || p.indexOf('.mp4') >= 0;
  }
  // 解析型 API:真链藏在 JSON 字段里(/api/parse -> {"code":200,"url":"...m3u8"})。
  function reportApiUrl(t, via){
    if (!t) return false;
    var s = String(t).trim();
    if (s.charAt(0) !== '{') return false;
    try {
      var o = JSON.parse(s);
      var u = o.url || (o.data && o.data.url);
      if (looksMedia(u)) { reportHls(u, via); return true; }
    } catch (e) {}
    return false;
  }
  try {
    var proto = window.HTMLMediaElement && HTMLMediaElement.prototype;
    if (proto) {
      var d = Object.getOwnPropertyDescriptor(proto, 'src');
      if (d && d.set) {
        Object.defineProperty(proto, 'src', { configurable: true, enumerable: d.enumerable,
          get: d.get, set: function(v){ report(v, '', 'video'); return d.set.call(this, v); } });
      }
      var orig = proto.setAttribute;
      proto.setAttribute = function(n, v){
        var name = String(n).toLowerCase();
        if (name === 'src') report(v, '', 'video');
        else if (name === 'type' && this && this.tagName === 'SOURCE') report(this.getAttribute('src'), v, 'video');
        return orig.apply(this, arguments);
      };
    }
    function scan(){
      var nodes = document.querySelectorAll('video, video source');
      for (var i = 0; i < nodes.length; i++) {
        var s = nodes[i].currentSrc || nodes[i].src || (nodes[i].getAttribute && nodes[i].getAttribute('src'));
        if (s) { report(s, nodes[i].getAttribute && nodes[i].getAttribute('type'), 'video'); return true; }
      }
      return false;
    }
    document.addEventListener('DOMContentLoaded', scan);
    // onPageFinished 注入时 DOMContentLoaded 已过,立即扫一次当前 DOM。
    if (document.readyState === 'interactive' || document.readyState === 'complete') scan();
    // 播放器脚本常在 load 后才建 video,挂一个短轮询兜底(100ms × 50 = 5s)。
    var tries = 0;
    var timer = setInterval(function(){
      if (done || scan() || ++tries >= 50) clearInterval(timer);
    }, 100);
  } catch (e) {}
""" + if (useLegacyParser) """
  // legacy 解析器:MutationObserver + 定时轮询盯所有 iframe src(老站 iframe 直指媒体)。
  try {
    // decodeVideoSource:老站 iframe src 常是 ?url=<编码后的真链>,解开后提交真 m3u8/mp4。
    function decodeSrc(u){
      var s = String(u || '');
      var d = s;
      try { d = decodeURIComponent(s); } catch(e) {}
      var q = d.indexOf('?');
      if (q >= 0) {
        var parts = d.substring(q + 1).split(/[&#]/);
        for (var i = 0; i < parts.length; i++) {
          var eq = parts[i].indexOf('=');
          if (eq < 0) continue;
          var v = parts[i].substring(eq + 1);
          try { v = decodeURIComponent(v); } catch(e) {}
          if (looksMedia(v)) return v;
        }
      }
      return d;
    }
    function watchFrames(){
      var frames = document.querySelectorAll('iframe');
      for (var i = 0; i < frames.length; i++) {
        var s = frames[i].src || (frames[i].getAttribute && frames[i].getAttribute('src'));
        if (s) report(decodeSrc(s), '', 'iframe');
      }
    }
    if (window.MutationObserver) {
      var mo = new MutationObserver(function(){ watchFrames(); });
      mo.observe(document.documentElement || document,
        { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
    }
    var ft = setInterval(function(){ if (done) clearInterval(ft); else watchFrames(); }, 200);
    watchFrames();
  } catch (e) {}
  // legacy 源也可能通过 XHR / fetch / Response.text 动态取 m3u8(解析型 API 或 hls.js)。
  // 与 iframe 盯梢并存,共用 done 标志:谁先抓到真链谁生效,parse() 安全闸不变。
  try {
    var XO = window.XMLHttpRequest && XMLHttpRequest.prototype.open;
    var XS = window.XMLHttpRequest && XMLHttpRequest.prototype.send;
    if (XO && XS) {
      XMLHttpRequest.prototype.open = function(method, url){
        try { this.__ygUrl = url; } catch (e) {}
        return XO.apply(this, arguments);
      };
      XMLHttpRequest.prototype.send = function(){
        try {
          var self = this;
          this.addEventListener('load', function(){
            try {
              var body = '';
              try { body = self.responseText || ''; } catch (e) {}
              if (isManifest(body)) reportHls(self.responseURL || self.__ygUrl, 'xhr');
              else if (!reportApiUrl(body, 'parse_api') && looksMedia(self.responseURL || self.__ygUrl)) reportHls(self.responseURL || self.__ygUrl, 'xhr');
            } catch (e) {}
          });
        } catch (e) {}
        return XS.apply(this, arguments);
      };
    }
  } catch (e) {}
  try {
    if (window.Response && Response.prototype.text) {
      var RT = Response.prototype.text;
      Response.prototype.text = function(){
        var self = this;
        return RT.apply(this, arguments).then(function(t){
          try { if (isManifest(t)) reportHls(self.url, 'response'); else reportApiUrl(t, 'parse_api'); } catch (e) {}
          return t;
        });
      };
    }
  } catch (e) {}
  try {
    if (window.fetch) {
      var OF = window.fetch;
      window.fetch = function(){
        var p = OF.apply(this, arguments);
        try {
          p.then(function(resp){
            try {
              if (resp && resp.url && resp.clone) {
                resp.clone().text().then(function(t){
                  try { if (isManifest(t)) reportHls(resp.url, 'fetch'); else reportApiUrl(t, 'parse_api'); } catch (e) {}
                }).catch(function(){});
              }
            } catch (e) {}
          }).catch(function(){});
        } catch (e) {}
        return p;
      };
    }
  } catch (e) {}
""" else """
  // 新解析器:网络层 hook XHR / fetch / Response.text,抓 hls.js 动态 m3u8。
  try {
    var XO = window.XMLHttpRequest && XMLHttpRequest.prototype.open;
    var XS = window.XMLHttpRequest && XMLHttpRequest.prototype.send;
    if (XO && XS) {
      XMLHttpRequest.prototype.open = function(method, url){
        try { this.__ygUrl = url; } catch (e) {}
        return XO.apply(this, arguments);
      };
      XMLHttpRequest.prototype.send = function(){
        try {
          var self = this;
          this.addEventListener('load', function(){
            try {
              var body = '';
              try { body = self.responseText || ''; } catch (e) {}
              if (isManifest(body)) reportHls(self.responseURL || self.__ygUrl, 'xhr');
              else if (!reportApiUrl(body, 'parse_api') && looksMedia(self.responseURL || self.__ygUrl)) reportHls(self.responseURL || self.__ygUrl, 'xhr');
            } catch (e) {}
          });
        } catch (e) {}
        return XS.apply(this, arguments);
      };
    }
  } catch (e) {}
  try {
    if (window.Response && Response.prototype.text) {
      var RT = Response.prototype.text;
      Response.prototype.text = function(){
        var self = this;
        return RT.apply(this, arguments).then(function(t){
          try { if (isManifest(t)) reportHls(self.url, 'response'); else reportApiUrl(t, 'parse_api'); } catch (e) {}
          return t;
        });
      };
    }
  } catch (e) {}
  try {
    if (window.fetch) {
      var OF = window.fetch;
      window.fetch = function(){
        var p = OF.apply(this, arguments);
        try {
          p.then(function(resp){
            try {
              if (resp && resp.url && resp.clone) {
                resp.clone().text().then(function(t){
                  try { if (isManifest(t)) reportHls(resp.url, 'fetch'); else reportApiUrl(t, 'parse_api'); } catch (e) {}
                }).catch(function(){});
              }
            } catch (e) {}
          }).catch(function(){});
        } catch (e) {}
        return p;
      };
    }
  } catch (e) {}
""" + """
})();
""").trimIndent()

    /** Parse + validate one bridge payload. */
    fun parse(payload: String, currentRequestId: Long): Media {
        val obj = runCatching { Json.parseToJsonElement(payload).jsonObject }
            .getOrElse { throw AnimeEngineException("kazumi_unsupported_media") }
        val seenId = runCatching { obj["requestId"]?.jsonPrimitive?.content?.toLongOrNull() }
            .getOrNull()
        if (seenId != currentRequestId) throw AnimeEngineException("kazumi_sniff_stale")

        val rawUrl = runCatching { obj["url"]?.jsonPrimitive?.content }.getOrNull()
            ?: throw AnimeEngineException("kazumi_unsupported_media")
        val url = rawUrl.toHttpUrlOrNull()?.takeIf { it.isSafePublicPage() }
            ?: throw AnimeEngineException("kazumi_unsupported_media")

        val declared = runCatching { obj["format"]?.jsonPrimitive?.content?.lowercase() }.getOrNull()
        val mediaType = when {
            declared == FORMAT_HLS || declared == FORMAT_MP4 -> declared
            declared.isNullOrEmpty() && url.encodedPath.endsWith(".m3u8", ignoreCase = true) -> FORMAT_HLS
            declared.isNullOrEmpty() && url.encodedPath.endsWith(".mp4", ignoreCase = true) -> FORMAT_MP4
            else -> throw AnimeEngineException("kazumi_unsupported_media")
        }
        val offsetMs = runCatching { obj["offsetMs"]?.jsonPrimitive?.content?.toLongOrNull() }
            .getOrNull()?.coerceIn(0L, 24L * 60 * 60 * 1000) ?: 0L
        return Media(url.toString(), mediaType, offsetMs)
    }
}
