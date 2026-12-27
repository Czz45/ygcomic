package com.yg.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.yg.comic.source.SourceEngine
import com.yg.desktop.data.NovelRepository
import com.yg.desktop.data.SourceRepository
import com.yg.desktop.ui.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.awt.Dimension
import javax.swing.UIManager
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.contains("--smoke")) {
        runSmoke(args)
        return
    }

    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val state = AppState(scope)

    application {
        val windowState = rememberWindowState(width = 1280.dp, height = 840.dp)
        Window(
            onCloseRequest = {
                state.dispose()
                scope.cancel()
                exitApplication()
            },
            state = windowState,
            title = "万象阅读 · PC Preview",
            icon = painterResource("ygcomic_icon.png"),
        ) {
            LaunchedEffect(Unit) {
                window.minimumSize = Dimension(1100, 720)
            }
            App(state)
        }
    }
}

/**
 * 无窗口冒烟：验证 Windows DLL 能加载、内置书源能读，以及可选地打通一次真实搜索/详情/目录/正文。
 * 用法：gradle smoke / gradle smokeSearch，或直接 --smoke --smoke-search 斗罗大陆
 */
private fun runSmoke(args: Array<String>) {
    try {
        val version = SourceEngine.version
        val sources = SourceRepository.loadBundled()
        println("SMOKE engine=$version")
        println("SMOKE dll=${SourceEngine.loadedFrom}")
        println("SMOKE sources=${sources.size}")
        if (version == "unavailable" || sources.isEmpty()) {
            System.err.println("SMOKE failed: engine unavailable or no bundled sources")
            exitProcess(1)
        }

        val searchIndex = args.indexOf("--smoke-search")
        val keyword = if (searchIndex >= 0 && searchIndex + 1 < args.size) args[searchIndex + 1] else null
        if (keyword.isNullOrBlank()) return

        val started = System.currentTimeMillis()
        val outcomes = runBlocking {
            sources.map { source ->
                async(Dispatchers.IO) {
                    source to runCatching { NovelRepository.search(source, keyword, 1) }
                }
            }.awaitAll()
        }
        println("SMOKE search query=$keyword elapsed=${System.currentTimeMillis() - started}ms")
        outcomes.forEach { (source, result) ->
            result.onSuccess { list ->
                println("  [${source.name}] ${list.size} 条" + list.firstOrNull()?.let { " · ${it.name} / ${it.author}" }.orEmpty())
            }.onFailure { error ->
                println("  [${source.name}] FAILED: ${error.message ?: error.javaClass.simpleName}")
            }
        }
        val total = outcomes.sumOf { it.second.getOrNull()?.size ?: 0 }
        if (total == 0) {
            System.err.println("SMOKE failed: no search results from any source")
            exitProcess(2)
        }

        val firstPair = outcomes.firstNotNullOfOrNull { (source, result) ->
            result.getOrNull()?.firstOrNull()?.let { source to it }
        } ?: return
        val (source, result) = firstPair
        runBlocking {
            val detail = NovelRepository.detail(source, result.bookUrl)
            val tocUrl = detail.tocUrl.ifBlank { result.bookUrl }
            val chapters = NovelRepository.toc(source, tocUrl)
            println("SMOKE detail name=${detail.name.ifBlank { result.name }} tocUrl=$tocUrl chapters=${chapters.size}")
            if (chapters.isNotEmpty()) {
                val content = NovelRepository.content(source, chapters.first().url)
                println(
                    "SMOKE content chapter=${content.title.ifBlank { chapters.first().title }} " +
                        "chars=${content.text.length} preview=${content.text.take(60).replace('\n', ' ')}",
                )
            }
        }
        println("SMOKE OK")
    } catch (t: Throwable) {
        System.err.println("SMOKE failed: ${t.javaClass.simpleName}: ${t.message}")
        t.printStackTrace()
        exitProcess(1)
    }
}