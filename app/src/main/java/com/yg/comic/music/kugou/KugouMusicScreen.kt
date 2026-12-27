package com.yg.comic.music.kugou

import android.graphics.BitmapFactory
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yg.comic.YGComicApp
import com.yg.comic.data.MusicTrackEntity
import com.yg.comic.music.MusicController
import com.yg.comic.music.MusicDownloadButton
import com.yg.comic.music.MusicDownloadManager
import com.yg.comic.music.MusicDownloadState
import com.yg.comic.music.fmtDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 酷狗概念版在线曲库 + 每日自动领取 VIP。
 *
 * 曲库搜索与评论无需登录；播放取流（概念版免费听 / VIP priv_url / v5 兜底）与领取奖励需要扫码登录。
 */
@Composable
fun KugouMusicScreen(
    bottomClearance: Dp,
    onBack: () -> Unit,
    onOpenLyrics: () -> Unit = {},
) {
    val context = LocalContext.current
    val controller = remember { MusicController.get(context) }
    val state by controller.state.collectAsStateWithLifecycle()
    val repo = remember { (context.applicationContext as YGComicApp).repo }
    val localTracks by repo.musicTracks.collectAsStateWithLifecycle(initialValue = emptyList())
    val downloadStates by MusicDownloadManager.states.collectAsStateWithLifecycle()
    val store = remember { KugouAuthStore.get(context) }
    val account by store.account.collectAsStateWithLifecycle()
    val rawCheckin by store.checkin.collectAsStateWithLifecycle()
    val checkin = if (rawCheckin.date == KugouAuthStore.today()) rawCheckin else KugouCheckinState(date = KugouAuthStore.today())
    val checkingFresh = checkin.running && System.currentTimeMillis() - checkin.updatedAt < 6 * 60_000L
    val client = remember { KugouConceptClient.get(context) }
    val scope = rememberCoroutineScope()

    BackHandler(onBack = onBack)

    // 老版本扫码登录未带 vip_token：进入页面时补刷一次登录态（成功则写入 vip_token/t1）。
    var refreshTriedFor by remember { mutableStateOf("") }
    LaunchedEffect(account.isLoggedIn, account.userId, account.token, account.vipToken) {
        val key = "${account.userId}:${account.token}"
        if (account.isLoggedIn && account.vipToken.isBlank() && refreshTriedFor != key) {
            refreshTriedFor = key
            runCatching { client.refreshLogin() }
        }
    }

    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<KugouSong>>(emptyList()) }
    var total by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(1) }
    var searched by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var searchMsg by remember { mutableStateOf<String?>(null) }

    var showLogin by remember { mutableStateOf(false) }
    var qrTicket by remember { mutableStateOf<KugouQrTicket?>(null) }
    var qrMsg by remember { mutableStateOf("") }
    var qrBusy by remember { mutableStateOf(false) }
    var showLogoutConfirm by remember { mutableStateOf(false) }

    val startQrLogin: () -> Unit = {
        scope.launch {
            qrBusy = true
            qrTicket = null
            qrMsg = "正在获取登录二维码…"
            showLogin = true
            runCatching { client.createQr() }
                .onSuccess { ticket ->
                    qrTicket = ticket
                    qrMsg = "请用酷狗概念版 App 扫一扫"
                    qrBusy = false
                }
                .onFailure { e ->
                    qrMsg = "获取二维码失败：${e.message ?: "网络异常"}"
                    qrBusy = false
                }
        }
    }

    // 二维码轮询：等待 → 已扫码 → 确认；过期后由用户点「刷新二维码」。
    LaunchedEffect(showLogin, qrTicket?.key) {
        if (!showLogin) return@LaunchedEffect
        val key = qrTicket?.key ?: return@LaunchedEffect
        while (showLogin) {
            delay(2000)
            val poll = runCatching { client.pollQr(key) }.getOrNull() ?: continue
            when (poll.status) {
                KugouQrStatus.EXPIRED -> {
                    qrMsg = "二维码已过期，请点「刷新二维码」"
                    break
                }
                KugouQrStatus.WAITING -> {
                    if (qrMsg.startsWith("已扫码")) qrMsg = "请用酷狗概念版 App 扫一扫"
                }
                KugouQrStatus.SCANNED -> qrMsg = "已扫码，请在酷狗概念版里确认登录"
                KugouQrStatus.CONFIRMED -> {
                    if (poll.token.isNotBlank() && poll.userId.isNotBlank()) {
                        store.saveLogin(
                            token = poll.token,
                            userId = poll.userId,
                            vipToken = poll.vipToken,
                            vipType = poll.vipType,
                            nickname = poll.nickname,
                            t1 = poll.t1,
                        )
                        client.clearSessionCache()
                        qrMsg = "登录成功"
                        showLogin = false
                        qrTicket = null
                        qrBusy = false
                        KugouCheckinScheduler.ensureScheduled(context)
                        scope.launch {
                            if (poll.vipToken.isBlank()) {
                                runCatching { client.refreshLogin(force = true) }
                            }
                            runCatching { client.vipDetail() }.getOrNull()?.let { info ->
                                if (info.expiry.isNotBlank()) store.updateVip(info.expiry)
                            }
                        }
                    } else {
                        qrMsg = "登录返回缺少凭证，请刷新二维码重试"
                    }
                    break
                }
                KugouQrStatus.UNKNOWN -> Unit
            }
        }
    }

    fun submitSearch(loadMore: Boolean = false) {
        val kw = query.trim()
        if (kw.isEmpty() || searching || loadingMore) return
        val nextPage = if (loadMore) page + 1 else 1
        if (loadMore) {
            loadingMore = true
        } else {
            searching = true
            searched = true
            searchMsg = null
            results = emptyList()
            total = 0
            page = 1
        }
        scope.launch {
            runCatching { client.search(kw, nextPage, 30) }
                .onSuccess { res ->
                    if (loadMore) {
                        results = results + res.songs
                        loadingMore = false
                    } else {
                        results = res.songs
                        searching = false
                    }
                    total = res.total
                    page = nextPage
                    if (!loadMore && res.songs.isEmpty()) searchMsg = "没有找到匹配歌曲"
                }
                .onFailure { e ->
                    if (loadMore) loadingMore = false else searching = false
                    searchMsg = "搜索失败：${e.message ?: "网络异常"}"
                }
        }
    }

    fun playSong(index: Int) {
        val list = results
        if (index !in list.indices) return
        val tracks = list.mapIndexed { i, song ->
            MusicTrackEntity(
                id = -(i + 1).toLong(),
                folderUri = KugouTrackCodec.FOLDER,
                trackUri = KugouTrackCodec.encode(song),
                title = song.title,
                artist = song.artist,
                durationMs = song.durationMs,
                sortIndex = i,
                coverArt = song.coverUrl.takeIf { it.isNotBlank() },
            )
        }
        controller.playQueue(context, tracks, index)
    }

    val currentTrack = state.current
    val currentOnline = currentTrack?.let { KugouTrackCodec.isKugouFolder(it.folderUri) } == true
    val refreshVip: () -> Unit = {
        scope.launch {
            if (store.account.value.vipToken.isBlank()) {
                runCatching { client.refreshLogin(force = true) }
            }
            runCatching { client.vipDetail() }
                .onSuccess { info ->
                    val expiry = info?.expiry.orEmpty()
                    if (expiry.isNotBlank()) store.updateVip(expiry)
                    Toast.makeText(
                        context,
                        if (expiry.isNotBlank()) "VIP 到期：$expiry" else "已刷新 VIP 状态",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                .onFailure { e ->
                    Toast.makeText(context, "刷新失败：${e.message ?: "网络异常"}", Toast.LENGTH_SHORT).show()
                }
        }
    }

    Scaffold(containerColor = Color.Transparent) { _ ->
        Column(Modifier.fillMaxSize()) {
            SmallTopAppBar(
                title = "酷狗概念版",
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (state.hasTrack && !state.isAudiobook) {
                        IconButton(onClick = onOpenLyrics) {
                            Icon(Icons.Filled.Lyrics, contentDescription = "歌词页")
                        }
                    }
                },
            )

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = 4.dp,
                    bottom = bottomClearance + if (state.hasTrack) 68.dp else 12.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    KugouAccountCard(
                        account = account,
                        checkin = checkin,
                        running = checkingFresh,
                        onLogin = startQrLogin,
                        onLogout = { showLogoutConfirm = true },
                        onClaim = { KugouCheckinScheduler.runNow(context) },
                        onRefreshVip = refreshVip,
                    )
                }

                item {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextField(
                            value = query,
                            onValueChange = { query = it.take(80) },
                            label = "搜索歌曲 / 歌手",
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { submitSearch(false) }),
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = { submitSearch(false) },
                            enabled = query.isNotBlank() && !searching && !loadingMore,
                        ) { Text("搜索") }
                    }
                }

                if (currentOnline) {
                    item {
                        KugouNowPlayingCard(
                            track = currentTrack,
                            playing = state.playing,
                            loading = state.loading,
                            error = state.error,
                            onRetry = { controller.toggle(context) },
                            onOpenLyrics = onOpenLyrics,
                        )
                    }
                }

                searchMsg?.let { msg ->
                    item {
                        Text(
                            msg,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        )
                    }
                }

                if (searching) {
                    item {
                        Box(Modifier.fillMaxWidth().height(80.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                }

                if (results.isNotEmpty()) {
                    item {
                        Text(
                            "共 $total 首 · 点击即播 · 账号：${account.displayName}",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 18.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                itemsIndexed(results) { index, song ->
                    val encoded = KugouTrackCodec.encode(song)
                    val isCurrent = currentTrack?.trackUri == encoded
                    val hash = MusicDownloadManager.normalizeHash(song.hash)
                    KugouSongRow(
                        song = song,
                        index = index,
                        isCurrent = isCurrent,
                        playing = isCurrent && state.playing,
                        downloaded = MusicDownloadManager.isDownloaded(localTracks, hash),
                        downloadState = downloadStates[hash],
                        onDownload = { MusicDownloadManager.downloadSong(context, repo, song) },
                        onClick = {
                            if (isCurrent) controller.toggle(context) else playSong(index)
                        },
                    )
                }

                if (loadingMore) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                } else if (results.isNotEmpty() && results.size < total) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(4.dp), contentAlignment = Alignment.Center) {
                            TextButton(text = "加载更多", onClick = { submitSearch(true) }, enabled = !searching)
                        }
                    }
                }
            }
        }
    }

    // 扫码登录弹窗
    val qrBitmap = remember(qrTicket?.imageDataUrl) {
        qrTicket?.imageDataUrl?.let { dataUrl ->
            val b64 = dataUrl.substringAfter("base64,", "")
            if (b64.isBlank()) {
                null
            } else {
                runCatching {
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }.getOrNull()
            }
        }
    }
    OverlayDialog(
        show = showLogin,
        title = "扫码登录酷狗概念版",
        summary = qrMsg,
        onDismissRequest = {
            if (!qrBusy) {
                showLogin = false
                qrTicket = null
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (qrBitmap != null) {
                Box(
                    Modifier
                        .size(248.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White)
                        .padding(12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = qrBitmap,
                        contentDescription = "酷狗概念版登录二维码",
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else if (qrBusy) {
                Box(Modifier.size(160.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            Text(
                "打开酷狗概念版 App → 右上角「+」→ 扫一扫\n登录凭证只保存在本机",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(
                    text = "刷新二维码",
                    onClick = { if (!qrBusy) startQrLogin() },
                    enabled = !qrBusy,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "关闭",
                    onClick = { showLogin = false; qrTicket = null },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    OverlayDialog(
        show = showLogoutConfirm,
        title = "退出酷狗概念版",
        summary = "退出后不会自动领取每日 VIP，本地歌曲不受影响。当前在线播放会停止。",
        onDismissRequest = { showLogoutConfirm = false },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(text = "取消", onClick = { showLogoutConfirm = false }, modifier = Modifier.weight(1f))
            TextButton(
                text = "退出",
                onClick = {
                    store.logout()
                    client.clearSessionCache()
                    KugouCheckinScheduler.cancelAll(context)
                    if (currentOnline) controller.stop()
                    showLogoutConfirm = false
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun KugouAccountCard(
    account: KugouAccount,
    checkin: KugouCheckinState,
    running: Boolean,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onClaim: () -> Unit,
    onRefreshVip: () -> Unit,
) {
    val variant = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val primary = MiuixTheme.colorScheme.primary
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Person, contentDescription = null, tint = primary, modifier = Modifier.size(30.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(account.displayName, style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.SemiBold)
                    Text(
                        when {
                            !account.isLoggedIn -> "未登录 · 登录后取流播放并每日领 VIP"
                            account.hasVipToken -> "已登录 · 概念版 VIP 凭证已就绪"
                            else -> "已登录 · 128K 免费听已启用（每日仍可领 VIP）"
                        },
                        style = MiuixTheme.textStyles.footnote1,
                        color = variant,
                    )
                }
                if (account.isLoggedIn) {
                    TextButton(text = "退出", onClick = onLogout)
                } else {
                    Button(onClick = onLogin) { Text("扫码登录") }
                }
            }

            if (account.isLoggedIn) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(variant.copy(alpha = 0.15f)),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Star, contentDescription = null, tint = primary, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("每日免费 VIP 领取", style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.SemiBold)
                        Text(
                            when {
                                running -> "领取中：${checkin.message.ifBlank { "正在处理…" }}"
                                checkin.finished -> "今日已完成：${checkin.message.ifBlank { "奖励已领取" }}"
                                checkin.message.isNotBlank() -> checkin.message
                                else -> "每天 00:10 自动领取；也可立即领取"
                            },
                            style = MiuixTheme.textStyles.footnote1,
                            color = variant,
                        )
                    }
                    if (running) {
                        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        Button(
                            onClick = onClaim,
                            enabled = !checkin.finished,
                        ) {
                            Text(
                                when {
                                    checkin.finished -> "今日已领"
                                    checkin.claimedCount > 0 || checkin.listenDone -> "继续领取"
                                    else -> "立即领取"
                                },
                            )
                        }
                    }
                }
                Text(
                    "听歌奖励：${if (checkin.listenDone) "已领" else "未领"} · 广告奖励：${checkin.claimedCount}/${checkin.targetCount}",
                    style = MiuixTheme.textStyles.footnote1,
                    color = variant,
                )
                val expiry = account.vipExpiry.ifBlank { checkin.vipExpiry }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (expiry.isNotBlank()) "VIP 到期：$expiry" else "VIP 到期时间：暂未获取",
                        style = MiuixTheme.textStyles.footnote1,
                        color = variant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(text = "刷新 VIP", onClick = onRefreshVip, enabled = !running)
                }
                Text(
                    "自动领取已开启：每日 00:10 后上报听歌 + 最多 8 次广告播放（每次间隔 30 秒）",
                    style = MiuixTheme.textStyles.footnote1,
                    color = variant,
                )
            }
        }
    }
}

@Composable
private fun KugouNowPlayingCard(
    track: MusicTrackEntity?,
    playing: Boolean,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onOpenLyrics: () -> Unit,
) {
    val variant = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        onClick = { if (error == null) onOpenLyrics() },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    track?.title.orEmpty(),
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        loading -> "正在获取酷狗播放地址…"
                        error != null -> "播放失败：$error"
                        playing -> "正在播放 · 点击查看歌词"
                        else -> "已暂停 · 点击查看歌词"
                    },
                    style = MiuixTheme.textStyles.footnote1,
                    color = if (error != null) Color(0xFFD32F2F) else variant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (error != null) {
                TextButton(text = "重试", onClick = onRetry)
            } else {
                Icon(Icons.Filled.Lyrics, contentDescription = null, tint = MiuixTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun KugouSongRow(
    song: KugouSong,
    index: Int,
    isCurrent: Boolean,
    playing: Boolean,
    downloaded: Boolean,
    downloadState: MusicDownloadState?,
    onDownload: () -> Unit,
    onClick: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val variant = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            if (isCurrent) {
                Icon(
                    if (playing) Icons.Filled.GraphicEq else Icons.Filled.Pause,
                    contentDescription = null,
                    tint = primary,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Text("${index + 1}", style = MiuixTheme.textStyles.footnote1, color = variant)
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    song.title,
                    style = MiuixTheme.textStyles.body1,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isCurrent) primary else MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (song.isPaid) {
                    Spacer(Modifier.width(6.dp))
                    Text("VIP", style = MiuixTheme.textStyles.footnote1, color = primary)
                }
            }
            val sub = buildList {
                if (song.artist.isNotBlank()) add(song.artist)
                if (song.album.isNotBlank()) add(song.album)
            }.joinToString(" · ")
            if (sub.isNotBlank()) {
                Text(
                    sub,
                    style = MiuixTheme.textStyles.footnote1,
                    color = variant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (song.durationMs > 0L) {
            Spacer(Modifier.width(8.dp))
            Text(fmtDuration(song.durationMs), style = MiuixTheme.textStyles.footnote1, color = variant)
        }
        Spacer(Modifier.width(4.dp))
        MusicDownloadButton(
            hash = MusicDownloadManager.normalizeHash(song.hash),
            downloaded = downloaded,
            state = downloadState,
            onDownload = onDownload,
        )
        Spacer(Modifier.width(2.dp))
        Icon(Icons.Filled.PlayArrow, contentDescription = "播放", tint = if (isCurrent) primary else variant, modifier = Modifier.size(20.dp))
    }
}