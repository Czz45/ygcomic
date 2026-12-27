package com.yg.desktop.data

import com.yg.desktop.model.LibraryData
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object AppPaths {
    val dataDir: File by lazy {
        File(System.getProperty("user.home"), ".ygcomic-desktop").apply { mkdirs() }
    }

    val libraryFile: File get() = File(dataDir, "library.json")
}

object LibraryStore {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun load(): LibraryData {
        val file = AppPaths.libraryFile
        if (!file.isFile) return LibraryData()
        return runCatching {
            json.decodeFromString(LibraryData.serializer(), file.readText(Charsets.UTF_8))
        }.getOrElse { LibraryData() }
    }

    fun save(data: LibraryData) {
        runCatching {
            AppPaths.dataDir.mkdirs()
            val target = AppPaths.libraryFile
            val tmp = File(AppPaths.dataDir, "library.json.tmp")
            tmp.writeText(json.encodeToString(LibraryData.serializer(), data), Charsets.UTF_8)
            runCatching {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.onFailure {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}