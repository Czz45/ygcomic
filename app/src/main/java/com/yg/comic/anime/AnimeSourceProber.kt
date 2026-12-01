package com.yg.comic.anime

import com.yg.comic.diagnostics.DiagEvent
import com.yg.comic.diagnostics.DiagModule
import com.yg.comic.diagnostics.DiagPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** 为一个探测候选提供一个全新的嗅探实例；与正常播放共用的那个彻底分开。 */
internal fun interface AnimeSnifferFactory {
    fun create(): KazumiSniffer
}

internal data class AnimeProbeCandidate(val sourceKey: String, val episode: AnimeEpisode)

internal data class AnimeProbeOutcome(
    val sourceKey: String,
    val episode: AnimeEpisode?,
    val failed: Boolean,
)

/**
 * 并发探测挑能播的源：每个候选起一个独立嗅探实例，受 [maxParallel] 限流；
 * 单源失败与其它源隔离，结果按候选原始顺序返回。探测到的 episode 的 variants
 * 已被写入直链（pageUrl=null），可直接复用播放快路径。
 *
 * 这里只做"拿直链"的并发，不做"验首帧"——后者仍由单播放器串行完成。
 */
internal class AnimeSourceProber(
    private val factory: AnimeSnifferFactory,
    private val resolve: (AnimeEpisode, KazumiSniffer) -> AnimeEpisode,
    private val maxParallel: Int = 2,
) {
    suspend fun probe(candidates: List<AnimeProbeCandidate>): List<AnimeProbeOutcome> = coroutineScope {
        val gate = Semaphore(maxParallel.coerceAtLeast(1))
        val deferred = candidates.map { candidate ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val sniffer = factory.create()
                    try {
                        val resolved = resolve(candidate.episode, sniffer)
                        AnimeProbeOutcome(candidate.sourceKey, resolved, false)
                    } catch (t: Throwable) {
                        // 单源失败不影响其它候选；不记完整 URL/敏感串。
                        AnimeProbeOutcome(candidate.sourceKey, null, true)
                    } finally {
                        // 每个探测实例用完即销毁，不泄漏 WebView。
                        sniffer.cancel()
                        sniffer.release()
                    }
                }
            }
        }
        deferred.map { it.await() }
    }

    companion object {
        fun firstPlayable(outcomes: List<AnimeProbeOutcome>): AnimeProbeOutcome? =
            outcomes.firstOrNull { !it.failed && it.episode != null }

        fun hasPlayable(outcomes: List<AnimeProbeOutcome>): Boolean =
            firstPlayable(outcomes) != null

        /** 所有拿到直链的候选，按源顺序，供串行验首帧逐个尝试。 */
        fun playableEpisodes(outcomes: List<AnimeProbeOutcome>): List<AnimeEpisode> =
            outcomes.mapNotNull { if (!it.failed) it.episode else null }

        /**
         * 把探测到的多个源直链合并进 base 的 variants（去重 sourceId），交给现有
         * fail()→plan() 链路串行尝试：一个源出不了画面就换下一个，出首帧即停。
         * 全部失败时回退 base（保留原 pageUrl），让 294 的 resolve 原链路接管。
         */
        fun mergeProbedEpisode(base: AnimeEpisode, outcomes: List<AnimeProbeOutcome>): AnimeEpisode {
            val collected = LinkedHashMap<String, AnimeVariant>()
            for (outcome in outcomes) {
                if (outcome.failed) continue
                val episode = outcome.episode ?: continue
                episode.variants.forEach { v ->
                    if (v.mediaUrl.isNotBlank() && v.pageUrl == null) collected.putIfAbsent(v.sourceId, v)
                }
            }
            if (collected.isEmpty()) return base
            return base.copy(variants = collected.values.toList())
        }

        /**
         * 探测兜底：有可播直链时照常合并；全失败/超时则清掉 base 的 pageUrl。
         * 这样 prepareEpisode 走"无 pageUrl"快路径，直接判无可用源，
         * 不会让正式阶段再对同样的源重复嗅探 15 秒（止血①，30s→15s）。
         */
        fun probeFallbackEpisode(base: AnimeEpisode, outcomes: List<AnimeProbeOutcome>): AnimeEpisode {
            if (hasPlayable(outcomes)) return mergeProbedEpisode(base, outcomes)
            return base.copy(variants = base.variants.map { it.copy(pageUrl = null) })
        }

        /**
         * 探测全失败诊断：候选数 > 0 且没有一个拿到直链时记一条 PROBE_EXHAUSTED，
         * count = 候选源数；有可播或压根没候选则不记（不算探测耗尽）。
         * 只产出日志事件，不参与播放决策。
         */
        fun probeExhausted(outcomes: List<AnimeProbeOutcome>, candidateCount: Int): DiagEvent? {
            if (candidateCount <= 0 || hasPlayable(outcomes)) return null
            return DiagEvent(DiagModule.ANIME, DiagPhase.PROBE_EXHAUSTED, count = candidateCount)
        }
    }
}

/**
 * 300 修复①：自动选源候选对齐。Kazumi 搜索结果的集数是空的，必须先用各源
 * 已加载好的完整 episodes 按 number + roadIndex 对出同一集。
 * - base 源固定排第一（降级顺序稳定）；
 * - 某个源取不到同集就跳过、继续下一个源，绝不因为第一家失败就探测耗尽；
 * - roadIndex 非空时只认同一线路，避免把别的线路错配成同一集。
 */
internal fun alignProbeCandidates(
    base: AnimeProbeCandidate,
    sourceShows: List<AnimeShow>,
): List<AnimeProbeCandidate> {
    val number = base.episode.number
    val road = base.episode.roadIndex
    val aligned = sourceShows.mapNotNull { show ->
        if (show.key == base.sourceKey) return@mapNotNull null
        val matches = show.episodes.filter { it.number == number }
        val picked = if (road != null) matches.firstOrNull { it.roadIndex == road } else matches.firstOrNull()
        picked?.let { AnimeProbeCandidate(show.key, it) }
    }
    return listOf(base) + aligned
}

/**
 * 300 修复②：手动重试用哪份数据。探测全败时自动流程用的是清掉 pageUrl 的临时集，
 * 但用户主动点重试必须拿回原始带 pageUrl 的集，才能重新打开播放页解析一遍
 * （而不是带着空 variants 直接进 plan 立刻失败）。key 不符或原始集没有 pageUrl 则退回当前集。
 */
internal fun retryEpisodeForPlayback(current: AnimeEpisode, original: AnimeEpisode?): AnimeEpisode =
    if (original != null && original.key == current.key && original.variants.any { it.pageUrl != null }) original
    else current

/** 串行验首帧的播放队列：fail() 一次推进一个候选，用完返回 null（降级回 294）。 */
internal data class AnimeProbePlayback(
    val episodes: List<AnimeEpisode>,
    val index: Int = 0,
) {
    val current: AnimeEpisode? get() = episodes.getOrNull(index)

    fun next(): AnimeProbePlayback? =
        if (index + 1 < episodes.size) copy(index = index + 1) else null
}

/** "自动检测播放可用"开关策略：默认开，仅显式 false 关闭。 */
internal object AnimeProbePolicy {
    const val KEY_AUTO_PROBE = "anime_auto_probe"
    /** 正式播放嗅探保留 15s（不过短，避免误杀慢源）；探测实例用 [probeSniffTimeoutSeconds] 短值。 */
    const val FORMAL_SNIFF_TIMEOUT_SECONDS = 15L

    fun autoProbeEnabled(raw: String?): Boolean = raw != "false"

    fun coerceParallel(value: Int): Int = value.coerceIn(1, 3)

    /** 探测单源短超时 6s：探测阶段并发抢速度，失败就降级，不让用户干等。 */
    fun probeSniffTimeoutSeconds(): Long = 6L
}
