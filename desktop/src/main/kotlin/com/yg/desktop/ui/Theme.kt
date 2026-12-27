package com.yg.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.FileFont
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.TextStyles
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.defaultTextStyles
import java.io.File

/**
 * Palette aligned with the Miuix light scheme used by the Android client.
 * Custom-drawn pieces (covers, reader paper, book cards) keep referencing these,
 * while standard controls come from Miuix components.
 */
object YgColors {
    val Blue = Color(0xFF3482FF)
    val BlueDark = Color(0xFF1F66D9)
    val BlueSoft = Color(0xFFEAF2FF)
    val BlueBorder = Color(0xFFC2D9FF)
    val Background = Color(0xFFF7F7F7)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceMuted = Color(0xFFF0F0F0)
    val Ink = Color(0xFF000000)
    val InkSecondary = Color(0xCC000000)
    val InkMuted = Color(0x99000000)
    val Border = Color(0xFFE0E0E0)
    val Error = Color(0xFFE94634)
    val ErrorSoft = Color(0xFFFDF6F4)
    val Paper = Color(0xFFF7F5F0)
}

@OptIn(ExperimentalTextApi::class)
private val YgFontFamily: FontFamily by lazy {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    val regularPath: String
    val boldPath: String?
    when {
        os.contains("win") -> {
            regularPath = "C:/Windows/Fonts/msyh.ttc"
            boldPath = "C:/Windows/Fonts/msyhbd.ttc"
        }
        os.contains("mac") -> {
            regularPath = "/System/Library/Fonts/PingFang.ttc"
            boldPath = null
        }
        else -> {
            regularPath = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
            boldPath = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"
        }
    }
    val fonts = buildList {
        File(regularPath).takeIf { it.isFile }?.let { add(FileFont(it, FontWeight.Normal)) }
        boldPath?.let { path -> File(path).takeIf { it.isFile } }?.let { add(FileFont(it, FontWeight.Bold)) }
    }
    if (fonts.isEmpty()) {
        FontFamily("Microsoft YaHei UI")
    } else {
        FontFamily(fonts)
    }
}

private fun TextStyles.withFont(family: FontFamily): TextStyles = copy(
    main = main.copy(fontFamily = family),
    paragraph = paragraph.copy(fontFamily = family),
    body1 = body1.copy(fontFamily = family),
    body2 = body2.copy(fontFamily = family),
    button = button.copy(fontFamily = family, fontWeight = FontWeight.Medium),
    footnote1 = footnote1.copy(fontFamily = family),
    footnote2 = footnote2.copy(fontFamily = family),
    headline1 = headline1.copy(fontFamily = family),
    headline2 = headline2.copy(fontFamily = family),
    subtitle = subtitle.copy(fontFamily = family),
    title1 = title1.copy(fontFamily = family),
    title2 = title2.copy(fontFamily = family),
    title3 = title3.copy(fontFamily = family),
    title4 = title4.copy(fontFamily = family),
)

@Composable
fun YgTheme(content: @Composable () -> Unit) {
    val controller = remember { ThemeController(colorSchemeMode = ColorSchemeMode.Light) }
    val textStyles = remember { defaultTextStyles().withFont(YgFontFamily) }
    MiuixTheme(controller = controller, textStyles = textStyles, content = content)
}