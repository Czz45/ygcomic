package com.yg.comic.music.kugou

import android.net.Uri
import com.yg.comic.data.MusicTrackEntity

data class KugouTrackRef(
    val hash: String,
    val albumAudioId: Long,
    val mixSongId: Long,
    val durationMs: Long,
    val coverUrl: String,
)

/** 在线歌曲在 MusicTrackEntity.trackUri 中的轻量编码；真正播放地址在开播时现取。 */
object KugouTrackCodec {
    const val FOLDER = "kugou:online"
    private const val SCHEME = "kugou"
    private const val AUTHORITY = "song"

    fun isKugouFolder(folderUri: String?): Boolean = folderUri?.startsWith("kugou:") == true

    fun isKugouUri(trackUri: String?): Boolean = trackUri?.startsWith("$SCHEME://$AUTHORITY") == true

    fun encode(song: KugouSong): String = Uri.Builder()
        .scheme(SCHEME)
        .authority(AUTHORITY)
        .appendQueryParameter("hash", song.hash)
        .appendQueryParameter("aaid", song.albumAudioId.toString())
        .appendQueryParameter("mix", song.mixSongId.toString())
        .appendQueryParameter("dur", song.durationMs.toString())
        .appendQueryParameter("cover", song.coverUrl)
        .build()
        .toString()

    fun decode(trackUri: String): KugouTrackRef? {
        if (!isKugouUri(trackUri)) return null
        return runCatching {
            val uri = Uri.parse(trackUri)
            val hash = uri.getQueryParameter("hash").orEmpty()
            if (hash.isBlank()) return null
            KugouTrackRef(
                hash = hash,
                albumAudioId = uri.getQueryParameter("aaid")?.toLongOrNull() ?: 0L,
                mixSongId = uri.getQueryParameter("mix")?.toLongOrNull() ?: 0L,
                durationMs = uri.getQueryParameter("dur")?.toLongOrNull() ?: 0L,
                coverUrl = uri.getQueryParameter("cover").orEmpty(),
            )
        }.getOrNull()
    }
}

/** 把酷狗搜索结果转成统一的播放队列条目；在线歌曲统一用负数 id，避免和本地歌曲主键冲突。 */
fun KugouSong.toMusicTrackEntity(id: Long = -(trackHashCode()), sortIndex: Int = 0): MusicTrackEntity =
    MusicTrackEntity(
        id = id,
        folderUri = KugouTrackCodec.FOLDER,
        trackUri = KugouTrackCodec.encode(this),
        title = title,
        artist = artist,
        durationMs = durationMs,
        sortIndex = sortIndex,
        coverArt = coverUrl.takeIf { it.isNotBlank() },
    )

private fun KugouSong.trackHashCode(): Long =
    (hash.hashCode().toLong() and 0x7fffffffL).coerceAtLeast(1L)