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

    private val backfillAttempted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val coverExts = setOf("jpg", "jpeg", "png", "webp")

    fun normalizeHash(hash: String): String =
        hash.trim().lowercase().filter { it.isLetterOrDigit() }

    private fun downloadDir(context: Context): File =
        File(context.applicationContext.filesDir, "music_downloads")

    private fun fileName(trackUri: String): String =
        runCatching { Uri.parse(trackUri).lastPathSegment }.getOrNull().orEmpty()

    private fun hashOfTrack(trackUri: String): String {
        val name = fileName(trackUri)
        return normalizeHash(name.substringBeforeLast('.', name))
    }

    /** 下载音频的本地文件；只有 file:// 的下载曲目才有同目录封面/歌词侧车文件。 */
    private fun audioFileOf(trackUri: String): File? {
        val u = runCatching { Uri.parse(trackUri) }.getOrNull() ?: return null
        if (u.scheme != "file") return null
        return u.path?.takeIf { it.isNotBlank() }?.let(::File)
    }

    private fun baseNameOf(trackUri: String): String =
        audioFileOf(trackUri)?.nameWithoutExtension?.takeIf { it.isNotBlank() }
            ?: fileName(trackUri).substringBeforeLast('.', fileName(trackUri))

    /** 本地封面侧车文件：与音频同目录的 `<hash>.jpg|jpeg|png|webp`。 */
    fun sidecarCoverFile(trackUri: String): File? {
        val audio = audioFileOf(trackUri) ?: return null
        val dir = audio.parentFile ?: return null
        val base = audio.nameWithoutExtension
        if (base.isBlank() || !dir.isDirectory) return null
        return dir.listFiles()
            ?.filter { f -> f.isFile && f.length() > 0L && f.extension.lowercase() in coverExts && f.nameWithoutExtension == base }
            ?.sortedBy { f -> coverExts.indexOf(f.extension.lowercase()) }
            ?.firstOrNull()
    }

    /** 本地歌词侧车文件：与音频同目录的 `<hash>.lrc`。 */
    fun sidecarLyricFile(trackUri: String): File? {
        val audio = audioFileOf(trackUri) ?: return null
        val dir = audio.parentFile ?: return null
        val base = audio.nameWithoutExtension
        if (base.isBlank()) return null
        return File(dir, "$base.lrc").takeIf { it.isFile && it.length() > 0L }
    }

    fun sidecarCoverUri(trackUri: String): String? =
        sidecarCoverFile(trackUri)?.let { Uri.fromFile(it).toString() }

    /** 曲目封面模型：内存里的封面优先，下载到本地的曲目回退到同目录封面文件。 */
    fun coverModel(track: MusicTrackEntity): String? {
        track.coverArt?.takeIf { it.isNotBlank() }?.let { return it }
        if (track.folderUri == FOLDER) sidecarCoverUri(track.trackUri)?.let { return it }
        return null
    }

    private suspend fun fetchLyricToFile(
        client: KugouConceptClient,
        song: KugouSong,
        dir: File,
        base: String,
    ): Boolean {
        if (base.isBlank()) return false
        val text = runCatching { client.lyricText(song) }.getOrNull()?.trim().orEmpty()
        if (text.isBlank()) return File(dir, "$base.lrc").let { it.isFile && it.length() > 0L }
        return runCatching {
            if (!dir.exists()) dir.mkdirs()
            File(dir, "$base.lrc").writeText(text, Charsets.UTF_8)
            true
        }.getOrDefault(false)
    }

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
                val dir = downloadDir(appContext)
                val client = KugouConceptClient.get(appContext)
                val dest = client
                    .downloadSongToFile(song, dir, hash) { pct ->
                        if (pct != lastPct) {
                            lastPct = pct
                            _states.update { it + (hash to MusicDownloadState.Downloading(pct)) }
                        }
                    }
                // 音频落盘后顺手补封面和歌词；单个失败不影响音频可用。
                val base = dest.nameWithoutExtension
                val lyricOk = fetchLyricToFile(client, song, dir, base)
                val coverOk = runCatching { client.downloadCoverToFile(song, dir, base) != null }.getOrDefault(false)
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
                } else {
                    repo.refreshMusicTracks()
                }
                _states.update { it + (hash to MusicDownloadState.Done) }
                val savedParts = buildList {
                    if (coverOk) add("封面")
                    if (lyricOk) add("歌词")
                }
                val detail = if (savedParts.isNotEmpty()) "（已保存${savedParts.joinToString("、")}）" else "（封面/歌词暂未取到）"
                toast(appContext, "已下载：${song.title}$detail，可在资源库「音乐」离线播放")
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

    /**
     * 旧版下载曲目只存了音频；进入本地音乐列表时对缺封面/歌词的已下载曲目补拉一次。
     * 按文件 hash 匹配酷狗搜索结果，匹配不到就跳过，绝不拿同名歌曲硬套。
     */
    fun backfillMissing(context: Context, repo: BookRepository, tracks: List<MusicTrackEntity>) {
        val appContext = context.applicationContext
        val todo = tracks.filter { t ->
            t.folderUri == FOLDER &&
                hashOfTrack(t.trackUri).isNotBlank() &&
                (sidecarCoverFile(t.trackUri) == null || sidecarLyricFile(t.trackUri) == null)
        }.filter { backfillAttempted.add(hashOfTrack(it.trackUri)) }
        if (todo.isEmpty()) return
        scope.launch {
            val client = KugouConceptClient.get(appContext)
            val dir = downloadDir(appContext)
            var changed = false
            for (track in todo) {
                try {
                    val hash = hashOfTrack(track.trackUri)
                    val base = baseNameOf(track.trackUri)
                    if (base.isBlank()) continue
                    val keyword = listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" ")
                    if (keyword.isBlank()) continue
                    val found = runCatching { client.search(keyword, page = 1, pageSize = 10).songs }.getOrNull().orEmpty()
                    val song = found.firstOrNull { normalizeHash(it.hash) == hash } ?: continue
                    val full = song.copy(
                        title = track.title.ifBlank { song.title },
                        artist = track.artist.ifBlank { song.artist },
                        durationMs = if (song.durationMs > 0L) song.durationMs else track.durationMs,
                    )
                    if (sidecarCoverFile(track.trackUri) == null &&
                        runCatching { client.downloadCoverToFile(full, dir, base) != null }.getOrDefault(false)
                    ) changed = true
                    if (sidecarLyricFile(track.trackUri) == null && fetchLyricToFile(client, full, dir, base)) {
                        changed = true
                    }
                } catch (_: Throwable) {
                    // 单曲补拉失败不影响其他曲目与播放
                }
            }
            if (changed) runCatching { repo.refreshMusicTracks() }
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