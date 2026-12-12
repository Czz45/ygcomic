package com.yg.comic.music

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.yg.comic.data.MusicTrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 递归扫描用户选定的歌曲文件夹（SAF tree URI），产出 MusicTrackEntity 列表。
 * 支持 mp3/flac/m4a/aac/wav/ogg/opus。用 MediaMetadataRetriever 读标题/艺人/时长。
 */
object MusicScanner {

    private val AUDIO_EXTS = setOf(
        "mp3", "flac", "m4a", "aac", "wav", "ogg", "opus", "wma", "ape", "dsf",
    )

    private fun isAudio(name: String?): Boolean {
        val n = name ?: return false
        val dot = n.lastIndexOf('.')
        if (dot < 0) return false
        return n.substring(dot + 1).lowercase() in AUDIO_EXTS
    }

    /**
     * 扫描 treeUri 下的全部音频，递归子文件夹。
     * @param startIndex 该批次 sortIndex 起点（多个文件夹累加时保持全局有序）。
     */
    suspend fun scan(
        context: Context,
        treeUri: Uri,
        startIndex: Int = 0,
    ): List<MusicTrackEntity> = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return@withContext emptyList()
        val folderKey = treeUri.toString()
        val out = ArrayList<MusicTrackEntity>()
        val queue = ArrayDeque<DocumentFile>()
        queue.add(root)
        val retriever = MediaMetadataRetriever()
        try {
            while (queue.isNotEmpty()) {
                val dir = queue.removeFirst()
                val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
                for (f in children) {
                    if (f.isDirectory) {
                        queue.add(f)
                    } else if (f.isFile && isAudio(f.name)) {
                        val uri = f.uri
                        var title = f.name ?: "未知曲目"
                        var artist = ""
                        var duration = 0L
                        runCatching {
                            retriever.setDataSource(context, uri)
                            val t = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                            val a = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                            val d = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            if (!t.isNullOrBlank()) title = t
                            if (!a.isNullOrBlank()) artist = a
                            if (!d.isNullOrBlank()) duration = d.toLongOrNull() ?: 0L
                        }
                        out.add(
                            MusicTrackEntity(
                                folderUri = folderKey,
                                trackUri = uri.toString(),
                                title = title,
                                artist = artist,
                                durationMs = duration,
                                sortIndex = 0, // 稍后统一编号
                            )
                        )
                    }
                }
            }
        } finally {
            runCatching { retriever.release() }
        }
        // 按标题自然排序后统一编 sortIndex
        out.sortWith(compareBy({ it.title.lowercase() }))
        out.mapIndexed { i, e -> e.copy(sortIndex = startIndex + i) }
    }
}
