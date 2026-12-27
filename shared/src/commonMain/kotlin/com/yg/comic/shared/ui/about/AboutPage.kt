package com.yg.comic.shared.ui.about

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 关于页信息行，点击行为由调用方按平台提供。 */
data class AboutInfoRow(
    val label: String,
    val value: String,
    val onClick: (() -> Unit)? = null,
)

/** Android 与 PC 共用同一份关于页数据，平台只补充版本号、更新通道与回调。 */
data class AboutPageState(
    val versionName: String,
    val versionCode: Int?,
    val betaChannel: Boolean = false,
    val pillLabel: String = "检查更新",
    val pillEnabled: Boolean = true,
    val infoRows: List<AboutInfoRow>,
    val onBack: () -> Unit,
    val onCheckUpdate: () -> Unit,
    val onOpenUrl: (String) -> Unit,
)

/**
 * 共用「关于」页：参考澎湃「我的设备」整页柔光彩虹渐变头部。
 * 宽屏（平板横屏 / PC）下内容限宽居中，不随窗口无限拉宽。
 */
@Composable
fun SharedAboutScreen(
    state: AboutPageState,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp,
    updateSection: @Composable () -> Unit = {},
    diagnosticsSection: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val pageBg = MiuixTheme.colorScheme.background
    Box(modifier.fillMaxSize().background(pageBg)) {
        AboutGradientBackdrop(pageBg)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = topInset + 52.dp,
                bottom = bottomInset + 32.dp,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item {
                Column(Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
                    AboutHero(state)
                }
            }
            item {
                Column(Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
                    Spacer(Modifier.height(18.dp))
                    AboutInfoCard(state.infoRows)
                }
            }
            item {
                Column(Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
                    Spacer(Modifier.height(12.dp))
                    AboutBrandCard()
                }
            }
            item {
                Column(Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
                    AboutSectionLabel("版本更新")
                    AboutCard { updateSection() }
                }
            }
            item {
                Column(Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
                    AboutSectionLabel("参考与移植项目")
                    AboutProjectList(referencedProjects, state.onOpenUrl)
                }
            }
            item {
                Column(Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
                    AboutSectionLabel("主要开源依赖")
                    AboutProjectList(dependencyProjects, state.onOpenUrl)
                }
            }
            if (diagnosticsSection != null) {
                item {
                    Column(Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
                        AboutSectionLabel("诊断")
                        AboutCard { diagnosticsSection() }
                    }
                }
            }
        }

        // 固定返回箭头，与澎湃「我的设备」左上角保持同一位置
        Box(
            Modifier
                .align(Alignment.TopStart)
                .padding(start = 4.dp, top = topInset + 4.dp)
                .size(48.dp)
                .clip(CircleShape)
                .clickable { state.onBack() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "返回",
                tint = Color(0xFF17181C),
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

/** 整页头部柔光彩虹背景：左上粉、左中紫、左下蓝，向右下淡出到页面底色。 */
@Composable
private fun AboutGradientBackdrop(pageBg: Color) {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(pageBg)
        val w = size.width
        val heroH = 740.dp.toPx()

        drawRect(
            brush = Brush.verticalGradient(
                listOf(Color(0xFFFFF6FA), Color(0xFFF6F0FF), pageBg),
                startY = 0f,
                endY = heroH,
            ),
            topLeft = Offset.Zero,
            size = Size(w, heroH),
        )

        fun blob(cx: Float, cy: Float, radius: Float, color: Color, alpha: Float) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = alpha), color.copy(alpha = 0f)),
                    center = Offset(cx, cy),
                    radius = radius,
                ),
                radius = radius,
                center = Offset(cx, cy),
            )
        }

        blob(w * 0.02f, heroH * 0.04f, w * 0.70f, Color(0xFFFF9CBF), 0.62f)
        blob(w * 0.98f, heroH * 0.05f, w * 0.62f, Color(0xFFFFC7D4), 0.55f)
        blob(w * 0.18f, heroH * 0.27f, w * 0.68f, Color(0xFFB9A4FF), 0.78f)
        blob(w * 0.00f, heroH * 0.54f, w * 0.64f, Color(0xFF92B5FF), 0.72f)
        blob(w * 0.90f, heroH * 0.40f, w * 0.58f, Color(0xFFFFE1EB), 0.72f)
        blob(w * 0.45f, heroH * 0.10f, w * 0.46f, Color(0xFFFFD4E1), 0.50f)

        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, pageBg),
                startY = heroH * 0.68f,
                endY = heroH,
            ),
            topLeft = Offset(0f, heroH * 0.60f),
            size = Size(w, heroH * 0.40f),
        )
    }
}

@Composable
private fun AboutHero(state: AboutPageState) {
    val versionLine = if (state.versionCode != null) {
        "版本 ${state.versionName} (${state.versionCode})"
    } else {
        "版本 ${state.versionName}"
    }
    Column(
        Modifier.fillMaxWidth().padding(top = 70.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "YGComic",
            style = TextStyle(
                fontSize = 46.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Serif,
                letterSpacing = 1.sp,
                brush = Brush.linearGradient(
                    listOf(Color(0xFF33226F), Color(0xFF6A2C7C), Color(0xFFA83D72)),
                ),
            ),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = versionLine,
            fontSize = 15.sp,
            letterSpacing = 2.sp,
            color = Color(0xFF6F627A),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(80.dp))

        val pillShape = RoundedCornerShape(24.dp)
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 56.dp)
                .height(58.dp)
                .clip(pillShape)
                .background(Color.White.copy(alpha = 0.72f))
                .border(1.dp, Color.White.copy(alpha = 0.55f), pillShape)
                .then(
                    if (state.pillEnabled) Modifier.clickable { state.onCheckUpdate() } else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = state.pillLabel,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF17181C),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (state.betaChannel) "测试版通道已开启" else "正式版通道",
            fontSize = 12.sp,
            color = Color(0x996F627A),
        )
    }
}

@Composable
private fun AboutCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun AboutInfoCard(rows: List<AboutInfoRow>) {
    AboutCard {
        rows.forEachIndexed { index, row ->
            val click = row.onClick
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(if (click != null) Modifier.clickable { click() } else Modifier)
                    .padding(horizontal = 18.dp, vertical = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = row.label,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = row.value,
                    fontSize = 15.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
                if (click != null) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.6f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            if (index < rows.lastIndex) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .height(0.5.dp)
                        .background(MiuixTheme.colorScheme.onBackground.copy(alpha = 0.06f)),
                )
            }
        }
    }
}

@Composable
private fun AboutBrandCard() {
    AboutCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 20.dp)) {
            Text(
                text = "万象阅读",
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Serif,
                color = MiuixTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "小说 · 漫画 · 番剧 · 短剧 · 听书 · 音乐",
                fontSize = 14.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "一个整合多源内容的个人阅读器，把阅读、听书、追番、短剧与音乐收在同一个地方。",
                fontSize = 14.sp,
                lineHeight = 22.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun AboutSectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = MiuixTheme.colorScheme.onBackground.copy(alpha = 0.55f),
        modifier = Modifier.padding(start = 26.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun AboutProjectList(projects: List<AboutProject>, onOpenUrl: (String) -> Unit) {
    AboutCard {
        projects.forEachIndexed { index, project ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onOpenUrl(project.url) }
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = project.name,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onBackground,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = project.desc,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.Filled.ChevronRight,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.6f),
                    modifier = Modifier.size(20.dp),
                )
            }
            if (index < projects.lastIndex) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .height(0.5.dp)
                        .background(MiuixTheme.colorScheme.onBackground.copy(alpha = 0.06f)),
                )
            }
        }
    }
}