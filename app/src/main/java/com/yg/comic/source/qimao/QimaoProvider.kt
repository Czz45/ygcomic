package com.yg.comic.source.qimao

import com.yg.comic.source.BookDetail
import com.yg.comic.source.ChapterContent
import com.yg.comic.source.ParseResult
import com.yg.comic.source.SearchBook
import com.yg.comic.source.SourceChapter
import com.yg.comic.source.SourceProvider
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 七猫免费小说（www.qimao.com）独立书源适配器。
 *
 * 不依赖 legado 规则引擎：直接调七猫网页端的公开接口 + SSR 页内嵌的 `window.__NUXT__` 变参函数。
 * 书源 JSON 里带 `"provider":"qimao"`，由 SourceRepository.providerFor 路由到这里。
 *
 * 接口（均实测 200）：
 *  - 搜索  GET  /api/search/result?keyword=<enc>&page=N&page_size=15 → data.search_list[]
 *  - 目录  GET  /api/book/chapter-list?book_id=<id> → data.chapters[]（id / title / is_vip）
 *  - 详情  GET  /shuku/<id>/ → window.__NUXT__ 里的 D.bookDetail={...} + D.bookIntroData={intro:"..."}
 *  - 正文  GET  /shuku/<bookId>-<chapterId>/ → window.__NUXT__ 里的 chapterData:"<HTML>"（VIP 章是密文）
 *
 * `window.__NUXT__=(function(a,b,...){ ...body... }(arg0,arg1,...));` 是 Nuxt SSR 的
 * 参数压缩写法：body 里的 `xx` 是参数名的引用，要到末尾 args 里取真实字面量。
 * 这里用「切 params / body / args → 按顶层逗号切 args → 名字→字面量查表 → 解析字面量」解析。
 *
 * bookUrl 约定：`qm:<bookId>`；chapterUrl 约定：`qm:<bookId>-<chapterId>`；tocUrl 同 bookUrl。
 */
object QimaoProvider : SourceProvider {
    override val providerId: String = "qimao"
    override val displayName: String = "七猫小说"

    private const val HOST = "https://www.qimao.com"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    // ---------- 基础工具 ----------

    private fun bookIdOf(url: String): String {
        val s = url.trim().removePrefix("qm:").trim().trim('/')
        val i = s.indexOf("/shuku/")
        if (i >= 0) return s.substring(i + 7).substringBefore('/').substringBefore('-').substringBefore('?')
        return s.substringBefore('-').substringBefore('?')
    }

    private fun chapterIdOf(url: String): String {
        val s = url.trim().removePrefix("qm:").trim().trim('/')
        val i = s.indexOf("/shuku/")
        val tail = if (i >= 0) s.substring(i + 7).substringBefore('/').substringBefore('?') else s
        return tail.substringAfter('-', "")
    }

    private fun get(url: String, referer: String = "$HOST/"): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Referer", referer)
            setRequestProperty("Accept", "text/html,application/json,*/*")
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

    /** 把 JS 字符串字面量（带首尾引号）解码：\uXXXX、\n、\" 等。 */
    internal fun unescapeJsString(raw: String): String {
        val s = if (raw.length >= 2 && raw.first() == '"' && raw.last() == '"')
            raw.substring(1, raw.length - 1) else raw
        if (s.indexOf('\\') < 0) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\' || i == s.length - 1) { sb.append(c); i++; continue }
            val n = s[i + 1]
            when (n) {
                'n' -> { sb.append('\n'); i += 2 }
                'r' -> { sb.append('\r'); i += 2 }
                't' -> { sb.append('\t'); i += 2 }
                '"' -> { sb.append('"'); i += 2 }
                '\'' -> { sb.append('\''); i += 2 }
                '\\' -> { sb.append('\\'); i += 2 }
                '/' -> { sb.append('/'); i += 2 }
                'b' -> { sb.append('\b'); i += 2 }
                'f' -> { sb.append('\u000C'); i += 2 }
                'u' -> {
                    val hex = if (i + 6 <= s.length) s.substring(i + 2, i + 6) else ""
                    val cp = hex.toIntOrNull(16)
                    if (cp != null) { sb.append(cp.toChar()); i += 6 }
                    else { sb.append(c); i++ }
                }
                else -> { sb.append(n); i += 2 }
            }
        }
        return sb.toString()
    }

    /** 把一个 JS 字面量 token 变成字符串：`"abc"` → abc，`null` → ""，数字 → 原文。 */
    private fun literalToString(tok: String): String {
        val t = tok.trim()
        if (t.isEmpty() || t == "null" || t == "undefined") return ""
        if (t.startsWith("\"") && t.endsWith("\"")) return unescapeJsString(t)
        return t
    }

    /** 按顶层逗号切 args（跳过引号里的逗号、跳过括号深度）。 */
    internal fun splitArgs(s: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var depth = 0
        var inStr = false
        var esc = false
        for (ch in s) {
            if (inStr) {
                cur.append(ch)
                if (esc) esc = false
                else if (ch == '\\') esc = true
                else if (ch == '"') inStr = false
                continue
            }
            when (ch) {
                '"' -> { inStr = true; cur.append(ch) }
                '(', '[', '{' -> { depth++; cur.append(ch) }
                ')', ']', '}' -> { depth--; cur.append(ch) }
                ',' -> if (depth == 0) { out.add(cur.toString().trim()); cur.clear() } else cur.append(ch)
                else -> cur.append(ch)
            }
        }
        if (cur.isNotBlank()) out.add(cur.toString().trim())
        return out
    }

    /** 解析 `window.__NUXT__=(function(...){...}(...));` → (body, 参数名→字面量 表)。找不到返回 null。 */
    internal fun parseNuxt(html: String): Pair<String, Map<String, String>>? {
        val idx = html.indexOf("window.__NUXT__=")
        if (idx < 0) return null
        val close = html.indexOf("</script>", idx)
        val seg = if (close > 0) html.substring(idx, close) else html.substring(idx)
        val m = Regex("""^window\.__NUXT__=\(function\(([^)]*)\)\{(.*)\}\((.*)\)\);?\s*$""", RegexOption.DOT_MATCHES_ALL)
            .find(seg) ?: return null
        val params = m.groupValues[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val body = m.groupValues[2]
        val args = splitArgs(m.groupValues[3])
        if (params.size != args.size) return null
        val amap = HashMap<String, String>(params.size)
        for (i in params.indices) amap[params[i]] = args[i]
        return body to amap
    }

    /** 在 NUXT body 里按 `key:<token>` 取一个字段值（token 是参数名时查表）。 */
    private fun nuxtField(body: String, amap: Map<String, String>, key: String): String {
        val m = Regex("(?<![\\w$])" + Regex.escape(key) + ":([^,}]+)").find(body) ?: return ""
        val tok = m.groupValues[1].trim()
        val resolved = if (tok.startsWith("\"")) tok else amap[tok] ?: tok
        return literalToString(resolved)
    }

    /** 从 html 里切出 `key={...}` 的对象体（支持嵌套/字符串跳过）。找不到返回 null。 */
    internal fun objectAfter(body: String, key: String): String? {
        val marker = "$key={"
        val i = body.indexOf(marker)
        if (i < 0) return null
        val start = i + key.length + 1
        var depth = 0
        var inStr = false
        var esc = false
        for (j in start until body.length) {
            val ch = body[j]
            if (inStr) {
                if (esc) esc = false
                else if (ch == '\\') esc = true
                else if (ch == '"') inStr = false
                continue
            }
            when (ch) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return body.substring(start + 1, j) }
            }
        }
        return null
    }

    /** 取出 `key:"<JS 字符串>` 的原始内容（一直扫到未转义的引号），返回解码后的字符串。 */
    internal fun stringField(body: String, key: String): String? {
        val marker = "$key:\""
        val i = body.indexOf(marker)
        if (i < 0) return null
        val j = i + marker.length
        var k = j
        var esc = false
        while (k < body.length) {
            val ch = body[k]
            if (esc) esc = false
            else if (ch == '\\') esc = true
            else if (ch == '"') break
            k++
        }
        if (k >= body.length) return null
        return unescapeJsString(body.substring(j, k))
    }

    private fun htmlToText(html: String): String = html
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

    // ---------- Provider 实现 ----------

    override fun parse(sourceJson: String): ParseResult = try {
        val obj = JSONObject(sourceJson)
        ParseResult(
            ok = true,
            name = obj.optString("bookSourceName"),
            url = obj.optString("bookSourceUrl"),
            hasSearch = true,
            hasExplore = obj.optString("exploreUrl", "").isNotBlank(),
        )
    } catch (e: Exception) {
        ParseResult(ok = false, error = e.message ?: "解析失败")
    }

    override fun search(sourceJson: String, key: String, page: Int): Result<List<SearchBook>> = runCatching {
        val enc = URLEncoder.encode(key, "UTF-8")
        val text = get("$HOST/api/search/result?keyword=$enc&page=${page.coerceAtLeast(1)}&page_size=15")
        val arr = JSONObject(text).optJSONObject("data")?.optJSONArray("search_list")
            ?: return@runCatching emptyList()
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("book_id")
            SearchBook(
                name = o.optString("title"),
                author = o.optString("author"),
                kind = o.optString("category2_name"),
                wordCount = o.optString("words_num"),
                lastChapter = o.optString("latest_chapter_title"),
                intro = o.optString("intro"),
                coverUrl = o.optString("image_link"),
                bookUrl = "qm:$id",
                sourceName = displayName,
                sourceUrl = HOST,
            )
        }
    }

    override fun explore(sourceJson: String, kindUrl: String, page: Int): Result<List<SearchBook>> =
        Result.success(emptyList())

    override fun detail(sourceJson: String, bookUrl: String): Result<BookDetail> = runCatching {
        val id = bookIdOf(bookUrl)
        if (id.isBlank()) throw RuntimeException("bookId 为空")
        val html = get("$HOST/shuku/$id/")
        val (body, amap) = parseNuxt(html) ?: throw RuntimeException("找不到 NUXT 数据")
        val detailObj = objectAfter(body, "bookDetail") ?: throw RuntimeException("找不到 bookDetail")
        val name = nuxtField(detailObj, amap, "title")
        if (name.isBlank()) throw RuntimeException("详情为空")
        val intro = stringField(body, "intro").orEmpty()
        val cover = nuxtField(detailObj, amap, "image_link").ifBlank {
            nuxtField(detailObj, amap, "free_image_link")
        }
        BookDetail(
            name = name,
            author = nuxtField(detailObj, amap, "author"),
            kind = nuxtField(detailObj, amap, "category_2_name").ifBlank { nuxtField(detailObj, amap, "category_1_name") },
            wordCount = nuxtField(detailObj, amap, "words_num"),
            lastChapter = nuxtField(detailObj, amap, "latest_chapter_title"),
            intro = intro,
            coverUrl = cover,
            tocUrl = "qm:$id",
        )
    }

    override fun toc(sourceJson: String, tocUrl: String): Result<List<SourceChapter>> = runCatching {
        val id = bookIdOf(tocUrl)
        if (id.isBlank()) throw RuntimeException("bookId 为空")
        val text = get("$HOST/api/book/chapter-list?book_id=$id")
        val arr = JSONObject(text).optJSONObject("data")?.optJSONArray("chapters")
            ?: throw RuntimeException("目录为空")
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val cid = o.optString("id")
            SourceChapter(
                title = o.optString("title"),
                url = "qm:$id-$cid",
                isVip = o.optString("is_vip") == "1",
            )
        }
    }

    override fun content(sourceJson: String, chapterUrl: String): Result<ChapterContent> = runCatching {
        val raw = chapterUrl.trim().removePrefix("qm:").trim().trim('/')
        val bookId = raw.substringBefore('-')
        val chapterId = raw.substringAfter('-', "")
        if (bookId.isBlank() || chapterId.isBlank()) throw RuntimeException("章节地址无效")
        val html = get("$HOST/shuku/$bookId-$chapterId/")
        val (body, amap) = parseNuxt(html) ?: throw RuntimeException("找不到 NUXT 数据")

        val infoObj = objectAfter(body, "chapterInfo")
        val title = if (infoObj != null) nuxtField(infoObj, amap, "title") else ""
        val chapterData = stringField(body, "chapterData").orEmpty()
        val text = if (chapterData.startsWith("<")) htmlToText(chapterData) else ""

        val nextObj = objectAfter(body, "nextChapter")
        val nextBookId = if (nextObj != null) nuxtField(nextObj, amap, "book_id") else ""
        val nextChapterId = if (nextObj != null) nuxtField(nextObj, amap, "chapter_id") else ""
        val nextUrl = if (nextBookId.isNotBlank() && nextChapterId.isNotBlank()) {
            "qm:$nextBookId-$nextChapterId"
        } else ""

        ChapterContent(
            title = title,
            text = text,
            images = emptyList(),
            nextUrl = nextUrl,
        )
    }

    // ---------- 封面补齐（七猫首页榜单只有每盒第 1 条带 <img>，其余无封面） ----------

    /**
     * 搜索接口按书名查封面：`/api/search/result?keyword=<书名>` 的 search_list 里
     * 有 book_id + image_link。返回 (bookId → image_link) 映射（只留 book_id 能对上的条目）。
     * 找不到返回 null（失败静默，不抛）。
     */
    fun coverBySearch(name: String, expectBookId: String): String? = runCatching {
        val enc = URLEncoder.encode(name, "UTF-8")
        val text = get("$HOST/api/search/result?keyword=$enc&page=1&page_size=15")
        val arr = JSONObject(text).optJSONObject("data")?.optJSONArray("search_list")
            ?: return@runCatching null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("book_id") == expectBookId) {
                val u = o.optString("image_link")
                if (u.isNotBlank()) return@runCatching u
            }
        }
        null
    }.getOrNull()
}
