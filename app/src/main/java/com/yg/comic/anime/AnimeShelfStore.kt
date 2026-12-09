package com.yg.comic.anime

import android.content.Context
import androidx.annotation.MainThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class AnimeShelfEntry(val key: String, val title: String, val season: Int)

@MainThread
internal class AnimeShelfStore(read: () -> String?, private val write: (String) -> Unit) {
    private val saved = MutableStateFlow(
        read()?.let { runCatching { Json.decodeFromString<List<AnimeShelfEntry>>(it) }.getOrNull() }
            .orEmpty().distinctBy { it.key },
    )
    val entries = saved.asStateFlow()

    fun setSaved(show: AnimeShow, value: Boolean) {
        val old = saved.value
        val next = if (value) {
            if (old.any { it.key == show.key }) return
            old + AnimeShelfEntry(show.key, show.title, show.season)
        } else {
            old.filterNot { it.key == show.key }
        }
        update(next)
    }

    fun remove(key: String) = update(saved.value.filterNot { it.key == key })

    private fun update(next: List<AnimeShelfEntry>) {
        if (next == saved.value) return
        write(Json.encodeToString(next))
        saved.value = next
    }

    companion object {
        fun from(context: Context): AnimeShelfStore {
            val prefs = context.getSharedPreferences("anime_engine", Context.MODE_PRIVATE)
            return AnimeShelfStore(
                read = { prefs.getString("shelf", null) },
                write = { prefs.edit().putString("shelf", it).apply() },
            )
        }
    }
}
