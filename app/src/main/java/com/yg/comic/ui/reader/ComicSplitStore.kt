package com.yg.comic.ui.reader

import android.content.Context
import java.security.MessageDigest

internal fun comicSplitHash(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).toHexString(0, 16)

internal class ComicSplitStore(context: Context, private val book: String) {
    private val prefs = context.applicationContext.getSharedPreferences("comic_splits_v1", Context.MODE_PRIVATE)
    fun read() = ComicSplitCodec.decode(prefs.getString("layout:$book", null))
    fun write(settings: ComicSplitSettings) {
        prefs.edit().putString("layout:$book", ComicSplitCodec.encode(settings)).apply()
    }
    fun anchor() = ComicSplitCodec.decodeAnchor(prefs.getString("resume:$book", null))
    fun saveAnchor(anchor: ComicSplitAnchor?) {
        val key = "resume:$book"
        val value = anchor?.let(ComicSplitCodec::encodeAnchor)
        if (prefs.getString(key, null) == value) return
        prefs.edit().putString(key, value).apply()
    }
}
