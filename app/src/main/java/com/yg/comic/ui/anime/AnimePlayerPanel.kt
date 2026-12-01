package com.yg.comic.ui.anime

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yg.comic.R
import com.yg.comic.anime.AnimePlayerSettings
import com.yg.comic.anime.animePlaybackSpeeds
import com.yg.comic.anime.formatAnimeSpeed
import top.yukonga.miuix.kmp.basic.Text

/**
 * 308 播放器设置面板：15 项功能的开关都收在这里，播放页本身不再堆一堆按钮。
 * 311：换成底部上滑黑色卡片（圆角 26 + 抓手），金色做选中色，行为完全不变。
 */
@Composable
internal fun AnimePlayerSettingsSheet(
    settings: AnimePlayerSettings,
    onChange: (AnimePlayerSettings) -> Unit,
    onLoadSubtitle: () -> Unit,
    onScreenshot: () -> Unit,
    onPictureInPicture: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 660.dp)
                    .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                    .background(AnimeWatchStyle.Sheet)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
                    .padding(top = 8.dp, bottom = 20.dp),
            ) {
                Box(Modifier.fillMaxWidth().padding(bottom = 10.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.width(34.dp).height(4.dp).clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = .22f)))
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.anime_player_settings),
                        color = AnimeWatchStyle.Ink,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        stringResource(R.string.anime_player_close),
                        color = AnimeWatchStyle.Ink3,
                        fontSize = 12.5.sp,
                        modifier = Modifier.clickable { onDismiss() }.padding(6.dp),
                    )
                }

                PanelLabel(stringResource(R.string.anime_speed))
                ChipRow(
                    items = animePlaybackSpeeds.map { formatAnimeSpeed(it) },
                    selected = animePlaybackSpeeds.indexOfFirst { kotlin.math.abs(it - settings.speed) < 0.001f },
                    onSelect = { index -> onChange(settings.copy(speed = animePlaybackSpeeds[index])) },
                )

                SwitchRow(stringResource(R.string.anime_auto_next), settings.autoNext) {
                    onChange(settings.copy(autoNext = it))
                }
                SwitchRow(stringResource(R.string.anime_auto_fullscreen), settings.autoFullscreen) {
                    onChange(settings.copy(autoFullscreen = it))
                }
                // 310：关着就任何情况都不进小窗；打开也只有按 Home 才进（副标题写清楚）
                SwitchRow(
                    stringResource(R.string.anime_background_playback),
                    settings.backgroundPlayback,
                    detail = stringResource(R.string.anime_pip_hint),
                ) { onChange(settings.copy(backgroundPlayback = it)) }

                PanelLabel(stringResource(R.string.anime_skip_intro))
                SwitchRow(
                    stringResource(R.string.anime_skip_intro_value, (settings.introMs / 1000).toInt()),
                    settings.skipIntroEnabled,
                ) { onChange(settings.copy(skipIntroEnabled = it)) }
                GoldSlider(
                    value = (settings.introMs / 1000f).coerceIn(0f, 150f),
                    range = 0f..150f,
                    steps = 29,
                    onChange = { onChange(settings.copy(introMs = it.toLong() * 1000L)) },
                )

                PanelLabel(stringResource(R.string.anime_skip_outro))
                SwitchRow(
                    stringResource(R.string.anime_skip_outro_value, (settings.outroMs / 1000).toInt()),
                    settings.skipOutroEnabled,
                ) { onChange(settings.copy(skipOutroEnabled = it)) }
                GoldSlider(
                    value = (settings.outroMs / 1000f).coerceIn(0f, 180f),
                    range = 0f..180f,
                    steps = 35,
                    onChange = { onChange(settings.copy(outroMs = it.toLong() * 1000L)) },
                )

                PanelLabel(stringResource(R.string.anime_subtitle))
                ActionRow(stringResource(R.string.anime_subtitle_load), onLoadSubtitle)
                Text(
                    stringResource(R.string.anime_subtitle_size, settings.subtitleSizeSp),
                    color = AnimeWatchStyle.Ink2,
                    fontSize = 12.sp,
                )
                GoldSlider(
                    value = settings.subtitleSizeSp.toFloat(),
                    range = 10f..30f,
                    steps = 19,
                    onChange = { onChange(settings.copy(subtitleSizeSp = it.toInt().coerceIn(10, 30))) },
                )
                Text(
                    stringResource(R.string.anime_subtitle_bottom, settings.subtitleBottomDp),
                    color = AnimeWatchStyle.Ink2,
                    fontSize = 12.sp,
                )
                GoldSlider(
                    value = settings.subtitleBottomDp.toFloat(),
                    range = 0f..120f,
                    steps = 11,
                    onChange = { onChange(settings.copy(subtitleBottomDp = it.toInt().coerceIn(0, 120))) },
                )
                Row(Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SubtitleColorDot(AnimeWatchStyle.Ink, settings.subtitleColorArgb == 0xFFFFFFFFL) {
                        onChange(settings.copy(subtitleColorArgb = 0xFFFFFFFFL))
                    }
                    SubtitleColorDot(Color(0xFFFFEB3B), settings.subtitleColorArgb == 0xFFFFEB3BL) {
                        onChange(settings.copy(subtitleColorArgb = 0xFFFFEB3BL))
                    }
                    SubtitleColorDot(Color(0xFF69F0AE), settings.subtitleColorArgb == 0xFF69F0AEL) {
                        onChange(settings.copy(subtitleColorArgb = 0xFF69F0AEL))
                    }
                }

                PanelLabel(stringResource(R.string.anime_sleep_timer))
                val sleepOptions = listOf(0, 15, 30, 45, 60)
                ChipRow(
                    items = listOf(stringResource(R.string.anime_sleep_off)) +
                        sleepOptions.drop(1).map { stringResource(R.string.anime_sleep_value, it) },
                    selected = sleepOptions.indexOf(settings.sleepMinutes).let { if (it >= 0) it else 0 },
                    onSelect = { index -> onChange(settings.copy(sleepMinutes = sleepOptions[index])) },
                )

                Row(Modifier.fillMaxWidth().padding(top = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigAction(stringResource(R.string.anime_screenshot), Modifier.weight(1f), onScreenshot)
                    BigAction(stringResource(R.string.anime_pip), Modifier.weight(1f), onPictureInPicture)
                }
            }
        }
    }
}

@Composable
private fun PanelLabel(text: String) {
    Text(
        text,
        color = AnimeWatchStyle.Ink3,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.4.sp,
        modifier = Modifier.padding(top = 16.dp, bottom = 6.dp),
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, detail: String? = null, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = AnimeWatchStyle.Ink, fontSize = 13.5.sp)
            if (detail != null) {
                Text(detail, color = AnimeWatchStyle.Ink3, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF1A1409),
                checkedTrackColor = AnimeWatchStyle.Gold,
                uncheckedThumbColor = Color(0xFFB9BEC6),
                uncheckedTrackColor = Color(0xFF2A2E34),
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun ActionRow(label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AnimeWatchStyle.Card)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = AnimeWatchStyle.Ink, fontSize = 13.sp)
    }
}

@Composable
private fun BigAction(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AnimeWatchStyle.Card)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = AnimeWatchStyle.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ChipRow(items: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEachIndexed { index, label ->
            val active = index == selected
            val shape = RoundedCornerShape(10.dp)
            Box(
                Modifier
                    .clip(shape)
                    .background(if (active) AnimeWatchStyle.GoldBg else AnimeWatchStyle.Card)
                    .clickable { onSelect(index) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
                Text(
                    label,
                    color = if (active) AnimeWatchStyle.Gold else Color(0xFFC9CDD4),
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
private fun GoldSlider(value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onChange: (Float) -> Unit) {
    Slider(
        value = value,
        onValueChange = onChange,
        valueRange = range,
        steps = steps,
        colors = SliderDefaults.colors(
            thumbColor = Color.White,
            activeTrackColor = AnimeWatchStyle.Gold,
            inactiveTrackColor = Color.White.copy(alpha = .16f),
        ),
    )
}

@Composable
private fun SubtitleColorDot(color: Color, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .width(30.dp)
            .height(30.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(if (selected) AnimeWatchStyle.GoldBg else AnimeWatchStyle.Card)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .width(14.dp)
                .height(14.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(color),
        )
    }
}

/** 字幕：由 ExoPlayer 的 CueGroup 解析出来，这里按设置画在播放器底部 */
@Composable
internal fun AnimeSubtitleOverlay(lines: List<String>, settings: AnimePlayerSettings) {
    if (lines.isEmpty()) return
    Box(Modifier.fillMaxWidth().padding(bottom = settings.subtitleBottomDp.dp), contentAlignment = Alignment.BottomCenter) {
        Text(
            lines.joinToString("\n"),
            color = Color(settings.subtitleColorArgb),
            fontSize = settings.subtitleSizeSp.sp,
            textAlign = TextAlign.Center,
            lineHeight = (settings.subtitleSizeSp + 5).sp,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black.copy(alpha = .45f))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/** 手势反馈：调亮度/音量/快进时的提示条 */
@Composable
internal fun AnimeGestureBadge(text: String?) {
    if (text.isNullOrEmpty()) return
    Box(Modifier.fillMaxWidth().padding(top = 18.dp), contentAlignment = Alignment.TopCenter) {
        Text(
            text,
            color = Color.White,
            fontSize = 13.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = .6f))
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}
