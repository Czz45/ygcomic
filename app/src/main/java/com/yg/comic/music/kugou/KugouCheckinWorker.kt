package com.yg.comic.music.kugou

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * 酷狗概念版「每日免费 VIP」领取流程：
 * 1) /youth/v2/report/listen_song 上报听歌（成功或今日已领）；
 * 2) /youth/v1/ad/play_report 最多 8 次广告播放上报，每次成功后间隔 30 秒；
 *    30002 次数用光 / 130012 今日已领即视为收尾；
 * 3) /v1/get_union_vip 读取最新 VIP 到期时间。
 */
object KugouCheckinManager {
    private val mutex = Mutex()

    suspend fun run(
        context: Context,
        maxAdAttempts: Int = 8,
        intervalMs: Long = 30_000L,
        onProgress: (String) -> Unit = {},
    ): KugouCheckinState {
        val store = KugouAuthStore.get(context)
        if (!store.account.value.isLoggedIn) {
            return store.updateCheckin {
                KugouCheckinState(date = KugouAuthStore.today(), message = "未登录酷狗概念版，无法领取")
            }
        }
        return mutex.withLock {
            val existing = store.todayCheckin()
            if (existing.finished) return@withLock existing

            val client = KugouConceptClient.get(context)
            store.updateCheckin {
                KugouCheckinState(
                    date = KugouAuthStore.today(),
                    running = true,
                    targetCount = maxAdAttempts,
                    message = "正在上报今日听歌奖励…",
                )
            }
            onProgress("正在上报今日听歌奖励…")

            var listenDone = false
            var listenMsg: String
            try {
                val r = client.reportListen()
                when {
                    r.ok -> {
                        listenDone = true
                        listenMsg = "听歌奖励已领"
                    }
                    r.errorCode == 130012 -> {
                        listenDone = true
                        listenMsg = "今日听歌奖励已领过"
                    }
                    else -> listenMsg = "听歌领取失败（${r.errorCode}${r.message.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()}）"
                }
            } catch (e: Exception) {
                listenMsg = "听歌领取失败：${e.message.orEmpty().ifBlank { "网络异常" }}"
            }
            store.updateCheckin { it.copy(listenDone = listenDone, message = listenMsg) }
            onProgress(listenMsg)

            var claimed = 0
            var limitReached = false
            var alreadyClaimed = false
            var stopMsg = ""
            for (i in 1..maxAdAttempts) {
                try {
                    val r = client.claimAdVip()
                    when {
                        r.ok -> {
                            claimed = i
                            val msg = "广告奖励领取中：$claimed/$maxAdAttempts"
                            store.updateCheckin { it.copy(claimedCount = claimed, message = msg) }
                            onProgress(msg)
                            if (i < maxAdAttempts) delay(intervalMs)
                        }
                        r.errorCode == 30002 -> {
                            limitReached = true
                            stopMsg = "今日领取次数已用完"
                            break
                        }
                        r.errorCode == 130012 -> {
                            alreadyClaimed = true
                            stopMsg = "今日广告奖励已领过"
                            break
                        }
                        r.errorCode == 20002 -> {
                            stopMsg = "登录状态失效，请重新扫码登录"
                            break
                        }
                        else -> {
                            stopMsg = r.message.ifBlank { "广告领取失败（${r.errorCode}）" }
                            break
                        }
                    }
                } catch (e: Exception) {
                    stopMsg = "网络异常：${e.message.orEmpty().ifBlank { "请稍后重试" }}"
                    break
                }
            }

            var expiry = ""
            try {
                client.vipDetail()?.let { info ->
                    if (info.expiry.isNotBlank()) {
                        expiry = info.expiry
                        store.updateVip(info.expiry)
                    }
                }
            } catch (_: Exception) {
                // VIP 到期查询失败不影响本次领取结果。
            }

            val finished = listenDone && (limitReached || alreadyClaimed || claimed >= maxAdAttempts)
            val summary = buildString {
                append(listenMsg)
                append("；广告领取 $claimed/$maxAdAttempts")
                if (stopMsg.isNotBlank()) append("；$stopMsg")
                if (expiry.isNotBlank()) append("；VIP 至 $expiry")
            }
            store.updateCheckin {
                it.copy(
                    running = false,
                    finished = finished,
                    listenDone = listenDone,
                    claimedCount = claimed,
                    targetCount = maxAdAttempts,
                    message = summary,
                    vipExpiry = expiry.ifBlank { it.vipExpiry },
                )
            }
            onProgress(summary)
            store.todayCheckin()
        }
    }
}

class KugouCheckinWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = KugouAuthStore.get(applicationContext)
        if (!store.account.value.isLoggedIn) return@withContext Result.success()
        val channelId = ensureChannel(applicationContext)
        runCatching {
            setForeground(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ForegroundInfo(
                        NOTIFY_ID,
                        buildNotification(applicationContext, channelId, "正在领取酷狗概念版今日 VIP…"),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                    )
                } else {
                    ForegroundInfo(NOTIFY_ID, buildNotification(applicationContext, channelId, "正在领取酷狗概念版今日 VIP…"))
                },
            )
        }
        val state = try {
            KugouCheckinManager.run(applicationContext) { progress ->
                runCatching {
                    NotificationManagerCompat.from(applicationContext).notify(NOTIFY_ID, buildNotification(applicationContext, channelId, progress))
                }
            }
        } catch (e: Exception) {
            store.updateCheckin { it.copy(running = false, message = "自动领取异常：${e.message.orEmpty().ifBlank { "请稍后重试" }}") }
            return@withContext if (runAttemptCount >= 2) Result.failure() else Result.retry()
        }
        runCatching { NotificationManagerCompat.from(applicationContext).cancel(NOTIFY_ID) }
        if (state.finished) Result.success()
        else if (runAttemptCount >= 2) Result.success()
        else Result.retry()
    }

    companion object {
        private const val CHANNEL_ID = "kugou_checkin_progress"
        private const val NOTIFY_ID = 0x4B47

        fun ensureChannel(context: Context): String {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(CHANNEL_ID, "酷狗每日 VIP 领取", NotificationManager.IMPORTANCE_LOW)
                channel.description = "酷狗概念版每日自动领取进度"
                channel.setShowBadge(false)
                nm.createNotificationChannel(channel)
            }
            return CHANNEL_ID
        }

        fun buildNotification(context: Context, channelId: String, text: String): Notification =
            NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("酷狗概念版 · 每日 VIP 领取")
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setSilent(true)
                .build()
    }
}

object KugouCheckinScheduler {
    private const val WORK_PERIODIC = "kugou_daily_checkin_periodic"
    private const val WORK_CATCHUP = "kugou_daily_checkin_catchup"
    private const val WORK_MANUAL = "kugou_daily_checkin_manual"

    fun ensureScheduled(context: Context) {
        val store = KugouAuthStore.get(context)
        if (!store.account.value.isLoggedIn || !store.autoCheckinEnabled()) {
            cancelPeriodic(context)
            return
        }
        val wm = WorkManager.getInstance(context)
        val request = PeriodicWorkRequestBuilder<KugouCheckinWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(msUntilNextRun(), TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)

        // 今天还没跑过且已经过了凌晨 00:10：补跑一次今天的领取。
        val state = store.todayCheckin()
        val now = LocalTime.now()
        if (!state.finished && !state.running && state.updatedAt == 0L && !now.isBefore(LocalTime.of(0, 10))) {
            enqueueCatchUp(context)
        }
    }

    fun runNow(context: Context) {
        val wm = WorkManager.getInstance(context)
        val req = OneTimeWorkRequestBuilder<KugouCheckinWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        wm.enqueueUniqueWork(WORK_MANUAL, ExistingWorkPolicy.REPLACE, req)
    }

    private fun enqueueCatchUp(context: Context) {
        val req = OneTimeWorkRequestBuilder<KugouCheckinWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_CATCHUP, ExistingWorkPolicy.KEEP, req)
    }

    fun cancelAll(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(WORK_PERIODIC)
        wm.cancelUniqueWork(WORK_CATCHUP)
        wm.cancelUniqueWork(WORK_MANUAL)
    }

    private fun cancelPeriodic(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_PERIODIC)
    }

    private fun msUntilNextRun(): Long {
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.now(zone)
        val todayTarget = LocalDate.now(zone).atTime(0, 10).atZone(zone)
        val next = if (now.isBefore(todayTarget)) todayTarget else todayTarget.plusDays(1)
        return Duration.between(now, next).toMillis().coerceAtLeast(60_000L)
    }
}