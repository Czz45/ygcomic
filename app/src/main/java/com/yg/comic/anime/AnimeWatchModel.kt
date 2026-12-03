package com.yg.comic.anime

/**
 * 播放页换源列表的纯数据与逻辑。
 *
 * 只做数据映射，不碰网络、不碰播放链路：把已有的搜索结果（state.sites）映射成
 * 换源列表要显示的三态行；把集数列表映射成横向 chip 条 + 下拉网格要用的数据。
 * 这样 UI 层只负责摆放，映射规则可以单测。
 */

internal enum class AnimeSourceStatus { AVAILABLE, UNAVAILABLE, CHECKING }

internal data class AnimeSourceRow(
    val key: String,
    val label: String,
    val status: AnimeSourceStatus,
    val problemCode: String? = null,
    val show: AnimeShow? = null,
    val current: Boolean = false,
)

internal data class AnimeWatchExpansion(
    val roadsExpanded: Boolean = false,
    val sourcesExpanded: Boolean = false,
    val episodesExpanded: Boolean = false,
    // 304：番剧详情区（标题/简介/加书架/集数/换源）折叠到播放器下方，点标题条展开。
    val detailExpanded: Boolean = false,
) {
    fun toggleRoads() = copy(roadsExpanded = !roadsExpanded, sourcesExpanded = false, episodesExpanded = false)
    fun toggleSources() = copy(sourcesExpanded = !sourcesExpanded, roadsExpanded = false, episodesExpanded = false)
    fun toggleEpisodes() = copy(episodesExpanded = !episodesExpanded, roadsExpanded = false, sourcesExpanded = false)
    fun toggleDetail() = copy(detailExpanded = !detailExpanded)

    /** 弹窗语义：打开某一个是互斥的，关闭只影响自己。 */
    fun openRoads() = copy(roadsExpanded = true, sourcesExpanded = false, episodesExpanded = false)
    fun openSources() = copy(sourcesExpanded = true, roadsExpanded = false, episodesExpanded = false)
    fun dismissRoads() = copy(roadsExpanded = false)
    fun dismissSources() = copy(sourcesExpanded = false)
}

/**
 * 换源列表里唯一应高亮成蓝色的行 key：当前正在播放、且确实可播的源。
 * 只有 current 且 AVAILABLE 才算；不可用/检测中即使被误标 current 也不高亮。
 */
internal fun highlightedSourceKey(rows: List<AnimeSourceRow>): String? =
    rows.firstOrNull { it.current && it.status == AnimeSourceStatus.AVAILABLE }?.key

/** 源行是否就是当前在播的源。真正在播的源名来自 attempt.target.sourceName（规则名），
 *  与该源的 label（sourceNames 拼接）或 show.sourceNames 任一命中即算。 */
private fun rowIsPlaying(row: AnimeSourceRow, playingSourceName: String): Boolean =
    row.label == playingSourceName || row.show?.sourceNames?.contains(playingSourceName) == true

/**
 * 换源弹窗里唯一应高亮的行 key——按"当前真正在播的源名"判定，不再依赖 episode.showKey。
 * 只认 AVAILABLE 行；源名为空或没有匹配的可用源时不高亮。
 * 换源后 episode.showKey 可能仍是旧源，但 attempt.target.sourceName 一定是真在播的源，
 * 用它判定才能让蓝色高亮跟着实际播放的源走。
 */
internal fun highlightKeyForPlayingSource(rows: List<AnimeSourceRow>, playingSourceName: String?): String? {
    if (playingSourceName.isNullOrBlank()) return null
    return rows.firstOrNull {
        it.status == AnimeSourceStatus.AVAILABLE && rowIsPlaying(it, playingSourceName)
    }?.key
}

object AnimeWatchModel {
    /** 横向集数条一屏约放几集 chip。 */
    const val EPISODE_CHIPS_PER_ROW = 7
    /** 下拉网格的列数。 */
    const val EPISODE_GRID_COLUMNS = 5
    /**
     * 305：选集 chip 的水平内边距（dp）。Miuix Button 默认 insideMargin 偏大，
     * 窄 chip 下会把两位集号 "01" 的第二位裁掉、只显示 "0"（真机反馈，非数据问题）。
     * 这里收到极小值，让两位数字完整显示。
     */
    const val EPISODE_CHIP_INSIDE_MARGIN_HORIZONTAL_DP = 2
    /** 两位集号（如 99）在最小字号下至少需要的文本宽度（dp）。 */
    const val EPISODE_NUMBER_MIN_TEXT_WIDTH_DP = 18
}

/**
 * 把各规则搜索报告映射成换源列表行。
 * - 有 show 且能播（playbackProblem==null）→ 可搜到，行带 [show] 供点击换源；
 * - 有 show 但不能播（playbackProblem!=null）→ 不可用，副标题走失败原因 code；
 * - report.problems 里的失败源 → 不可用，副标题走失败原因 code；
 * - 正在重试的源 id → 检测中；
 * - 全局搜索中且一行都没有 → 单个检测中占位行。
 *
 * 按 key 去重并保持首次出现顺序。
 */
internal fun animeWatchSources(
    sites: Map<String, AnimeResult>,
    retryingSites: Set<String>,
    searchingSites: Boolean,
    currentShowKey: String?,
): List<AnimeSourceRow> {
    val rows = LinkedHashMap<String, AnimeSourceRow>()
    sites.forEach { (siteId, report) ->
        report.shows.forEach { show ->
            val playable = show.playbackProblem == null
            rows.putIfAbsent(
                show.key,
                AnimeSourceRow(
                    key = show.key,
                    label = show.sourceNames.joinToString(" / "),
                    status = if (playable) AnimeSourceStatus.AVAILABLE else AnimeSourceStatus.UNAVAILABLE,
                    problemCode = show.playbackProblem,
                    show = if (playable) show else null,
                    current = show.key == currentShowKey,
                ),
            )
        }
        report.problems.forEach { problem ->
            val key = "problem:$siteId:${problem.name}"
            rows.putIfAbsent(
                key,
                AnimeSourceRow(
                    key = key,
                    label = problem.name,
                    status = AnimeSourceStatus.UNAVAILABLE,
                    problemCode = problem.code,
                ),
            )
        }
    }
    retryingSites.forEach { id ->
        rows.putIfAbsent(id, AnimeSourceRow(key = id, label = id, status = AnimeSourceStatus.CHECKING))
    }
    if (searchingSites && rows.isEmpty()) {
        rows["__searching__"] = AnimeSourceRow(key = "__searching__", label = "", status = AnimeSourceStatus.CHECKING)
    }
    return rows.values.toList()
}

/**
 * 换源弹窗里真正可列出的源：只保留 AVAILABLE（能搜到且规则声明可播）。
 * 不可用（错误/搜索失败/标记不可播）和检测中一律剔除——用户明确"错误的剔除掉，
 * 只显示能搜到的可用源"。标蓝仍由 [highlightedSourceKey] 在过滤后的列表上算。
 */
internal fun selectableSources(
    rows: List<AnimeSourceRow>,
    playingSourceName: String? = null,
): List<AnimeSourceRow> {
    val available = rows.filter { it.status == AnimeSourceStatus.AVAILABLE }
    if (playingSourceName.isNullOrBlank()) return available
    // 真正在播的源排最前，其余保持原顺序（稳定分区），不做任何提前试播/探测。
    return available.partition { rowIsPlaying(it, playingSourceName) }.let { (playing, rest) -> playing + rest }
}

/**
 * 线路平铺 chips：当前线路 + 所有可选线路，按 roadIndex 升序，按 key 去重。
 * 当前线路由调用方用 episode.key == current.key 标蓝；这里只负责合并排序，
 * roadIndex 缺失的排末尾。
 */
internal fun animeWatchRoads(current: AnimeEpisode, alternatives: List<AnimeEpisode>): List<AnimeEpisode> {
    val merged = LinkedHashMap<String, AnimeEpisode>()
    merged[current.key] = current
    alternatives.forEach { merged.putIfAbsent(it.key, it) }
    return merged.values.sortedBy { it.roadIndex ?: Int.MAX_VALUE }
}

internal data class AnimeEpisodeStrip(
    val chips: List<AnimeEpisode>,
    val currentIndex: Int,
    val showDropdown: Boolean,
)

internal fun animeEpisodeStrip(episodes: List<AnimeEpisode>, currentKey: String?): AnimeEpisodeStrip = AnimeEpisodeStrip(
    chips = episodes,
    currentIndex = episodes.indexOfFirst { it.key == currentKey },
    showDropdown = episodes.isNotEmpty(),
)

/**
 * 集数 chip 上的短标签：一屏约 7 个、宽约 45dp，只能放纯数字（参考图 01/02/03）。
 * 两位补零；序号非法（<=0）显示 "?"，不塞 episodeTitle 长文本，否则会被裁光看不到字。
 */
internal fun animeEpisodeNumberLabel(number: Int): String =
    if (number <= 0) "?" else number.toString().padStart(2, '0')

/**
 * 305：给定 chip 总宽度，扣掉两侧 [insideMarginHorizontalDp] 后，剩余文本宽度是否
 * 足以完整显示两位集号。用于把"01 被裁成 0"这个 UI 裁切问题变成可回归的纯逻辑断言：
 * 旧行为（Miuix 默认较大内边距）在窄 chip 上返回 false，修复后返回 true。
 *
 * 注意：这是布局约束的数值模型（容器宽度分配），不替代真机像素测量；真机观感仍由用户验证。
 */
internal fun animeEpisodeChipTextFits(
    chipWidthDp: Float,
    insideMarginHorizontalDp: Float = AnimeWatchModel.EPISODE_CHIP_INSIDE_MARGIN_HORIZONTAL_DP.toFloat(),
): Boolean = chipWidthDp - 2f * insideMarginHorizontalDp >= AnimeWatchModel.EPISODE_NUMBER_MIN_TEXT_WIDTH_DP

/**
 * 318：一条「线路」chip 的纯展示数据。
 * 之前 UI 直接把 variant.sourceName（AniCh 的 caption，形如「第01集·1080P」）当 label，
 * 同一集的多条直链 caption 完全相同，看着像一堆重复的集。这里改成「线路1/线路2…」，
 * 只有 caption 里带字幕组等非画质信息时才追加，画质单独放 [quality]。
 */
internal data class AnimeLineChip(
    val sourceId: String,
    val label: String,
    val quality: String,
    val current: Boolean,
    // 346：线路的稳定序号（0 基，取自 variant 内部顺序/直链 index），跨集不变，用于记住用户选中的线路。
    // 不用 sourceId 记忆——AniCh 的 sourceId 形如 anich:{集号}:{index}，集号变化就会变。
    val lineIndex: Int,
)

/**
 * 346：一条 variant 的稳定线路序号。AniCh 直链 sourceId 形如 "anich:{集号}:{index}"，
 * 取最后一段 index（跨集稳定）；占位/其它格式（如 "anich:{集号}" 只有两段）无法解析时退回其在列表中的位置。
 */
internal fun animeVariantLineIndex(variant: AnimeVariant, position: Int): Int {
    val parts = variant.sourceId.split(':')
    return if (parts.size >= 3) parts.last().toIntOrNull() ?: position else position
}

private val ANIME_QUALITY_TOKENS = listOf(
    "2160p", "4k", "uhd", "1080p", "fhd", "720p", "480p", "360p",
    "hevc", "h265", "h264", "avc", "bluray", "web-dl", "webdl", "webrip", "hdrip", "60fps",
)

/** 318：从 caption 抽统一画质词（大写），找不到返回空串。 */
internal fun animeVariantQuality(caption: String): String {
    val lower = caption.lowercase()
    val hit = ANIME_QUALITY_TOKENS.firstOrNull { lower.contains(it) } ?: return ""
    return when (hit) {
        "4k", "uhd", "2160p" -> "2160P"
        "1080p", "fhd" -> "1080P"
        "720p" -> "720P"
        "480p" -> "480P"
        "360p" -> "360P"
        "hevc", "h265", "h264", "avc" -> hit.uppercase()
        "bluray" -> "BLURAY"
        "web-dl", "webdl" -> "WEB-DL"
        "webrip" -> "WEBRip"
        "hdrip" -> "HDRip"
        "60fps" -> "60FPS"
        else -> hit.uppercase()
    }
}

/**
 * 318：caption 去掉「第N集/话/期」「画质词」「分隔符」后剩下的来源/字幕组标识（如「桜都字幕组」）。
 * 只剩纯数字或空都视为无信息，返回空串。
 */
internal fun animeVariantTail(caption: String): String {
    var s = caption
    s = s.replace(Regex("""第\s*\d+\s*[集话期]"""), " ")
    s = s.replace(
        Regex("""(?i)(2160p|4k|uhd|1080p|fhd|720p|480p|360p|hevc|h265|h264|avc|bluray|web-dl|webdl|webrip|hdrip|60fps)"""),
        " ",
    )
    s = s.replace(Regex("""[·•・\-_/|:：()（）\[\]【】]+"""), " ")
    s = s.replace(Regex("""\s+"""), " ").trim()
    return if (s.isBlank() || s.all { it.isDigit() }) "" else s
}

/**
 * 318：把同一集的 variants 映射成「线路」chips。
 * - 去重：同一 mediaUrl（为空则用 sourceId）只留一条，避免多条直链完全一样时重复列。
 * - 命名：线路1/线路2…（按出现顺序编号），有字幕组信息追加「·XX字幕组」，画质单列 [AnimeLineChip.quality]。
 * - current：与当前在播 variant 的 sourceId 相符即标当前。
 */
internal fun animeLineChips(
    variants: List<AnimeVariant>,
    playingSourceId: String?,
): List<AnimeLineChip> {
    val seen = LinkedHashMap<String, AnimeLineChip>()
    var line = 0
    variants.forEachIndexed { position, v ->
        val dedupKey = v.mediaUrl.ifBlank { v.sourceId }
        if (seen.containsKey(dedupKey)) return@forEachIndexed
        line += 1
        val quality = animeVariantQuality(v.sourceName)
        val tail = animeVariantTail(v.sourceName)
        val label = buildString {
            append("线路").append(line)
            if (tail.isNotBlank()) append(" · ").append(tail)
        }
        seen[dedupKey] = AnimeLineChip(
            sourceId = v.sourceId,
            label = label,
            quality = quality,
            current = v.sourceId == playingSourceId,
            lineIndex = animeVariantLineIndex(v, position),
        )
    }
    return seen.values.toList()
}

/**
 * 320：播放页底层「落点页」判定——返回 true 表示 AnimatedContent 目标应为 null（=目录页）。
 * - 播放态（watching）底层根本不画（单层壳，场上只留整页壳一份节点）。
 * - AniCh 番即使 subject 还在（加载失败/退出瞬间），也强制落回目录页，
 *   老详情页（选集/播放来源/复制诊断）对 AniCh 条目不可达。Kazumi 条目不强制，保留详情页。
 */
internal fun animeForceCatalogUnderPlayer(watching: Boolean, subjectIsAniCh: Boolean): Boolean =
    watching || subjectIsAniCh

/** 323：全屏播放态 = 路由在播放页(playing) 或 退出反向收回动画兜底中(leaving)。 */
internal fun animeFullscreenActive(playing: Boolean, leaving: Boolean): Boolean = playing || leaving

/** 323：返回是否可用——在播放页时永远可用，不依赖 subject/episode 是否已清空。 */
internal fun animeBackEnabled(playing: Boolean, hasSubject: Boolean, hasShow: Boolean, hasShelf: Boolean): Boolean =
    playing || hasSubject || hasShow || hasShelf

/**
 * 327：从书架直达播放时，第一帧就要算"在播放页"——否则会先闪一帧书架剧集列表（=用户看到的"有概率进详情页"）。
 * 只有同时满足「直达播放 + 有 shelfKey」才算，首页/目录进入(false) 不受影响。
 */
internal fun animeStartInPlay(openDirectlyToPlay: Boolean, shelfKey: String?): Boolean =
    openDirectlyToPlay && shelfKey != null

/**
 * 327：中间页（书架的剧集列表 / 加载页）是否可渲染。
 * 书架直达播放时永远不渲染——即便播放瞬时为 false（首帧/加载/失败），也只留在播放页的加载/重试态。
 */
internal fun animeShowsShelfIntermediate(watching: Boolean, openDirectlyToPlay: Boolean): Boolean =
    !watching && !openDirectlyToPlay

/**
 * 327：书架续播选集的统一规则——先按 episodeKey 精确匹配，再按集号兜底，最后回落第一集。
 * 保证"续播记录缺失 / 指向已下架的集"时都从第一集开始播，而不是停回剧集列表或详情页。
 */
internal fun animePickResumeKey(episodes: List<AnimeEpisode>, savedKey: String?, savedNumber: Int?): String? {
    if (episodes.isEmpty()) return null
    val byKey = savedKey?.let { k -> episodes.firstOrNull { it.key == k } }
    val byNumber = if (byKey == null && savedNumber != null && savedNumber > 0)
        episodes.firstOrNull { it.number == savedNumber } else null
    return (byKey ?: byNumber ?: episodes.first()).key
}
