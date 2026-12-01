package com.yg.comic.anime

import android.content.Context
import androidx.annotation.MainThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 书架条目：307 起除了"有没有收藏"，还记住**看到哪一集、用哪条播放源、看到第几秒**，
 * 从书架点开直接回到那一集那个源续播。旧数据没有这些字段，靠默认值兼容。
 */
@Serializable
internal data class AnimeShelfEntry(
    val key: String,
    val title: String,
    val season: Int,
    /** 315：封面 URL（AniCh/bgm 的 cover）。旧数据没有，默认 null，打开时按需回查补上。 */
    val cover: String? = null,
    /** 上次播放的集 key（AniCh/Kazumi 各自的集标识），没播过为 null。 */
    val episodeKey: String? = null,
    /** 集号，用于在集列表变了（key 对不上）时按集号兜底找回。 */
    val episodeNumber: Int = 0,
    /** 上次实际播出用的线路 id（AniCh=anich:{集}:{线路序号}，Kazumi=规则给的 sourceId）。 */
    val sourceId: String? = null,
    /** 上次播放进度（毫秒）。 */
    val positionMs: Long = 0L,
    /** 最后更新时间，便于以后做"最近观看"排序。 */
    val updatedAt: Long = 0L,
)

@MainThread
internal class AnimeShelfStore(read: () -> String?, private val write: (String) -> Unit) {
    private val saved = MutableStateFlow(
        read()?.let { runCatching { Json.decodeFromString<List<AnimeShelfEntry>>(it) }.getOrNull() }
            .orEmpty().distinctBy { it.key },
    )
    val entries = saved.asStateFlow()

    fun setSaved(show: AnimeShow, cover: String? = null, value: Boolean) {
        val old = saved.value
        val next = if (value) {
            // 已在书架：保留原有进度，不因重复点收藏清零；但把新拿到的封面补进去。
            val index = old.indexOfFirst { it.key == show.key }
            if (index >= 0) {
                if (cover.isNullOrBlank() || old[index].cover == cover) return
                update(old.toMutableList().also { it[index] = it[index].copy(cover = cover) })
                return
            }
            old + AnimeShelfEntry(show.key, show.title, show.season, cover = cover)
        } else {
            old.filterNot { it.key == show.key }
        }
        update(next)
    }

    /** 315：老数据没有封面，打开时按拿到的封面回查补上（只补空，不覆盖已有的）。 */
    fun setCover(key: String, cover: String?) {
        if (cover.isNullOrBlank()) return
        val old = saved.value
        val index = old.indexOfFirst { it.key == key }
        if (index < 0) return
        if (old[index].cover == cover) return
        update(old.toMutableList().also { it[index] = it[index].copy(cover = old[index].cover ?: cover) })
    }

    fun remove(key: String) = update(saved.value.filterNot { it.key == key })

    /** 318：书架长按「清除观看记录」——保留收藏，只把进度/源/更新时间清空。 */
    fun clearProgress(key: String) {
        val old = saved.value
        val index = old.indexOfFirst { it.key == key }
        if (index < 0) return
        val current = old[index]
        val next = current.copy(episodeKey = null, episodeNumber = 0, sourceId = null, positionMs = 0L, updatedAt = 0L)
        if (next == current) return
        update(old.toMutableList().also { it[index] = next })
    }

    fun find(key: String): AnimeShelfEntry? = saved.value.firstOrNull { it.key == key }

    /** 316：从书架打开时刷新「最近」时间，供书架按最近排序（不改变进度/线路）。 */
    fun touchOpened(key: String) {
        val old = saved.value
        val index = old.indexOfFirst { it.key == key }
        if (index < 0) return
        val current = old[index]
        val next = current.copy(updatedAt = System.currentTimeMillis())
        if (next == current) return
        update(old.toMutableList().also { it[index] = next })
    }

    /**
     * 记下"看到哪一集、哪个源、第几秒"。只在**已收藏**时写入，没加书架不产生记录。
     * 换源/换线路后由播放器继续回调，所以这里永远是"最后一次真正播出的源"。
     */
    fun remember(key: String, episodeKey: String, episodeNumber: Int, sourceId: String?, positionMs: Long) {
        val old = saved.value
        val index = old.indexOfFirst { it.key == key }
        if (index < 0) return
        val current = old[index]
        val next = current.copy(
            episodeKey = episodeKey,
            episodeNumber = episodeNumber,
            sourceId = sourceId,
            positionMs = positionMs.coerceAtLeast(0L),
            updatedAt = System.currentTimeMillis(),
        )
        if (next == current) return
        update(old.toMutableList().also { it[index] = next })
    }

    private fun update(next: List<AnimeShelfEntry>) {
        if (next == saved.value) return
        write(Json.encodeToString(next))
        saved.value = next
    }

    companion object {
        // 播放器（VM）和书架 UI 必须用同一个实例，否则一方写入另一方看不到。
        private var instance: AnimeShelfStore? = null

        fun from(context: Context): AnimeShelfStore {
            instance?.let { return it }
            val prefs = context.getSharedPreferences("anime_engine", Context.MODE_PRIVATE)
            return AnimeShelfStore(
                read = { prefs.getString("shelf", null) },
                write = { prefs.edit().putString("shelf", it).apply() },
            ).also { instance = it }
        }

        /** 测试用：清掉进程内单例（真机不会调）。 */
        internal fun resetForTest() {
            instance = null
        }
    }
}
