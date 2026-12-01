package com.yg.comic.ui.reader

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val SPLIT_UNITS = 10_000
internal const val MIN_SPLIT_EDGE = 300
internal const val MAX_SPLIT_REGIONS = 16

@Serializable
internal data class SplitRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init {
        require(left in 0..SPLIT_UNITS && right in 0..SPLIT_UNITS && right - left >= MIN_SPLIT_EDGE)
        require(top in 0..SPLIT_UNITS && bottom in 0..SPLIT_UNITS && bottom - top >= MIN_SPLIT_EDGE)
    }
    companion object { val Full = SplitRect(0, 0, SPLIT_UNITS, SPLIT_UNITS) }
}

@Serializable
internal data class SplitLayout(val regions: List<SplitRect>) {
    init { require(regions.size in 1..MAX_SPLIT_REGIONS && regions.distinct().size == regions.size) }
    companion object { val Whole = SplitLayout(listOf(SplitRect.Full)) }
}

@Serializable
internal data class DetectedSplit(val aspect: Double, val layout: SplitLayout)

@Serializable
internal data class SplitTemplate(val reference: DetectedSplit, val manual: SplitLayout) {
    fun matches(other: DetectedSplit?): Boolean {
        if (other == null || abs(other.aspect / reference.aspect - 1) > .08) return false
        return other.layout.regions.size == reference.layout.regions.size &&
            other.layout.regions.zip(reference.layout.regions).all { (a, b) ->
                abs(a.left - b.left) <= 500 && abs(a.right - b.right) <= 500 &&
                    abs(a.top - b.top) <= 350 && abs(a.bottom - b.bottom) <= 350
            }
    }
}

@Serializable
internal data class ComicSplitSettings(
    val automatic: Boolean = true,
    val manual: Map<String, SplitLayout> = emptyMap(),
    val template: SplitTemplate? = null,
    val automaticPages: Set<String> = emptySet(),
) {
    fun editPage(rawKey: String, layout: SplitLayout) = copy(
        manual = manual + (rawKey to layout), automaticPages = automaticPages - rawKey,
    )
    fun resetPage(rawKey: String) = copy(
        manual = manual - rawKey, automaticPages = automaticPages + rawKey,
    )
    fun shouldAnalyze(rawKey: String): Boolean = rawKey !in manual &&
        (automatic || template != null || rawKey in automaticPages)

    fun resolve(rawKey: String, detected: DetectedSplit?): SplitLayout? = when {
        rawKey in manual -> manual[rawKey]
        rawKey !in automaticPages && template?.matches(detected) == true -> template.manual
        automatic || rawKey in automaticPages -> detected?.layout
        else -> null
    }
}

@Serializable
internal data class ComicSplitAnchor(val rawKey: String, val layout: SplitLayout, val region: SplitRect)

internal object ComicSplitCodec {
    private val json = Json { ignoreUnknownKeys = true }
    fun encode(settings: ComicSplitSettings) = json.encodeToString(settings)
    fun decode(raw: String?): ComicSplitSettings = raw?.let {
        runCatching { json.decodeFromString<ComicSplitSettings>(it) }.getOrNull()
    } ?: ComicSplitSettings()
    fun encodeAnchor(anchor: ComicSplitAnchor) = json.encodeToString(anchor)
    fun decodeAnchor(raw: String?): ComicSplitAnchor? = raw?.let {
        runCatching { json.decodeFromString<ComicSplitAnchor>(it) }.getOrNull()
    }
}

internal data class ComicVisualPage(val rawKey: String, val rawIndex: Int, val part: Int, val region: SplitRect?) {
    // Keep the first visual page anchored even when a raw image is recognized as a spread.
    val key: String = "$rawKey/$part"
}

internal class ComicVisualIndex(private val raw: List<String>, val layouts: Map<String, SplitLayout>) {
    private val starts = IntArray(raw.size)
    val pages = buildList {
        raw.forEachIndexed { index, key ->
            starts[index] = size
            val regions = layouts[key]?.regions
            if (regions.isNullOrEmpty()) add(ComicVisualPage(key, index, 0, null))
            else regions.forEachIndexed { n, box -> add(ComicVisualPage(key, index, n, box.takeUnless { it == SplitRect.Full })) }
        }
    }
    private val positions = pages.withIndex().associate { it.value.key to it.index }
    fun indexOf(key: String) = positions[key] ?: -1
    fun first(rawIndex: Int): Int = when {
        rawIndex <= 0 -> 0
        rawIndex >= starts.size -> pages.size
        else -> starts[rawIndex]
    }
    fun pager(dual: Boolean): ComicPagerIndex {
        val views = if (!dual) pages.map { listOf(it) } else buildList {
            // Pair by original images, so detecting an earlier spread never shifts parity later.
            for (rawStart in raw.indices step 2) {
                val start = starts[rawStart]
                val end = starts.getOrNull(rawStart + 2) ?: pages.size
                val pair = pages.subList(start, end)
                if (pair.all { it.region == null }) add(pair) else pair.forEach { add(listOf(it)) }
            }
        }
        return ComicPagerIndex(views)
    }
    fun restore(rawIndex: Int, anchor: ComicSplitAnchor?): Int {
        val key = raw.getOrNull(rawIndex)
        val offset = if (key != null && key == anchor?.rawKey && layouts[key] == anchor.layout) {
            anchor.layout.regions.indexOf(anchor.region).coerceAtLeast(0)
        } else 0
        return first(rawIndex) + offset
    }
}

internal class ComicPagerIndex(val views: List<List<ComicVisualPage>>) {
    private val positions = views.flatMapIndexed { index, pages -> pages.map { it.key to index } }.toMap()
    fun viewOf(key: String?) = positions[key] ?: 0
}

internal data class ComicSplitSample(val width: Int, val height: Int, val aspect: Double, val light: BooleanArray) {
    init { require(width > 0 && height > 0 && light.size == width * height && aspect.isFinite() && aspect > 0) }
    operator fun get(x: Int, y: Int) = light[y * width + x]
}

/** Only continuous light gutters with independent artwork on both sides count as a spread. */
internal fun detectComicSplit(image: ComicSplitSample): DetectedSplit? {
    val (w, h, aspect) = image
    if (w < 40 || h < 30 || aspect < .085 || aspect > 2.35) return null
    fun findBands(from: Int, until: Int, isBlank: (Int) -> Boolean): List<IntRange> = buildList {
        var start = from
        while (start < until) {
            if (!isBlank(start)) { start++; continue }
            var end = start + 1
            while (end < until && isBlank(end)) end++
            add(start until end)
            start = end
        }
    }
    fun pair(top: Int, bottom: Int): Int? {
        val height = bottom - top
        val rowAspect = aspect * h / height
        if (height < 30 || rowAspect !in 1.12..2.35) return null
        val start = (w * .30).roundToInt()
        val end = (w * .70).roundToInt()
        val gaps = findBands(start, end) { x ->
            (top until bottom).all { y -> image[x, y] }
        }.filter { it.first > start && it.last < end - 1 && it.count() in maxOf(2, (w * .012).roundToInt())..(w * .12).roundToInt() }
        fun panel(l: Int, r: Int): Boolean {
            val panelAspect = rowAspect * (r - l) / w
            if (panelAspect !in .39..1.18) return false
            // At least three quarters of the page height carry meaningful ink in both halves.
            var rows = 0
            for (y in top until bottom) {
                val ink = (l until r).count { x -> !image[x, y] }
                if (ink >= maxOf(2, (r - l) / 23)) rows++
            }
            return rows * 4 >= height * 3
        }
        return gaps.mapNotNull { gap ->
            val mid = (gap.first + gap.last + 1) / 2
            mid.takeIf { panel(0, gap.first) && panel(gap.last + 1, w) }
        }.singleOrNull()
    }
    fun rect(l: Int, t: Int, r: Int, b: Int) = SplitRect(
        (l * SPLIT_UNITS.toDouble() / w).roundToInt(), (t * SPLIT_UNITS.toDouble() / h).roundToInt(),
        (r * SPLIT_UNITS.toDouble() / w).roundToInt(), (b * SPLIT_UNITS.toDouble() / h).roundToInt(),
    )
    fun parts(top: Int, bottom: Int, mid: Int) = listOf(rect(mid, top, w, bottom), rect(0, top, mid, bottom))
    pair(0, h)?.let { return DetectedSplit(aspect, SplitLayout(parts(0, h, it))) }
    if (aspect > 1.10) return null

    val rows = findBands(1, h - 1) { y -> (0 until w).all { x -> image[x, y] } }
        .filter { it.count() >= maxOf(3, w / 60) && it.first > 1 && it.last < h - 2 }
        .map { (it.first + it.last + 1) / 2 }
    if (rows.isEmpty() || rows.size > 48) return null
    val boundaries = listOf(0) + rows + h
    val plans = mutableMapOf<Int, List<List<SplitRect>>>()
    fun visit(from: Int): List<List<SplitRect>> = plans.getOrPut(from) {
        if (from == boundaries.lastIndex) return@getOrPut listOf(emptyList())
        buildList {
            val top = boundaries[from]
            for (to in from + 1..boundaries.lastIndex) {
                val bottom = boundaries[to]
                val mid = pair(top, bottom) ?: continue
                for (rest in visit(to)) {
                    if (rest.size <= MAX_SPLIT_REGIONS - 2) add(parts(top, bottom, mid) + rest)
                    if (size > 1) return@buildList
                }
            }
        }
    }
    val unique = visit(0).singleOrNull()?.takeIf { it.size >= 4 } ?: return null
    return DetectedSplit(aspect, SplitLayout(unique))
}
