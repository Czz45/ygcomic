package com.yg.comic.ui.anime

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 311：播放页视觉规范（照 Infuse 风视觉稿落地）。
 *
 * 只放颜色和排版常量 + 几个纯展示的小控件，不碰任何播放/书架/换源逻辑，
 * 方便以后统一改皮而不用担心改到行为。
 */
internal object AnimeWatchStyle {
    // 322：播放页配色全部改走 MiuixTheme.colorScheme 角色 token，随系统深浅色自适应，
    // 不再写死黑/白/十六进制色值（视频画面区域除外，见 AnimeVideo）。
    val Background: Color @Composable get() = MiuixTheme.colorScheme.surface
    val Card: Color @Composable get() = MiuixTheme.colorScheme.surfaceVariant
    val Sheet: Color @Composable get() = MiuixTheme.colorScheme.surface
    val Line: Color @Composable get() = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val Ink: Color @Composable get() = MiuixTheme.colorScheme.onSurface
    val Ink2: Color @Composable get() = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val Ink3: Color @Composable get() = MiuixTheme.colorScheme.onSurfaceVariantSummary
    /** 强调色：进度条、当前倍速、当前选集、来源小标签，统一用主题主色。 */
    val Gold: Color @Composable get() = MiuixTheme.colorScheme.primary
    val GoldBg: Color @Composable get() = MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
    val GoldBorder: Color @Composable get() = MiuixTheme.colorScheme.primary.copy(alpha = 0.4f)
    val Accent: Color @Composable get() = MiuixTheme.colorScheme.primary
    val AccentBg: Color @Composable get() = MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
    val AccentBorder: Color @Composable get() = MiuixTheme.colorScheme.primary.copy(alpha = 0.4f)
    /** 播放器内玻璃圆钮：叠在视频画面上，保持半透明深色以保证在亮/暗画面上都可见（视频区域例外）。 */
    val Glass = Color(0x730B0D10)
    val GlassBorder = Color(0x1FFFFFFF)

    // 312：全局「蓝色主按钮」。蓝=主操作 / 金=强调·当前 / 红=危险。
    val Primary: Color @Composable get() = MiuixTheme.colorScheme.primary
    val PrimaryPressed: Color @Composable get() = MiuixTheme.colorScheme.primary
    val OnPrimary: Color @Composable get() = MiuixTheme.colorScheme.onPrimary
}

/** 胶囊按钮：普通 / 蓝色选中 / 金色强调 / 蓝色主操作 四种外观，尺寸和点击行为跟原来一致。 */
@Composable
internal fun WatchPill(
    text: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    gold: Boolean = false,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(17.dp)
    val bg = when {
        primary -> if (enabled) AnimeWatchStyle.Primary else AnimeWatchStyle.Primary.copy(alpha = .4f)
        selected -> AnimeWatchStyle.AccentBg
        gold -> AnimeWatchStyle.GoldBg
        else -> AnimeWatchStyle.Card
    }
    val border = when {
        primary -> Color.Transparent
        selected -> AnimeWatchStyle.AccentBorder
        gold -> AnimeWatchStyle.GoldBorder
        else -> AnimeWatchStyle.Line
    }
    val ink = when {
        primary -> AnimeWatchStyle.OnPrimary
        selected -> MiuixTheme.colorScheme.primary
        gold -> AnimeWatchStyle.Gold
        else -> MiuixTheme.colorScheme.onSurface
    }
    Row(
        modifier
            .height(34.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text,
            color = if (enabled) ink else ink.copy(alpha = .45f),
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 选集 / 线路用的方 chip：等宽数字、当前集金色描边。 */
@Composable
internal fun WatchChip(
    text: String,
    current: Boolean,
    modifier: Modifier = Modifier,
    width: Dp? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(11.dp)
    val base = if (width != null) modifier.width(width) else modifier
    Box(
        base
            .height(38.dp)
            .clip(shape)
            .background(if (current) AnimeWatchStyle.AccentBg else AnimeWatchStyle.Card)
            .border(
                1.dp,
                if (current) AnimeWatchStyle.AccentBorder else AnimeWatchStyle.Line,
                shape,
            )
            .clickable(enabled = enabled && !current, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = when {
                current -> MiuixTheme.colorScheme.primary
                !enabled -> AnimeWatchStyle.Ink3
                else -> MiuixTheme.colorScheme.onSurface
            },
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 小标题：10.5sp 加字距的灰色标签（“选集”“播放”“字幕”那种）。 */
@Composable
internal fun WatchSectionLabel(text: String, trailing: String? = null) {
    Row(
        Modifier.padding(top = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text,
            color = AnimeWatchStyle.Ink3,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.4.sp,
        )
        if (trailing != null) {
            Text(trailing, color = AnimeWatchStyle.Ink3, fontSize = 11.5.sp)
        }
    }
}

/** 播放器里的玻璃圆钮（返回、齿轮、锁屏都长这样）。 */
@Composable
internal fun WatchGlassButton(
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 34.dp,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .defaultMinSize(minWidth = size, minHeight = size)
            .height(size)
            .width(size)
            .clip(CircleShape)
            .background(AnimeWatchStyle.Glass)
            .border(1.dp, AnimeWatchStyle.GlassBorder, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** 次级说明文字：12sp 灰，替代 Miuix 的 AnimeSummary 在黑底上用。 */
@Composable
internal fun WatchCaption(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, color = AnimeWatchStyle.Ink2, fontSize = 12.sp, lineHeight = 17.sp)
}

/**
 * 312：全局蓝色主按钮（每页至少一枚的主操作入口）。
 * 复用 AnimeButton 的 primary 通道（= Miuix ButtonDefaults.buttonColorsPrimary()，主题主色 0xFF3482FF），
 * 保证书源页 / 目录页 / 播放页 / 设置页的「蓝」是同一种蓝，不会出现两套风格。
 */
@Composable
internal fun PrimaryBlueButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    AnimeButton(text = text, modifier = modifier, enabled = enabled, primary = true, onClick = onClick)
}
