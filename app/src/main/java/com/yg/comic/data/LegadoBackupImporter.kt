package com.yg.comic.data

import android.content.Context
import android.net.Uri
import com.yg.comic.model.ReadProgress
import com.yg.comic.model.ReplaceRule
import com.yg.comic.source.SearchBook
import com.yg.comic.source.SourceChapter
import com.yg.comic.source.SourceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/**
 * 导入「阅读」(Legado) 导出的 backup.zip。
 *
 * 正确顺序（上一版踩过的坑）：**先把书源规则全量导进来，再导书**。
 * 只有规则在库里，抓目录时才有东西可用，也才能用"应用自己的搜索"去找一本可用的源。
 *
 * 包里和本项目有关的东西：
 *   bookSource.json  65 个书源规则，全量入库（订阅标记"阅读备份"）
 *   bookshelf.json   16 本书：书名/作者/封面/简介/分组 + durChapterIndex/Pos/Time（进度）
 *   bookGroup.json   书架分组名，导入后拼进书的标签
 *   replaceRule.json 替换/净化规则，导入到净化规则表
 *   readRecord.json  阅读时长统计（只做展示用，暂不落库）
 *   httpTTS.json     朗读接口配置（本项目朗读配置结构不同，暂不导入）
 * 其余（rssSources / dictRule / keyboardAssists / servers / themeConfig / config.xml /
 * txtTocRule / searchHistory / readConfig）与本项目结构无关，跳过。
 */
object LegadoBackupImporter {

    data class Imported(val name: String, val chapter: Int, val offset: Int, val byTitle: Boolean, val viaSearch: Boolean, val noToc: Boolean = false)
    data class AddedBook(val name: String, val chapter: Int, val offset: Int, val viaSearch: Boolean, val noToc: Boolean = false)
    data class Result(
        val total: Int = 0,
        val sourcesAdded: Int = 0,
        val rulesAdded: Int = 0,
        val matched: List<Imported> = emptyList(),
        val added: List<AddedBook> = emptyList(),
        val failed: List<String> = emptyList(),
        val error: String? = null,
    ) {
        val ok: Boolean get() = error == null
    }

    private class LegadoBook(
        val name: String,
        val author: String,
        val bookUrl: String,
        val tocUrl: String,
        val originName: String,
        val coverUrl: String,
        val chapterIndex: Int,
        val chapterPos: Int,
        val time: Long,
        val chapterTitle: String,
        val group: Int,
    )

    suspend fun import(
        context: Context,
        repo: BookRepository,
        uri: Uri,
        onProgress: (String) -> Unit = {},
        /** 进度分数（已完成本数 / 总本数），给界面画进度条用 */
        onCount: (Int, Int) -> Unit = { _, _ -> },
        /** 定长阶段（读书源、导规则）占的前置比例，0f..1f；剩余比例留给逐本对齐 */
        onPhase: (Float) -> Unit = {},
    ): Result = withContext(Dispatchers.IO) {
        try {
            val entries = readEntries(context, uri)
            val shelfBytes = entries["bookshelf.json"]
                ?: return@withContext Result(error = "这个压缩包里没有 bookshelf.json，可能不是阅读的备份文件")
            val legadoBooks = parseShelf(shelfBytes)
            if (legadoBooks.isEmpty()) return@withContext Result(error = "bookshelf.json 里没有读到书")
            onPhase(0.05f)
            val sourceEntries = entries["bookSource.json"]?.let { parseSources(it) }.orEmpty()
            val groupNames = entries["bookGroup.json"]?.let { parseGroups(it) }.orEmpty()

            // ---------- 1. 先把书源规则全量导入 ----------
            val installed = repo.bookSources.first()
            val installedUrls = installed.map { normUrl(it.url) }.filter { it.isNotBlank() }.toMutableSet()
            val toInsert = ArrayList<BookSourceEntity>()
            for ((name, json, url) in sourceEntries) {
                if (normUrl(url) in installedUrls) continue
                installedUrls.add(normUrl(url))
                toInsert.add(
                    BookSourceEntity(
                        name = name.ifBlank { url },
                        url = url,
                        json = json,
                        enabled = true,
                        createdAt = System.currentTimeMillis(),
                        groupName = "阅读备份",
                        sourceType = 0,
                        subscribeUrl = "legado://backup",
                        subscribeName = "阅读备份",
                    )
                )
            }
            if (toInsert.isNotEmpty()) {
                onProgress("正在导入 ${toInsert.size} 个书源…")
                repo.addBookSources(toInsert)
            }
            onPhase(0.10f)

            // ---------- 2. 替换/净化规则（有就导） ----------
            val rulesAdded = runCatching {
                entries["replaceRule.json"]?.let { bytes -> importReplaceRules(repo, bytes) } ?: 0
            }.getOrDefault(0)
            onPhase(0.15f)

            // 重新取一遍源列表（含刚导入的），做三套索引：完整域名 / 主域名 / 书源名
            // 索引直接用「备份自带的 65 个源」，不依赖数据库里装没装上：
            // 备份里的源一定是这本书当初用的那个，匹配最准。
            val backupSources = sourceEntries.map { Triple(it.first, it.second, it.third) }
            val allSources = repo.bookSources.first()
            val pool = ArrayList<Triple<String, String, String>>(backupSources)
            for (e in allSources) if (e.enabled) pool.add(Triple(e.name, e.json, e.url))
            val byFullHost = HashMap<String, String>()   // host -> json
            val byRootDomain = HashMap<String, String>() // 主域名(去掉 com/info/org) -> json
            val byName = HashMap<String, String>()       // 归一源名 -> json
            for (src in pool) {
                val h = normHost(src.third)
                if (h.isNotBlank()) byFullHost.putIfAbsent(h, src.second)
                val root = rootDomain(h)
                if (root.isNotBlank()) byRootDomain.putIfAbsent(root, src.second)
                byName.putIfAbsent(normSourceName(src.first), src.second)
            }
            val searchPool = pool.map { it.second }.distinct()

            // ---------- 3. 再逐本导书 + 进度 ----------
            val books = repo.books.first()
            val urlIndex = HashMap<String, Long>()
            val netSourceJson = HashMap<Long, String>()
            for (b in books) {
                val net = repo.networkBook(b.id) ?: continue
                urlIndex[normUrl(net.bookUrl)] = b.id
                urlIndex[normUrl(net.tocUrl)] = b.id
                netSourceJson[b.id] = net.sourceJson
            }
            val titleIndex = HashMap<String, MutableList<Long>>()
            for (b in books) titleIndex.getOrPut(normTitle(b.title)) { mutableListOf() }.add(b.id)

            val matched = ArrayList<Imported>()
            val added = ArrayList<AddedBook>()
            val failed = ArrayList<String>()

            // 逐本导书：4 本并发（同源站请求被自己的并发压着，不会把源打挂），
            // 每本 toc 超时 12s、只重试一次。之前串行 + 25s×2 是"导入慢"的主因：
            // 16 本里只要有几本抓不到目录，光等待就一分多钟。
            val gate = kotlinx.coroutines.sync.Semaphore(4)
            val done = java.util.concurrent.atomic.AtomicInteger(0)
            val outcomes = coroutineScope {
                legadoBooks.mapIndexed { i, lb ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            val n = done.incrementAndGet()
                            onProgress("正在对齐 $n/${legadoBooks.size}：${lb.name}")
                            onCount(n, legadoBooks.size)
                            importOne(repo, lb, byFullHost, byRootDomain, byName, urlIndex, netSourceJson, titleIndex)
                        }
                    }
                }.awaitAll()
            }
            for (o in outcomes) {
                o.imported?.let { matched.add(it) }
                o.added?.let { added.add(it) }
                o.failed?.let { failed.add(it) }
            }

            onProgress("")
            Result(
                total = legadoBooks.size,
                sourcesAdded = toInsert.size,
                rulesAdded = rulesAdded,
                matched = matched,
                added = added,
                failed = failed,
            )
        } catch (e: Exception) {
            Result(error = "读取失败：${e.message ?: "文件格式不对"}")
        }
    }

    private class Outcome(val imported: Imported? = null, val added: AddedBook? = null, val failed: String? = null)

    /** 单本书的对齐/加书（并发执行的最小单元）。 */
    private suspend fun importOne(
        repo: BookRepository,
        lb: LegadoBook,
        byFullHost: Map<String, String>,
        byRootDomain: Map<String, String>,
        byName: Map<String, String>,
        urlIndex: Map<String, Long>,
        netSourceJson: Map<Long, String>,
        titleIndex: Map<String, MutableList<Long>>,
    ): Outcome {
        val host = normHost(lb.bookUrl)
        val originJson = byFullHost[host] ?: byRootDomain[rootDomain(host)] ?: byName[normSourceName(lb.originName)]
        val existingId = urlIndex[normUrl(lb.bookUrl)] ?: urlIndex[normUrl(lb.tocUrl)]
            ?: titleIndex[normTitle(lb.name)]?.takeIf { it.size == 1 }?.first()
        val ownJson = existingId?.let { netSourceJson[it]?.takeIf { s -> s.isNotBlank() } }

        // A. 先用备份自己的源抓目录
        val sourceJson = ownJson ?: originJson
        val chapters = sourceJson?.let { tocWithRetry(it, lb.tocUrl.ifBlank { lb.bookUrl }) }.orEmpty()
        val viaSearch = false
        val useBookUrl = lb.bookUrl
        val useTocUrl = lb.tocUrl.ifBlank { lb.bookUrl }

        // 优先导书：目录抓不到也照加，正文/目录打不开交给用户自己换源
        val chapter = alignIndex(chapters.map { it.title }, lb.chapterTitle, lb.chapterIndex)
            ?: lb.chapterIndex.coerceAtLeast(0)
        val byTitle = chapters.isNotEmpty() && alignIndex(chapters.map { it.title }, lb.chapterTitle) != null
        val noToc = chapters.isEmpty()
        android.util.Log.i("YGImport", "导入 ${lb.name} 目录${chapters.size}章 定位第${chapter + 1}章 无目录=$noToc")
        if (sourceJson == null) return Outcome(failed = "${lb.name}（备份里找不到对应书源规则）")

        if (existingId != null && !viaSearch) {
            saveProgress(repo, existingId, chapter, lb)
            return Outcome(imported = Imported(lb.name, chapter, lb.chapterPos, byTitle, false, noToc))
        }
        return runCatching {
            val newId = repo.importNetworkBook(
                sourceId = 0L,
                sourceJson = sourceJson,
                sourceName = if (viaSearch) "搜索匹配" else lb.originName.ifBlank { "阅读备份" },
                title = lb.name,
                author = lb.author,
                bookUrl = useBookUrl,
                tocUrl = useTocUrl,
                coverUrl = lb.coverUrl,
            )
            saveProgress(repo, newId, chapter, lb)
        }.fold(
            onSuccess = { Outcome(added = AddedBook(lb.name, chapter, lb.chapterPos, viaSearch, noToc)) },
            onFailure = { Outcome(failed = "${lb.name}（加书失败：${it.message ?: "未知错误"}）") },
        )
    }

    private suspend fun saveProgress(repo: BookRepository, bookId: Long, chapter: Int, lb: LegadoBook) {
        repo.saveProgress(
            ReadProgress(
                bookId = bookId,
                pageIndex = chapter,
                chapterOffset = lb.chapterPos.coerceAtLeast(0),
                extra = ReadProgress.KIND_NOVEL,
                updatedAt = lb.time.takeIf { it > 1_000_000_000_000L } ?: System.currentTimeMillis(),
            )
        )
    }

    /** 抓目录：失败等 0.8 秒再试一次；单次 12 秒超时（够慢接口，又不至于一本书卡半分钟）。 */
    private suspend fun tocWithRetry(sourceJson: String, tocUrl: String): List<SourceChapter> {
        for (attempt in 0..1) {
            val r = withTimeoutOrNull(12_000L) {
                runCatching { SourceRepository.toc(sourceJson, tocUrl) }.getOrNull()?.getOrNull()
            }.orEmpty()
            if (r.isNotEmpty()) return r
            if (attempt == 0) kotlinx.coroutines.delay(800)
        }
        return emptyList()
    }

    /** 正文探针：抓目标章正文，非空才算这个源可用。 */
    private suspend fun probeContent(sourceJson: String?, chapterUrl: String?): Boolean {
        if (sourceJson.isNullOrBlank() || chapterUrl.isNullOrBlank()) return false
        val text = withTimeoutOrNull(20_000L) {
            runCatching { SourceRepository.content(sourceJson, chapterUrl) }.getOrNull()?.getOrNull()?.text
        }.orEmpty()
        return text.trim().length >= 20
    }

    /**
     * 用应用里已装的源搜同名书，找到第一本「书名归一相等 + 作者相同(或作者为空)」的结果。
     * 返回 (源JSON, 章节列表?, bookUrl, tocUrl) 里的前四项由调用方再抓目录。
     */
    private suspend fun searchUsableSource(
        sourceJsons: List<String>,
        name: String,
        author: String,
    ): Quadruple<String, String, String, String>? = coroutineScope {
        if (sourceJsons.isEmpty()) return@coroutineScope null
        val target = normTitle(name)
        val targetAuthor = normTitle(author)
        val found = AtomicBoolean(false)
        var hit: Quadruple<String, String, String, String>? = null
        // 分批并发，命中即停（后面的批次不再发请求）
        for (batch in sourceJsons.chunked(8)) {
            if (found.get()) break
            batch.map { srcJson ->
                async(Dispatchers.IO) {
                    if (found.get()) return@async null
                    val r = withTimeoutOrNull(30_000L) {
                        runCatching { SourceRepository.search(srcJson, name, 1) }.getOrNull()?.getOrNull()
                    }.orEmpty()
                    val book = r.firstOrNull { b: SearchBook ->
                        normTitle(b.name) == target && (targetAuthor.isBlank() || normTitle(b.author) == targetAuthor)
                    } ?: return@async null
                    found.set(true)
                    Quadruple(srcJson, "", book.bookUrl, "")
                }
            }.awaitAll().filterNotNull().firstOrNull()?.let { hit = it }
        }
        hit
    }

    private class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    // ---------- 规则导入 ----------

    private suspend fun importReplaceRules(repo: BookRepository, bytes: ByteArray): Int {
        val arr = JSONArray(String(bytes, Charsets.UTF_8))
        val items = ArrayList<ReplaceRule>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val pattern = o.optString("pattern").trim()
            if (pattern.isEmpty()) continue
            items.add(
                ReplaceRule(
                    name = o.optString("name").ifBlank { "阅读备份规则" },
                    group = o.optString("group", "阅读备份"),
                    pattern = pattern,
                    replacement = o.optString("replacement"),
                    scope = o.optString("scope", ""),
                    scopeTitle = o.optBoolean("scopeTitle", false),
                    scopeContent = o.optBoolean("scopeContent", true),
                    excludeScope = o.optString("excludeScope", ""),
                    isEnabled = true,
                    isRegex = o.optBoolean("isRegex", true),
                )
            )
        }
        if (items.isEmpty()) return 0
        repo.addReplaceRules(items)
        return items.size
    }

    // ---------- zip / json 解析 ----------

    private fun readEntries(context: Context, uri: Uri): Map<String, ByteArray> {
        val wanted = setOf("bookshelf.json", "bookSource.json", "bookGroup.json", "replaceRule.json")
        val out = HashMap<String, ByteArray>()
        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.substringAfterLast('/')
                    if (name in wanted && !out.containsKey(name)) out[name] = readAll(zip)
                    zip.closeEntry()
                }
            }
        }
        return out
    }

    private fun readAll(zip: ZipInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = zip.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun parseShelf(bytes: ByteArray): List<LegadoBook> {
        val arr = JSONArray(String(bytes, Charsets.UTF_8))
        val list = ArrayList<LegadoBook>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").trim().ifBlank { continue }
            list.add(
                LegadoBook(
                    name = name,
                    author = o.optString("author"),
                    bookUrl = o.optString("bookUrl"),
                    tocUrl = o.optString("tocUrl"),
                    originName = o.optString("originName"),
                    coverUrl = o.optString("coverUrl"),
                    chapterIndex = o.optInt("durChapterIndex", 0),
                    chapterPos = o.optInt("durChapterPos", 0),
                    time = o.optLong("durChapterTime", 0L),
                    chapterTitle = o.optString("durChapterTitle"),
                    group = o.optInt("group", 0),
                )
            )
        }
        return list
    }

    private fun parseSources(bytes: ByteArray): List<Triple<String, String, String>> {
        val arr = JSONArray(String(bytes, Charsets.UTF_8))
        val out = ArrayList<Triple<String, String, String>>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(Triple(o.optString("bookSourceName"), o.toString(), o.optString("bookSourceUrl")))
        }
        return out
    }

    /** bookGroup.json → (组序号, 组名) */
    private fun parseGroups(bytes: ByteArray): Map<Int, String> {
        val arr = JSONArray(String(bytes, Charsets.UTF_8))
        val out = HashMap<Int, String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out[o.optInt("groupId", i)] = o.optString("groupName", "")
        }
        return out
    }

    /**
     * 章节标题对齐：先严格比，再宽松比。
     * 宽松规则：去掉「第X章/第X节/第一百零四章」这类序号前缀和标点，只比标题正文，
     * 解决「第2章 摇红烛影忆平生」和「第二章 摇红烛影忆平生」对不上的问题。
     */
    private fun alignIndex(titles: List<String>, want: String, nearIndex: Int = -1): Int? {
        if (want.isBlank() || titles.isEmpty()) return null
        val w = normTitle(want)
        val strict = titles.indices.filter { normTitle(titles[it]) == w }
        if (strict.size == 1) return strict.first()
        val core = coreTitle(want)
        if (core.isNotBlank()) {
            val loose = titles.indices.filter { coreTitle(titles[it]) == core }
            if (loose.isNotEmpty()) {
                // 同名章节可能重复出现（神仙打架的"番外"标题）；取离备份章号最近的那个，
                // 避免《仙逆》这种被对到 1900 多章。
                return if (nearIndex >= 0) loose.minByOrNull { kotlin.math.abs(it - nearIndex) } else loose.first()
            }
        }
        // 标题文案对不上时退回「章号」比对：像《剑来》备份标题带卷名（"第一卷 笼中雀 第四章 黄鸟"）、
        // 我们目录只有"第四章 黄鸟"，或者中文数字/阿拉伯数字混写，靠章号定位最稳。
        val wantNum = chapterNumOf(want) ?: return null
        val nums = titles.map { chapterNumOf(it) }
        val hits = nums.indices.filter { nums[it] == wantNum }
        if (hits.isEmpty()) return null
        return if (nearIndex >= 0) hits.minByOrNull { kotlin.math.abs(it - nearIndex) } else hits.first()
    }

    /** 从标题里抠章号：优先最后一个「第N章」，支持中文数字（第七十三章 / 第七十三回）。 */
    private fun chapterNumOf(t: String): Int? {
        if (t.isBlank()) return null
        val cn = "[零〇一二两三四五六七八九十百千万]{1,10}"
        Regex("第\\s*([0-9]{1,5})\\s*[章话話回集节節篇]").findAll(t).lastOrNull()
            ?.let { m -> m.groupValues[1].toIntOrNull()?.let { return it } }
        Regex("第\\s*($cn)\\s*[章话話回集节節篇]").findAll(t).lastOrNull()
            ?.let { m -> cnToInt(m.groupValues[1])?.let { return it } }
        return null
    }

    /** 中文数字 → 阿拉伯数字（认不出返回 null）。 */
    private fun cnToInt(raw: String): Int? {
        if (raw.isBlank()) return null
        val digit = mapOf('零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3,
            '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
        var total = 0
        var section = 0
        var num = 0
        for (c in raw) {
            when {
                c in digit -> num = digit[c]!!
                c == '十' -> { section += (if (num == 0) 1 else num) * 10; num = 0 }
                c == '百' -> { section += (if (num == 0) 1 else num) * 100; num = 0 }
                c == '千' -> { section += (if (num == 0) 1 else num) * 1000; num = 0 }
                c == '万' -> { total += (if (section + num == 0) 1 else section + num) * 10000; section = 0; num = 0 }
                else -> return null
            }
        }
        val v = total + section + num
        return if (v > 0) v else null
    }

    /** 去掉章节序号前缀与标点，只留标题正文。 */
    private fun coreTitle(t: String): String = t.trim()
        .replace(Regex("^第[0-9０-９一二三四五六七八九十百千万零两]+[章节回卷部篇集话]\\s*"), "")
        .replace(Regex("^[0-9０-９]+[.、,，:：\\s]+"), "")
        .replace(Regex("[\\s\\p{Punct}，。、：；！？“”‘’（）《》「」…—·]"), "")
        .lowercase()

    private fun normUrl(u: String): String = u.trim().removeSuffix("/").lowercase()
        .removePrefix("https://").removePrefix("http://")

    private fun normHost(u: String): String = normUrl(u).substringBefore('/')

    /** 主域名：xtangsanshu.info 和 xtangsanshu.com 归一到 xtangsanshu */
    private fun rootDomain(host: String): String {
        if (host.isBlank()) return ""
        val parts = host.split('.')
        return if (parts.size >= 2) parts[parts.size - 2] else host
    }

    private fun normSourceName(s: String): String = s.replace(Regex("[^\\p{L}\\p{N}]"), "").lowercase()

    private fun normTitle(t: String): String = t.trim()
        .removeSurrounding("《", "》")
        .replace(" ", "").replace("　", "")
        .replace("（", "(").replace("）", ")")
        .lowercase()
}
