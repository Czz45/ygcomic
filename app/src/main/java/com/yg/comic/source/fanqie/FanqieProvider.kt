package com.yg.comic.source.fanqie

import com.yg.comic.source.BookDetail
import com.yg.comic.source.ChapterContent
import com.yg.comic.source.ParseResult
import com.yg.comic.source.SearchBook
import com.yg.comic.source.SourceChapter
import com.yg.comic.source.SourceProvider
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 番茄小说（fanqienovel.com）独立书源适配器。
 *
 * 不依赖 legado 规则引擎：直接调番茄网页端的公开 API（免签，只要 UA + Referer）。
 * 书源 JSON 里带 `"provider":"fanqie"`，由 SourceRepository.providerFor 路由到这里。
 *
 * 接口（均实测 200）：
 *  - 搜索  POST /api/author/search/search_book/v1?filter=127,127,127,127&page_count=10&page_index=N&query_word=K
 *  - 详情  GET  /api/book/info?bookId=<id>
 *  - 目录  GET  /api/reader/directory/detail?bookId=<id>
 *  - 正文  GET  /reader/<itemId>  →  window.__INITIAL_STATE__ → reader.chapterData.content（PUA 密文）
 *  - 发现  /api/rank/recommend/list?type=2&limit=30&offset=0
 *          /api/author/misc/top_book_list/v1/?limit=30&offset=0
 *          /api/rank/recent/update/list?limit=30&offset=0
 *
 * bookUrl 约定：`fy:<bookId>`；chapterUrl 约定：`fy:<itemId>`（正文 URL）；tocUrl 同 bookUrl。
 */
object FanqieProvider : SourceProvider {
    override val providerId: String = "fanqie"
    override val displayName: String = "番茄小说"

    private const val HOST = "https://fanqienovel.com"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    /** 番茄正文的 PUA 自定义映射表（372 字）。 */
    private val FQM = "D在主特家军然表场4要只v和?6别还g现儿岁??此象月3出战工相o男直失世F都平文什VO将真T那当?会立些u是十张学气大爱两命全后东性通被1它乐接而感车山公了常以何可话先pi叫轻M士w着变尔快l个说少色里安花远7难师放t报认面道S?克地度I好机U民写把万同水新没书电吃像斯5为y白几日教看但第加候作上拉住有法r事应位利你声身国问马女他Y比父xAHNsX边美对所金活回意到z从j知又内因点Q三定8Rb正或夫向德听更?得告并本q过记L让打f人就者去原满体做经K走如孩cG给使物?最笑部?员等受k行一条果动光门头见往自解成处天能于名其发总母的死手入路进心来h时力多开已许d至由很界n小与Z想代么分生口再妈望次西风种带J?实情才这?E我神格长觉间年眼无不亲关结0友信下却重己老2音字m呢明之前高PB目太e9起稜她也W用方子英每理便四数期中C外样a海们任"

    // ---------- 基础工具 ----------

    private fun bookIdOf(url: String): String =
        url.trim().removePrefix("fy:").trim().trim('/')

    private fun chapterIdOf(url: String): String {
        val s = url.trim().removePrefix("fy:").trim()
        val i = s.indexOf("/reader/")
        if (i >= 0) return s.substring(i + 8).trim('/')
        return s
    }

    private fun get(url: String, referer: String = "$HOST/"): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Referer", referer)
            setRequestProperty("Accept", "application/json,text/html,*/*")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            return String(bytes, Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun postJson(url: String, body: String = "{}"): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Referer", "$HOST/")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json, text/plain, */*")
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            return String(bytes, Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    /** 番茄 PUA 密文解码：charCode-0xE3E8 落在 FQM 内就换掉。 */
    private fun decodeContent(raw: String): String {
        if (raw.isEmpty()) return raw
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val k = ch.code - 0xE3E8
            if (k in 0 until FQM.length) sb.append(FQM[k]) else sb.append(ch)
        }
        return sb.toString()
    }

    private fun htmlToText(html: String): String {
        return html
            .replace(Regex("(?i)<\\s*br\\s*/?>"), "\n")
            .replace(Regex("(?i)</\\s*p\\s*>"), "\n")
            .replace(Regex("(?i)</\\s*div\\s*>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    // ---------- Provider 实现 ----------

    override fun parse(sourceJson: String): ParseResult = try {
        val obj = JSONObject(sourceJson)
        val name = obj.optString("bookSourceName")
        ParseResult(
            ok = true,
            name = name,
            url = obj.optString("bookSourceUrl"),
            hasSearch = true,
            hasExplore = obj.optString("exploreUrl", "").isNotBlank() || true,
        )
    } catch (e: Exception) {
        ParseResult(ok = false, error = e.message ?: "解析失败")
    }

    override fun search(sourceJson: String, key: String, page: Int): Result<List<SearchBook>> = runCatching {
        val enc = URLEncoder.encode(key, "UTF-8")
        val url = "$HOST/api/author/search/search_book/v1?filter=127,127,127,127&page_count=10&page_index=${(page - 1).coerceAtLeast(0)}&query_word=$enc"
        val text = postJson(url)
        val root = JSONObject(text)
        val data = root.optJSONObject("data") ?: return@runCatching emptyList()
        val arr = data.optJSONArray("search_book_data_list") ?: JSONArray()
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("book_id")
            SearchBook(
                name = o.optString("book_name"),
                author = o.optString("author"),
                kind = o.optString("category"),
                wordCount = o.optString("word_count"),
                lastChapter = o.optString("last_chapter_title"),
                intro = o.optString("book_abstract"),
                coverUrl = o.optString("thumb_url").ifBlank { o.optString("thumb_uri") },
                bookUrl = "fy:$id",
                sourceName = displayName,
                sourceUrl = HOST,
            )
        }
    }

    override fun explore(sourceJson: String, kindUrl: String, page: Int): Result<List<SearchBook>> = runCatching {
        val u = kindUrl.trim()
        when {
            u.contains("/api/rank/recommend/list") -> parseRecommend(u, page)
            u.contains("/api/author/misc/top_book_list") -> parseTopBook(u, page)
            u.contains("/api/rank/recent/update/list") -> parseRecent(u, page)
            else -> emptyList()
        }
    }

    private fun withOffset(u: String, page: Int): String {
        val limit = Regex("limit=(\\d+)").find(u)?.groupValues?.get(1)?.toIntOrNull() ?: 30
        val offset = (page - 1).coerceAtLeast(0) * limit
        return when {
            u.contains("offset=") -> u.replace(Regex("offset=\\d+"), "offset=$offset")
            else -> u + (if (u.contains("?")) "&" else "?") + "offset=$offset"
        }
    }

    private fun parseRecommend(u: String, page: Int): List<SearchBook> {
        val root = JSONObject(get(withOffset(u, page)))
        val arr = root.optJSONObject("data")?.optJSONArray("list") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            SearchBook(
                name = o.optString("bookName"),
                author = o.optString("author"),
                kind = o.optString("category"),
                intro = o.optString("abstract"),
                coverUrl = o.optString("thumbUri"),
                bookUrl = "fy:" + o.optString("bookId"),
                sourceName = displayName,
                sourceUrl = HOST,
            )
        }
    }

    private fun parseTopBook(u: String, page: Int): List<SearchBook> {
        val root = JSONObject(get(withOffset(u, page)))
        val arr = root.optJSONArray("book_list") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            SearchBook(
                name = o.optString("book_name"),
                author = o.optString("author"),
                kind = o.optString("category"),
                coverUrl = o.optString("thumb_url"),
                bookUrl = "fy:" + o.optString("book_id"),
                sourceName = displayName,
                sourceUrl = HOST,
            )
        }
    }

    private fun parseRecent(u: String, page: Int): List<SearchBook> {
        val root = JSONObject(get(withOffset(u, page)))
        val arr = root.optJSONObject("data")?.optJSONArray("data") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            SearchBook(
                name = o.optString("bookName"),
                author = o.optString("author"),
                kind = o.optString("category"),
                lastChapter = o.optString("title"),
                bookUrl = "fy:" + o.optString("bookId"),
                sourceName = displayName,
                sourceUrl = HOST,
            )
        }
    }

    override fun detail(sourceJson: String, bookUrl: String): Result<BookDetail> = runCatching {
        val id = bookIdOf(bookUrl)
        val root = JSONObject(get("$HOST/api/book/info?bookId=$id"))
        val d = root.optJSONObject("data") ?: throw RuntimeException("详情为空")
        val name = d.optString("bookName")
        if (name.isBlank()) throw RuntimeException("详情为空")
        BookDetail(
            name = name,
            author = d.optString("author"),
            kind = d.optString("category"),
            wordCount = d.optString("wordNumber"),
            lastChapter = d.optString("lastChapterTitle"),
            intro = d.optString("abstract"),
            coverUrl = d.optString("thumbUrl").ifBlank { d.optString("thumbUri") },
            tocUrl = "fy:$id",
        )
    }

    override fun toc(sourceJson: String, tocUrl: String): Result<List<SourceChapter>> = runCatching {
        val id = bookIdOf(tocUrl)
        val root = JSONObject(get("$HOST/api/reader/directory/detail?bookId=$id"))
        val d = root.optJSONObject("data") ?: throw RuntimeException("目录为空")
        val vols = d.optJSONArray("chapterListWithVolume") ?: JSONArray()
        val out = ArrayList<SourceChapter>()
        for (vi in 0 until vols.length()) {
            val vol = vols.optJSONArray(vi) ?: continue
            for (ci in 0 until vol.length()) {
                val o = vol.optJSONObject(ci) ?: continue
                out.add(
                    SourceChapter(
                        title = o.optString("title"),
                        url = "fy:" + o.optString("itemId"),
                        isVip = o.optBoolean("isChapterLock", false) || o.optBoolean("needPay", false),
                    ),
                )
            }
        }
        out
    }

    override fun content(sourceJson: String, chapterUrl: String): Result<ChapterContent> = runCatching {
        val itemId = chapterIdOf(chapterUrl)
        val html = get("$HOST/reader/$itemId", "$HOST/")
        val raw = extractInitialState(html) ?: throw RuntimeException("找不到正文")
        val state = JSONObject(raw)
        val cd = state.optJSONObject("reader")?.optJSONObject("chapterData")
            ?: throw RuntimeException("找不到 chapterData")
        val contentHtml = cd.optString("content")
        val text = htmlToText(decodeContent(contentHtml))
        ChapterContent(
            title = cd.optString("title"),
            text = text,
            images = emptyList(),
            nextUrl = cd.optString("nextItemId").takeIf { it.isNotBlank() && it != "0" }?.let { "fy:$it" } ?: "",
        )
    }

    /**
     * 封面补齐用：按 bookId 调 /api/book/info 取封面（thumbUrl / thumbUri）。
     * 番茄「最近更新」接口的列表数据没有封面字段，只能逐本查；失败返回 null。
     */
    fun coverById(bookId: String): String? = runCatching {
        if (bookId.isBlank()) return@runCatching null
        val root = JSONObject(get("$HOST/api/book/info?bookId=$bookId"))
        val d = root.optJSONObject("data") ?: return@runCatching null
        d.optString("thumbUrl").ifBlank { d.optString("thumbUri") }.ifBlank { null }
    }.getOrNull()

    /**
     * 从 reader 页 HTML 里抠出 `window.__INITIAL_STATE__={...}` 的那段 JSON。
     *
     * 不能用「非贪婪到 </script>」的正则：这版页面 state 后面是
     * `...}};\n            }\n        )()\n        </script>`，中间夹着 `}\n)()`，
     * `\s*;?\s*</script>` 匹配不上 → 整段失败 → 正文为空（章节列表正常，只是没内容）。
     * 这里用「= 后第一个 { 起按括号配对（跳过字符串里的引号）」的方式精确截出对象。
     */
    internal fun extractInitialState(html: String): String? {
        val marker = "window.__INITIAL_STATE__"
        val i = html.indexOf(marker)
        if (i < 0) return null
        val start = html.indexOf('{', i)
        if (start < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        var end = -1
        for (j in start until html.length) {
            val ch = html[j]
            if (inStr) {
                if (esc) esc = false
                else if (ch == '\\') esc = true
                else if (ch == '"') inStr = false
                continue
            }
            when (ch) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) { end = j; break }
                }
            }
        }
        if (end < 0) return null
        return html.substring(start, end + 1)
            .replace(Regex(":undefined(?=[,}\\]]|$)"), ":null")
            .replace(Regex("\\bundefined\\b"), "null")
    }
}
