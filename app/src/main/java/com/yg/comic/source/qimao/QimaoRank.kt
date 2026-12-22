package com.yg.comic.source.qimao

import com.yg.comic.source.SearchBook
import java.net.HttpURLConnection
import java.net.URL

/**
 * 七猫免费小说（www.qimao.com）榜单适配器。
 *
 * 只做「榜单」：七猫官网首页 SSR HTML 里嵌着 4 个榜单盒（大热榜女生/大热榜男生/新书榜女生/新书榜男生），
 * 每盒 10 本，带书名、作者、封面、热度。七猫的目录/正文/搜索是客户端渲染，SSR 拿不到 → 不做书源，只做榜单卡片。
 *
 * 约定：bookUrl = "qm:<bookId>"（仅用于卡片标识，不为它做详情页——见 QimaoRankNote）。
 */
object QimaoRank {
    const val HOST = "https://www.qimao.com"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    /** 一个榜单盒：标题 + 榜单页链接（榜名用于分组显示）+ 书目 */
    data class RankBox(val title: String, val href: String, val books: List<SearchBook>)

    private fun get(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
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

    private fun unescape(s: String): String = s
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
        .trim()

    private fun attrOf(tag: String, name: String): String =
        Regex("""$name\s*=\s*"([^"]*)"""").find(tag)?.groupValues?.getOrNull(1).orEmpty()

    /** 抓七猫官网首页，解析 4 个榜单盒。失败返回空列表（不抛）。 */
    fun fetchRankBoxes(): List<RankBox> = runCatching {
        val html = get("$HOST/")
        parseRankBoxes(html)
    }.getOrDefault(emptyList())

    /** 解析七猫首页 HTML 里的 rank-list-box 榜单盒。纯函数，便于单测。 */
    fun parseRankBoxes(html: String): List<RankBox> {
        val out = ArrayList<RankBox>()
        val titleMarks = Regex("rank-list-box-title").findAll(html).map { it.range.first }.toList()
        if (titleMarks.isEmpty()) return emptyList()
        for (i in titleMarks.indices) {
            val start = titleMarks[i]
            val end = if (i + 1 < titleMarks.size) titleMarks[i + 1] else html.length
            val chunk = html.substring(start, end)
            // 标题：<em>大热榜</em> ... <em>女生</em>；href：/paihang/girl/hot/date
            val ems = Regex("<em[^>]*>([^<]+)</em>").findAll(chunk.substring(0, minOf(600, chunk.length)))
                .map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
            val title = ems.joinToString("").ifBlank { "七猫榜单" }
            val href = Regex("""href="(/paihang/[^"]+)"""").find(chunk.substring(0, minOf(600, chunk.length)))
                ?.groupValues?.getOrNull(1).orEmpty()
            val books = parseItems(chunk)
            if (books.isNotEmpty()) out.add(RankBox(title, href, books))
        }
        return out
    }

    private fun parseItems(chunk: String): List<SearchBook> {
        val items = Regex("""<li[^>]*class="[^"]*rank-list-box-list-item[^"]*"[^>]*>""").findAll(chunk)
            .map { it.range.first }.toList()
        val out = ArrayList<SearchBook>()
        for (k in items.indices) {
            val s = items[k]
            val e = if (k + 1 < items.size) items[k + 1] else chunk.length
            val li = chunk.substring(s, e)
            // 书名+链接：<span class="s-tit"><a href="https://www.qimao.com/shuku/1879266/">书名</a>
            val titleLink = Regex("""<span[^>]*class="s-tit"[^>]*>\s*<a[^>]*href="([^"]+)"[^>]*>([^<]+)</a>""")
                .find(li) ?: continue
            val bookUrlRaw = titleLink.groupValues[1].trim()
            val name = unescape(titleLink.groupValues[2]).trim()
            if (name.isEmpty()) continue
            val id = Regex("/shuku/(\\d+)").find(bookUrlRaw)?.groupValues?.getOrNull(1).orEmpty()
            // 作者：<span class="s-des"><a ...>作者</a>
            val author = Regex("""<span[^>]*class="s-des"[^>]*>\s*<a[^>]*>([^<]+)</a>""")
                .find(li)?.groupValues?.getOrNull(1)?.let { unescape(it) }.orEmpty()
            // 热度：<span class="s-heat"><em>175.6</em>万热度</span>
            val heat = Regex("""<span[^>]*class="s-heat"[^>]*>.*?<em[^>]*>([^<]+)</em>\s*([^<]*)""")
                .find(li)?.let { (it.groupValues[1] + it.groupValues[2].replace("热度", "")).trim() }.orEmpty()
            // 封面：<img src="..." ... class="book-cover-src">
            val cover = Regex("""<img[^>]*src="([^"]+)"[^>]*>""").find(li)?.let { attrOf(it.value, "src") }.orEmpty()
            out.add(
                SearchBook(
                    name = name,
                    author = author,
                    kind = heat.ifBlank { "七猫榜单" },
                    coverUrl = cover,
                    bookUrl = "qm:$id",
                    sourceName = "七猫榜单",
                    sourceUrl = HOST,
                )
            )
        }
        return out
    }
}
