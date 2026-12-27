package com.yg.desktop.music

import com.yg.desktop.model.LocalTrack
import java.io.File

object LocalMusicScanner {
    val audioExtensions = setOf("mp3", "flac", "wav", "m4a", "aac", "ogg", "opus")

    fun scanFolder(folder: File): List<LocalTrack> {
        if (!folder.isDirectory) return emptyList()
        return folder.walkTopDown()
            .onEnter { dir -> !dir.name.startsWith(".") && dir.name != "node_modules" }
            .filter { it.isFile && it.extension.lowercase() in audioExtensions }
            .take(3000)
            .map { file -> toTrack(file) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            .toList()
    }

    private fun toTrack(file: File): LocalTrack {
        val base = file.nameWithoutExtension.trim()
        val separators = listOf(" - ", " – ", " — ")
        val sep = separators.firstOrNull { base.contains(it) }
        val artist: String
        val title: String
        if (sep != null) {
            artist = base.substringBefore(sep).trim()
            title = base.substringAfter(sep).trim().ifBlank { base }
        } else {
            artist = ""
            title = base
        }
        return LocalTrack(
            path = file.absolutePath,
            title = title.ifBlank { file.name },
            artist = artist,
        )
    }
}