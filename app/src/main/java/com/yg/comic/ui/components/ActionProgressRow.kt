package com.yg.comic.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「正在进行的操作」那一行本身变成进度条：底色轨道 + 从左往右铺开的蓝色填充，
 * 行高与普通 preference 行一致，标题/说明直接压在上面，不额外占布局。
 *
 * @param progress 0f..1f 的确定进度；传 null 表示还不确定（走一条来回扫动的填充）
 */
@Composable
fun ActionProgressRow(
    title: String,
    label: String,
    progress: Float?,
    modifier: Modifier = Modifier,
) {
    val cs = MiuixTheme.colorScheme
    // 不确定进度：一条从左往右扫过去的填充，比转圈更贴合「这条行就是进度条」的观感
    val sweepTransition = rememberInfiniteTransition(label = "actionProgress")
    val sweepValue by sweepTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 1300, easing = LinearEasing), RepeatMode.Restart),
        label = "sweep",
    )
    val determinate by animateFloatAsState(
        targetValue = (progress ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 200),
        label = "fill",
    )
    val fraction = (if (progress != null) determinate else sweepValue).coerceIn(0f, 1f)

    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(cs.onSurface.copy(alpha = 0.06f)),
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction)
                .background(cs.primary.copy(alpha = 0.30f)),
        ) {
            // 前进边缘留一条实色竖线，填充推进到哪儿一眼能看出来
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(cs.primary),
            )
        }
        // 底部再压一条实色进度条：浅色主题下淡蓝填充不够醒目，这条 4dp 实蓝才是"从左到右变蓝"的主力
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(fraction)
                .height(4.dp)
                .background(cs.primary),
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurface,
                )
                if (label.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        label,
                        fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                        color = cs.onSurfaceVariantSummary,
                    )
                }
            }
            if (progress != null) {
                Spacer(Modifier.width(12.dp))
                Text(
                    "${(fraction * 100).toInt()}%",
                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                    color = cs.primary,
                )
            }
        }
    }
}
