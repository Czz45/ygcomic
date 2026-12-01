package com.yg.comic.anime

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

@Serializable
internal data class KazumiRepository(val url: String, val official: Boolean)

internal val kazumiOfficialRepository = KazumiRepository(
    url = "https://raw.githubusercontent.com/Predidit/KazumiRules/main/index.json",
    official = true,
)

@Serializable
internal data class KazumiItem(
    val name: String,
    val version: String,
    val author: String = "",
    val lastUpdate: Long = 0,
    val useNativePlayer: Boolean = true,
    val antiCrawlerEnabled: Boolean = false,
    val useLegacyParser: Boolean = false,
)

@Serializable
internal data class KazumiPreview(val repository: KazumiRepository, val items: List<KazumiItem>)

@Serializable
internal data class KazumiInstalled(
    val id: String,
    val repository: String,
    val name: String,
    val version: String,
    val enabled: Boolean,
    @SerialName("playback_problem") val playbackProblem: String? = null,
    @SerialName("rule_problem") val ruleProblem: String? = null,
)

@Serializable
internal data class KazumiSummary(
    val repositories: List<KazumiRepository> = emptyList(),
    val installed: List<KazumiInstalled> = emptyList(),
) {
    val enabledCount get() = installed.count { it.enabled }
}

@Serializable
internal data class KazumiMutation(
    val registry: JsonObject,
    val summary: KazumiSummary,
    val preview: KazumiPreview? = null,
)

@Serializable
internal data class KazumiFetch(val action: Action, val url: String, val item: KazumiItem? = null) {
    @Serializable
    enum class Action {
        @SerialName("preview") Preview,
        @SerialName("add") Add,
        @SerialName("install") Install,
    }
}

internal data class AnimeSourceResult(val id: String, val report: AnimeResult)

internal class KazumiStore(
    private val engine: AnimeEngine,
    private val read: () -> String?,
    private val write: (String) -> Unit,
    private val load: (KazumiDownloadPlan) -> String,
    private val loadSearch: (KazumiSearchPlan) -> KazumiSearchPage = { throw AnimeEngineException("kazumi_connect_failed") },
    private val loadPage: (KazumiPagePlan) -> KazumiSearchPage = { throw AnimeEngineException("kazumi_connect_failed") },
    private val loadObservedPage: ((KazumiPagePlan, (AnimeDiagDetail) -> Unit) -> KazumiSearchPage)? = null,
    private val sniffer: KazumiSniffer? = null,
) {
    /** 换集/换源/离开时废弃在途嗅探回调，防止旧集媒体进播放器。 */
    fun cancelSniff() { sniffer?.cancel() }
    fun releaseSniff() { sniffer?.release() }
    fun locate(key: String, episodeKey: String? = null, observe: ((AnimeDiagDetail) -> Unit)? = null): AnimeResult {
        val registry = snapshot() ?: throw AnimeEngineException("kazumi_rule_disabled_or_missing")
        val plan = engine.kazumiChapterPlan(registry, key)
        return engine.kazumiConsumeChapters(registry, key, episodeKey, fetchPage(plan, observe))
    }

    /**
     * Resolve an episode to native media only. A rule that only exposes a web
     * episode page (iframe / JS player, no static video tag, no third-party
     * playback API) has no legal native media source: surface the original
     * failure so the UI can tell the user "this line has no native playback,
     * try another source" instead of opening a web player.
     */
    fun resolve(
        episode: AnimeEpisode,
        useLegacyParser: Boolean = false,
        observe: ((AnimeDiagDetail) -> Unit)? = null,
        /** 探测池用独立嗅探实例覆盖；正常播放不传，继续用共用的那个。 */
        snifferOverride: KazumiSniffer? = null,
    ): AnimeEpisode {
        val registry = snapshot() ?: throw AnimeEngineException("kazumi_rule_disabled_or_missing")
        val step = engine.kazumiMedia(registry, episode)
        step.episode?.let { return it }
        val request = step.request ?: throw AnimeEngineException("kazumi_unsupported_media")
        val page = fetchPage(request, observe)
        // 解析入口显式报"页面无静态媒体"时才走嗅探。访问/身份/跨源/取消/不支持等错误
        // 一律原样抛出，绝不在 catch 里改走嗅探，也不把网页当媒体交给播放器。
        var noStaticMedia: AnimeEngineException? = null
        val static = try {
            engine.kazumiMedia(registry, episode, page).episode
        } catch (error: AnimeEngineException) {
            if (error.code == "kazumi_media_no_standard_tags") {
                noStaticMedia = error
                null
            } else throw error
        }
        if (static != null) return static
        val activeSniffer = snifferOverride ?: sniffer
            ?: throw (noStaticMedia ?: AnimeEngineException("kazumi_unsupported_media"))
        val media = activeSniffer.sniff(request.url, useLegacyParser)
        val selected = episode.variants.firstOrNull()
            ?: throw AnimeEngineException("kazumi_unsupported_media")
        return episode.copy(variants = listOf(selected.copy(
            mediaUrl = media.url, pageUrl = null, mediaType = media.mediaType,
        )))
    }

    private fun fetchPage(plan: KazumiPagePlan, observe: ((AnimeDiagDetail) -> Unit)?): KazumiSearchPage =
        if (observe != null && loadObservedPage != null) loadObservedPage.invoke(plan, observe) else loadPage(plan)

    fun snapshot(): JsonObject? = read()?.let {
        try {
            Json.parseToJsonElement(it).jsonObject
        } catch (_: IllegalArgumentException) {
            throw AnimeEngineException("kazumi_invalid_registry")
        }
    }

    suspend fun search(config: AnimeConfig?, query: String, registry: JsonObject?): AnimeResult {
        val reports = searchEvents(config, listOf(query), registry).toList().map { it.report }
        return AnimeResult(reports.flatMap { it.availableSources }, reports.flatMap { it.problems }, reports.flatMap { it.shows })
    }

    fun searchEvents(
        config: AnimeConfig?,
        names: List<String>,
        registry: JsonObject?,
        onlySource: String? = null,
        match: ((AnimeShow) -> Boolean)? = null,
    ): Flow<AnimeSourceResult> = channelFlow {
        if (names.isEmpty()) return@channelFlow
        if (config != null && (onlySource == null || onlySource == LEGACY_ID)) launch(searchDispatcher) {
            try {
                var result = AnimeResult(emptyList(), emptyList(), emptyList())
                for (query in names) {
                    ensureActive()
                    val report = engine.search(config, query)
                    result = report.copy(shows = matchShows(report.shows, match))
                    if (result.shows.isNotEmpty()) break
                }
                send(AnimeSourceResult(LEGACY_ID, result))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                send(AnimeSourceResult(LEGACY_ID, AnimeResult(emptyList(), listOf(AnimeSourceProblem("番剧源", "legacy_failed")), emptyList())))
            }
        }
        if (registry != null && onlySource != LEGACY_ID) {
            val plansByName = names.map { query -> query to engine.kazumiSearchPlans(registry, query).associateBy { it.id } }
            for ((id, firstPlan) in plansByName.first().second) {
                if (onlySource != null && id != onlySource) continue
                launch(searchDispatcher) {
                    try {
                        var result = AnimeResult(emptyList(), emptyList(), emptyList())
                        for ((query, plans) in plansByName) {
                            ensureActive()
                            val plan = plans[id] ?: continue
                            plan.error?.let { throw AnimeEngineException(it) }
                            val report = engine.kazumiConsumeSearch(registry, query, id, loadSearch(plan))
                            val shows = matchShows(report.shows, match).map { it.copy(playbackProblem = plan.playbackProblem) }
                            result = report.copy(shows = shows)
                            if (shows.isNotEmpty()) break
                        }
                        send(AnimeSourceResult(id, result))
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        send(AnimeSourceResult(id, AnimeResult(emptyList(), listOf(AnimeSourceProblem(firstPlan.name,
                            (error as? AnimeEngineException)?.code ?: "kazumi_search_response")), emptyList())))
                    }
                }
            }
        }
    }

    private fun matchShows(shows: List<AnimeShow>, match: ((AnimeShow) -> Boolean)?): List<AnimeShow> {
        if (match == null) return shows
        // More than one exact candidate from one provider is ambiguous. Do not attach a poster.
        return shows.filter(match).distinctBy { it.key }.groupBy { it.sourceNames }.values.mapNotNull { it.singleOrNull() }
    }

    fun summary(): KazumiSummary = engine.kazumiSummary(snapshot())

    fun preview(url: String): KazumiPreview {
        val registry = snapshot()
        val fetch = KazumiFetch(KazumiFetch.Action.Preview, url)
        val plan = engine.kazumiDownloadPlan(registry, fetch)
        return engine.kazumiConsumePreview(registry, fetch, plan, load(plan))
    }

    fun add(url: String): KazumiMutation = downloadMutation(KazumiFetch(KazumiFetch.Action.Add, url))
    fun install(url: String, item: KazumiItem): KazumiSummary =
        downloadMutation(KazumiFetch(KazumiFetch.Action.Install, url, item)).summary

    fun importRule(body: String): KazumiSummary = mutate { engine.kazumiImportRule(it, body) }.summary

    fun setEnabled(id: String, enabled: Boolean): KazumiSummary = mutate { engine.kazumiSetEnabled(it, id, enabled) }.summary
    fun remove(id: String): KazumiSummary = mutate { engine.kazumiRemove(it, id) }.summary

    private fun downloadMutation(fetch: KazumiFetch): KazumiMutation = mutate { registry ->
        val plan = engine.kazumiDownloadPlan(registry, fetch)
        engine.kazumiConsumeMutation(registry, fetch, plan, load(plan))
    }

    private fun mutate(action: (JsonObject?) -> KazumiMutation): KazumiMutation {
        val before = snapshot()
        val result = action(before)
        synchronized(registryWrites) {
            if (snapshot() != before) throw AnimeEngineException("kazumi_registry_changed")
            write(result.registry.toString())
        }
        return result
    }

    companion object {
        private val registryWrites = Any()
        private const val LEGACY_ID = "local-config"
        private val searchDispatcher = Dispatchers.IO.limitedParallelism(4)

        fun from(context: Context, engine: AnimeEngine = AnimeEngine()): KazumiStore {
            val prefs = context.getSharedPreferences("anime_engine", Context.MODE_PRIVATE)
            val downloader = KazumiRepositoryDownloader(kazumiVpnDetector(context))
            val sniffer = KazumiWebViewSniffer(context)
            return KazumiStore(engine, { prefs.getString("kazumi_registry", null) }, { registry ->
                if (!prefs.edit().putString("kazumi_registry", registry).commit()) {
                    throw AnimeEngineException("kazumi_storage_failed")
                }
            }, downloader::load, downloader::loadSearch, { downloader.loadPage(it) }, downloader::loadPage,
                sniffer = sniffer)
        }
    }
}
