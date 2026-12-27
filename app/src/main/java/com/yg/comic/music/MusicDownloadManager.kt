package com.yg.comic.music

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.yg.comic.data.BookRepository
import com.yg.comic.data.MusicTrackEntity
import com.yg.comic.music.kugou.KugouAuthStore
import com.yg.comic.music.kugou.KugouConceptClient
import com.yg.comic.music.kugou.KugouSong
import com.yg.comic.music.kugou.KugouTrackCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

sealed interface MusicDownloadState {
    data class Downloading(val progress: Int) : MusicDownloadState
    data object Done : MusicDownloadState
    data class Failed(val message: String) : MusicDownloadState
}

/**
 * 在线歌曲下载管理：下载到应用私有目录 files/music_downloads/<hash>.<音频扩展名>，
 * 完成后写入本地音乐库（folderUri = download:music），资源库「音乐」标签离线可播。
 */
object MusicDownloadManager {
    const val FOLDER = "download:music"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _states = MutableStateFlow<Map<String, MusicDownloadState>>(emptyMap())
    val states: StateFlow<Map<String, MusicDownloadState>> = _states.asStateFlow()

    fun normalizeHash(hash: String): String =
        hash.trim().lowercase().filter { it.isLetterOrDigit() }

    private fun downloadDir(context: Context): File =
        File(context.applicationContext.filesDir, "music_downloads")

    private fun fileName(trackUri: String): String =
        runCatching { Uri.parse(trackUri).lastPathSegment }.getOrNull().orEmpty()

    private fun hashOfTrack(trackUri: String): String =
        normalizeHash(fileName(trackUri).substringBeforeLast('.', fileName(trackUri)))

    private fun findExistingFile(context: Context, hash: String): File? {
        val dir = downloadDir(context)
        return dir.listFiles()?.firstOrNull {
            it.isFile && it.length() > 0L && !it.name.endsWith(".part") && it.name.startsWith("$hash.")
        }
    }

    private fun deleteFilesFor(context: Context, hash: String) {
        val dir = runCatching { downloadDir(context).canonicalFile }.getOrNull() ?: return
        if (!dir.exists()) return
        dir.listFiles()?.forEach { f ->
            if (f.name.startsWith("$hash.") && runCatching { f.canonicalFile.parentFile == dir }.getOrDefault(false)) {
                runCatching { f.delete() }
            }
        }
    }

    fun isDownloaded(tracks: List<MusicTrackEntity>, hash: String): Boolean {
        val key = normalizeHash(hash)
        if (key.isBlank()) return false
        return tracks.any {
            it.folderUri == FOLDER && fileName(it.trackUri).startsWith("$key.")
        }
    }

    fun trackToSong(track: MusicTrackEntity): KugouSong? {
        val ref = KugouTrackCodec.decode(track.trackUri) ?: return null
        return KugouSong(
            hash = ref.hash,
            albumAudioId = ref.albumAudioId,
            mixSongId = ref.mixSongId,
            title = track.title,
            artist = track.artist,
            album = "",
            durationMs = if (ref.durationMs > 0L) ref.durationMs else track.durationMs,
            coverUrl = ref.coverUrl,
        )
    }

    fun downloadSong(context: Context, repo: BookRepository, song: KugouSong) {
        val hash = normalizeHash(song.hash)
        if (hash.isBlank()) return
        when (_states.value[hash]) {
            is MusicDownloadState.Downloading, MusicDownloadState.Done -> return
            else -> Unit
        }
        val appContext = context.applicationContext
        if (!KugouAuthStore.get(appContext).account.value.isLoggedIn) {
            toast(appContext, "请先到酷狗概念版扫码登录后再下载")
            return
        }
        _states.update { it + (hash to MusicDownloadState.Downloading(0)) }
        scope.launch {
            try {
                val snapshot = repo.musicTracksSnapshot()
                val existingFile = findExistingFile(appContext, hash)
                val existingUri = existingFile?.let { Uri.fromFile(it).toString() }
                if (existingFile != null && snapshot.any { it.folderUri == FOLDER && it.trackUri == existingUri }) {
                    _states.update { it + (hash to MusicDownloadState.Done) }
                    return@launch
                }
                var lastPct = -1
                val dest = KugouConceptClient.get(appContext)
                    .downloadSongToFile(song, downloadDir(appContext), hash) { pct ->
                        if (pct != lastPct) {
                            lastPct = pct
                            _states.update { it + (hash to MusicDownloadState.Downloading(pct)) }
                        }
                    }
                val uriText = Uri.fromFile(dest).toString()
                val fresh = repo.musicTracksSnapshot()
                fresh.filter {
                    it.folderUri == FOLDER && hashOfTrack(it.trackUri) == hash && it.trackUri != uriText
                }.forEach { repo.deleteMusicTrack(it.id) }
                val alreadyInDb = fresh.any { it.folderUri == FOLDER && it.trackUri == uriText }
                if (!alreadyInDb) {
                    val nextIndex = (fresh.maxOfOrNull { it.sortIndex } ?: -1) + 1
                    repo.addMusicTracks(
                        listOf(
                            MusicTrackEntity(
                                folderUri = FOLDER,
                                trackUri = uriText,
                                title = song.title,
                                artist = song.artist,
                                durationMs = song.durationMs,
                                sortIndex = nextIndex,
                            )
                        )
                    )
                }
                _states.update { it + (hash to MusicDownloadState.Done) }
                toast(appContext, "已下载：${song.title}，可在资源库「音乐」离线播放")
            } catch (e: Throwable) {
                Log.w("MusicDownload", "download failed: ${song.title}", e)
                runCatching { deleteFilesFor(appContext, hash) }
                val message = e.message?.takeIf { m -> m.isNotBlank() } ?: "下载失败"
                _states.update { it + (hash to MusicDownloadState.Failed(message)) }
                toast(appContext, "下载失败：$message")
            }
        }
    }

    private fun toast(context: Context, message: String) {
        runCatching {
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun downloadTrack(context: Context, repo: BookRepository, track: MusicTrackEntity) {
        val song = trackToSong(track) ?: return
        downloadSong(context, repo, song)
    }

    /** 删除资源库中的单曲时，如果是应用下载的音频，同时删本地文件并清掉下载状态。 */
    fun deleteDownloadedFile(context: Context, track: MusicTrackEntity) {
        if (track.folderUri != FOLDER) return
        val hash = hashOfTrack(track.trackUri)
        if (hash.isNotBlank()) {
            runCatching { deleteFilesFor(context, hash) }
            _states.update { it - hash }
        }
    }
}