package com.yg.comic.music.lyrics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val CANDY_LAYOUTS = listOf(
    25 to "果汁对话（视频同款）", 0 to "自动轮换", 24 to "糖霜邮局",
    26 to "跳跳琴键", 28 to "水晶唱盘", 30 to "牛奶气泡", 38 to "糖果快闪",
)
private val CANDY_PALETTES = listOf(
    -1 to "自动", 0 to "粉桃汽水", 1 to "海盐晴空", 2 to "葡萄软糖",
    3 to "落日柑橘", 4 to "跟随封面",
)
private val CANDY_REVEALS = listOf(0 to "自动混合", 1 to "逐词", 2 to "逐字母")
private val CANDY_STYLES = listOf(
    0 to "自动编排", 1 to "弹性上浮", 2 to "侧滑刹停", 3 to "旋转落位",
    4 to "纵深弹出", 5 to "拉伸回弹", 6 to "弧线飞入", 7 to "波浪落笔",
)

/** 374：糖果飞行「便捷设置」面板，所有项实时生效并写 candy_prefs。 */
@Composable
internal fun CandySettingsPanel(
    store: CandyPrefsStore,
    onDismiss: () -> Unit,
) {
    val prefs by store.state.collectAsStateWithLifecycle()
    val ink = MiuixTheme.colorScheme.onSurface
    val sub = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val primary = MiuixTheme.colorScheme.primary
    val cardBg = MiuixTheme.colorScheme.surfaceVariant
    Box(
        Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.55f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp)
                .background(MiuixTheme.colorScheme.surface, RoundedCornerShape(20.dp))
                .clickable(enabled = false) {}
                .padding(14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("糖果飞行 · 便捷设置", color = ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text("完成", color = primary, fontSize = 13.sp, modifier = Modifier.clickable(onClick = onDismiss))
            }
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.74f)
                    .verticalScroll(rememberScrollState()),
            ) {
                CdChipSection("排版", CANDY_LAYOUTS, prefs.layout) { v -> store.update { it.copy(layout = v) } }
                CdChipSection("配色", CANDY_PALETTES, prefs.palette) { v -> store.update { it.copy(palette = v) } }
                CdChipSection("点亮方式", CANDY_REVEALS, prefs.reveal) { v -> store.update { it.copy(reveal = v) } }
                CdChipSection("入场动效", CANDY_STYLES, prefs.style) { v -> store.update { it.copy(style = v) } }
                CdSlider("文字弹性 spring", prefs.spring, 0f, 1.5f) { v -> store.update { it.copy(spring = v) } }
                CdSlider("长音动效 jelly", prefs.jelly, 0f, 1.5f) { v -> store.update { it.copy(jelly = v) } }
                CdSlider("漂浮幅度 levity", prefs.levity, 0f, 1.5f) { v -> store.update { it.copy(levity = v) } }
                CdSlider("穿梭速度", prefs.flightSpeed, 0.55f, 1.2f) { v -> store.update { it.copy(flightSpeed = v) } }
                CdSlider("换镜时长(ms)", prefs.travel.toFloat(), 450f, 1550f) { v -> store.update { it.copy(travel = v.toLong()) } }
                CdSlider("自动拆句概率", prefs.splitChance, 0f, 1f) { v -> store.update { it.copy(splitChance = v) } }
                CdSwitch("显示中文翻译胶囊", prefs.showTranslation, cardBg, ink, sub, primary) { v -> store.update { it.copy(showTranslation = v) } }
                CdSwitch("糖果宝石装饰", prefs.showJewels, cardBg, ink, sub, primary) { v -> store.update { it.copy(showJewels = v) } }
                Spacer(Modifier.height(6.dp))
                Text("色板 / 气泡 / 糖壳字 / 错位胶囊牌 / 宝石均为 Zilux2 原版参数移植", color = sub, fontSize = 10.sp)
            }
        }
    }
}

@Composable
private fun CdChipSection(
    label: String,
    options: List<Pair<Int, String>>,
    selected: Int,
    onPick: (Int) -> Unit,
) {
    val ink = MiuixTheme.colorScheme.onSurface
    val sub = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val primary = MiuixTheme.colorScheme.primary
    Spacer(Modifier.height(10.dp))
    Text(label, color = sub, fontSize = 11.sp)
    Spacer(Modifier.height(4.dp))
    for (row in options.chunked(3)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((v, name) in row) {
                val isSel = v == selected
                Box(
                    Modifier.weight(1f)
                        .background(
                            if (isSel) primary.copy(alpha = 0.22f) else MiuixTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(10.dp),
                        )
                        .clickable { onPick(v) }
                        .padding(horizontal = 6.dp, vertical = 7.dp),
                ) {
                    Text(
                        name, color = if (isSel) primary else ink, fontSize = 10.sp,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
            if (row.size < 3) repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
        Spacer(Modifier.height(5.dp))
    }
}

@Composable
private fun CdSlider(label: String, value: Float, min: Float, max: Float, onChange: (Float) -> Unit) {
    val sub = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val primary = MiuixTheme.colorScheme.primary
    Spacer(Modifier.height(4.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = sub, fontSize = 11.sp, modifier = Modifier.weight(1f))
        Text("%.2f".format(value), color = primary, fontSize = 11.sp)
    }
    Slider(
        value = value, onValueChange = onChange, valueRange = min..max,
        colors = SliderDefaults.colors(
            thumbColor = primary, activeTrackColor = primary,
            inactiveTrackColor = MiuixTheme.colorScheme.surfaceVariant,
        ),
    )
}

@Composable
private fun CdSwitch(
    label: String,
    checked: Boolean,
    cardBg: Color,
    ink: Color,
    sub: Color,
    primary: Color,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().background(cardBg, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = ink, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = primary, checkedTrackColor = primary.copy(alpha = 0.5f),
                uncheckedThumbColor = sub, uncheckedTrackColor = cardBg,
            ),
        )
    }
    Spacer(Modifier.height(4.dp))
}
