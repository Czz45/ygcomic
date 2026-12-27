package com.yg.desktop.ui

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.desktop.AppState
import com.yg.desktop.model.ChapterContent
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun ReaderScreen(state: AppState) {
    val book = state.readerBook ?: return
    val colors = MiuixTheme.colorScheme
    val chapterTitle = state.readerChapters.getOrNull(state.readerChapterIndex)?.title
        ?: state.readerContent?.title
        ?: book.chapterTitle
        ?: ""

    Column(Modifier.fillMaxSize().background(YgColors.Paper)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .background(colors.surfaceContainer)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { state.closeReader() }) {
                Icon(Icons.Filled.ChevronLeft, contentDescription = "返回资源库", tint = colors.onSurface)
            }
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = listOf(book.sourceName.ifBlank { "未知书源" }, chapterTitle)
                        .filter { it.isNotBlank() }
                        .joinToString(" · "),
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            FontStepButton(
                label = "A-",
                enabled = state.readerFontSize > 14f,
                onClick = { state.decreaseFont() },
            )
            Text(
                text = state.readerFontSize.toInt().toString(),
                fontSize = 12.sp,
                color = colors.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(24.dp),
            )
            FontStepButton(
                label = "A+",
                enabled = state.readerFontSize < 28f,
                onClick = { state.increaseFont() },
            )
            Spacer(Modifier.width(8.dp))
            SoftButton(
                text = "上一章",
                onClick = { state.previousChapter() },
                enabled = state.readerChapterIndex > 0 && !state.readerLoading,
                modifier = Modifier.height(40.dp),
            )
            Spacer(Modifier.width(8.dp))
            PrimaryButton(
                text = "下一章",
                onClick = { state.nextChapter() },
                enabled = state.readerChapterIndex < state.readerChapters.lastIndex && !state.readerLoading,
                modifier = Modifier.height(40.dp),
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.dividerLine))

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.readerLoading && state.readerContent == null -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(size = 32.dp, strokeWidth = 3.dp)
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = if (state.readerChapters.isEmpty()) "正在加载目录…" else "正在加载正文…",
                            fontSize = 13.sp,
                            color = YgColors.InkSecondary,
                        )
                    }
                }
                state.readerError != null -> {
                    ErrorState(
                        title = "这一章加载失败",
                        message = state.readerError ?: "未知错误",
                        onRetry = { state.retryReader() },
                        onBack = { state.closeReader() },
                    )
                }
                state.readerContent != null -> {
                    ReaderContent(state, state.readerContent!!)
                    if (state.readerLoading) {
                        Box(Modifier.fillMaxSize().background(Color(0x55F7F5F0)), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(size = 32.dp, strokeWidth = 3.dp)
                        }
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun FontStepButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(colors.surfaceVariant)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = if (enabled) colors.onSurfaceSecondary else colors.disabledOnSurface,
        )
    }
}

@Composable
private fun ReaderContent(state: AppState, content: ChapterContent) {
    val paragraphs = remember(content.text) {
        content.text.split(Regex("\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(content) {
        listState.scrollToItem(0)
    }
    val chapterTitle = content.title.ifBlank {
        state.readerChapters.getOrNull(state.readerChapterIndex)?.title.orEmpty()
    }
    val total = state.readerChapters.size
    val index = state.readerChapterIndex

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 32.dp, vertical = 34.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Column(Modifier.widthIn(max = 820.dp).fillMaxWidth()) {
                Text(
                    text = chapterTitle.ifBlank { "第 ${index + 1} 章" },
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1F2937),
                    lineHeight = 38.sp,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (total > 0) "第 ${index + 1} / $total 章" else "",
                    fontSize = 12.sp,
                    color = YgColors.InkMuted,
                )
                Spacer(Modifier.height(30.dp))
            }
        }

        if (paragraphs.isEmpty()) {
            item {
                Text(
                    text = "这一章没有识别到正文内容，可以点右上角「下一章」继续，或返回换一个书源。",
                    fontSize = 15.sp,
                    color = YgColors.InkSecondary,
                    lineHeight = 26.sp,
                    modifier = Modifier.widthIn(max = 820.dp).fillMaxWidth(),
                )
            }
        } else {
            items(paragraphs.size) { i ->
                Box(Modifier.widthIn(max = 820.dp).fillMaxWidth().padding(bottom = 18.dp)) {
                    Text(
                        text = paragraphs[i],
                        fontSize = state.readerFontSize.sp,
                        lineHeight = (state.readerFontSize * 1.75f).sp,
                        color = Color(0xFF374151),
                    )
                }
            }
        }

        item {
            Column(
                modifier = Modifier.widthIn(max = 820.dp).fillMaxWidth().padding(top = 18.dp, bottom = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFFE5E1D8)))
                Spacer(Modifier.height(20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    SoftButton(
                        text = "上一章",
                        onClick = { state.previousChapter() },
                        enabled = index > 0 && !state.readerLoading,
                        modifier = Modifier.height(42.dp),
                    )
                    Text(
                        text = if (total > 0) "${index + 1} / $total" else "",
                        fontSize = 12.sp,
                        color = YgColors.InkMuted,
                    )
                    PrimaryButton(
                        text = "下一章",
                        onClick = { state.nextChapter() },
                        enabled = index < total - 1 && !state.readerLoading,
                        modifier = Modifier.height(42.dp),
                    )
                }
                Spacer(Modifier.height(22.dp))
                Text(
                    text = "本章由 ${state.readerBook?.sourceName?.ifBlank { "内置书源" } ?: "内置书源"} 提供 · 阅读进度已自动保存",
                    fontSize = 11.sp,
                    color = YgColors.InkMuted,
                )
            }
        }
    }
}