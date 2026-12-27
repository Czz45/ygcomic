package com.yg.comic

import android.app.Application
import com.yg.comic.data.BookRepository
import com.yg.comic.data.SettingsStore
import com.yg.comic.plugin.SourcePluginManager
import com.yg.comic.plugin.SourcePluginSync
import com.yg.comic.sr.SuperResolutionManager
import com.yg.comic.sr.preload.PreloadSrQueue
import com.yg.comic.diagnostics.AppDiagnostics
import com.yg.comic.diagnostics.diagnosticCrashHandler
import com.yg.comic.music.kugou.KugouCheckinScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class YGComicApp : Application() {
    lateinit var repo: BookRepository
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        installCrashLogger()
        AppDiagnostics.init(noBackupFilesDir)
        repo = BookRepository(this)

        // 番茄听书：解密后的 m4a 落 cacheDir/audio；provider 没有 Context，这里把目录交给它。
        com.yg.comic.source.fanqie.FanqieAudioProvider.audioCacheDir =
            java.io.File(cacheDir, "audio").apply { mkdirs() }
        com.yg.comic.source.fanqie.FanqieAppClient.init(this)

        // 后台预超分队列需要一个长生命周期的 SRManager（与 UI 实例共用 companion 全局串行锁）。
        // 赋给 companion.instance 供全局复用；磁盘缓存与进度层由 PreloadSrQueue.init 内部初始化。
        val srManager = SuperResolutionManager(this, SettingsStore(this))
        SuperResolutionManager.instance = srManager
        PreloadSrQueue.init(this, srManager)

        // Mihon/Tachiyomi 扩展宿主：初始化 Injekt 依赖桥（OkHttp/NetworkHelper/Json）。
        com.yg.comic.source.mihon.MihonExtensionManager.init(this)

        // 源插件：初始化 + 后台发现/验签/导入（IO 线程，不阻塞启动）。公开包无内置 assets 时
        // 装插件→自动接入全部源；未装插件→正常空源，不崩。
        SourcePluginManager.init(this)
        appScope.launch { runCatching { SourcePluginSync.sync(this@YGComicApp, repo) } }
        // 酷狗概念版：登录后由 WorkManager 每天 00:10 自动领取听歌 + 广告 VIP，未领则当天补跑。
        appScope.launch { runCatching { KugouCheckinScheduler.ensureScheduled(this@YGComicApp) } }
    }

    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
            ?: Thread.UncaughtExceptionHandler { _, _ -> android.os.Process.killProcess(android.os.Process.myPid()) }
        Thread.setDefaultUncaughtExceptionHandler(diagnosticCrashHandler(AppDiagnostics::crash, previous))
    }
}
