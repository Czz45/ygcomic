package com.yg.comic.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.yg.comic.model.*
import com.yg.comic.model.NovelSettings
import com.yg.comic.model.NovelFont
import com.yg.comic.tts.TtsProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.dataStore by preferencesDataStore("ygcomic_settings")

class SettingsStore(private val context: Context) {
    private object Keys {
        val THEME = stringPreferencesKey("theme")
        val DIRECTION = stringPreferencesKey("direction")
        val SCALE = floatPreferencesKey("scale")
        val DUAL = booleanPreferencesKey("dual")
        val BACKGROUND = longPreferencesKey("background")
        val SENSITIVITY = floatPreferencesKey("sensitivity")
        val IMMERSIVE = booleanPreferencesKey("immersive")
        val CACHE_LIMIT_MB = intPreferencesKey("cache_limit_mb")
        val LOG = booleanPreferencesKey("log_enabled")
        val FILTER = stringPreferencesKey("filter")
        val SORT = stringPreferencesKey("sort")
        // 316：每个文件夹（合集）独立的内部排序，存 "id=MODE;id=MODE" 字符串，默认自然排序。
        val FOLDER_SORT = stringPreferencesKey("folder_sort")
        val AUTO_SORT_ENABLED = booleanPreferencesKey("auto_sort_enabled")
    // 更新通道：false（默认）= 只检测正式版；true = 也检测测试版（prerelease）
    val BETA_CHANNEL = booleanPreferencesKey("beta_channel")
    // 332：用户点过"稍后"的版本号，避免同一版本每次启动都自动弹更新窗
    val SKIPPED_UPDATE_VERSION = stringPreferencesKey("skipped_update_version")
        // 漫画超分
        val SR_ENABLED = booleanPreferencesKey("sr_enabled")
        val SR_MODEL = stringPreferencesKey("sr_model")
        val AUTO_CROP_ENABLED = booleanPreferencesKey("auto_crop_enabled")
        // 后台预超分总开关（默认关：关时阅读页走原实时超分回退路径）
        val PRELOAD_SR_ENABLED = booleanPreferencesKey("preload_sr_enabled")
        val SR_WIFI_ONLY = booleanPreferencesKey("sr_wifi_only")
        val SR_CACHE_QUOTA_MB = intPreferencesKey("sr_cache_quota_mb")
        // 小说阅读器独立设置
        val NOVEL_FONT_SIZE = floatPreferencesKey("novel_font_size")
        val NOVEL_LINE_HEIGHT = floatPreferencesKey("novel_line_height")
        val NOVEL_LETTER_SPACING = floatPreferencesKey("novel_letter_spacing")
        val NOVEL_FONT = stringPreferencesKey("novel_font")
        val NOVEL_PARA_SPACING = floatPreferencesKey("novel_para_spacing")
        val NOVEL_SIDE_MARGIN = floatPreferencesKey("novel_side_margin")
        val NOVEL_VERTICAL_MARGIN = floatPreferencesKey("novel_vertical_margin")
        val NOVEL_INDENT = booleanPreferencesKey("novel_indent")
        val NOVEL_AUTO_PARA = booleanPreferencesKey("novel_auto_para")
        val NOVEL_BG = longPreferencesKey("novel_bg")
        val NOVEL_WEIGHT = stringPreferencesKey("novel_weight")
        val NOVEL_VARIANT = stringPreferencesKey("novel_variant")
        val NOVEL_TEXT_COLOR = longPreferencesKey("novel_text_color")
        val NOVEL_RECENT_BG = stringPreferencesKey("novel_recent_bg")
        val NOVEL_RECENT_TEXT = stringPreferencesKey("novel_recent_text")
        val NOVEL_CUSTOM_THEMES = stringPreferencesKey("novel_custom_themes")
        val NOVEL_ANIMATION = stringPreferencesKey("novel_animation")
        val NOVEL_BG_IMAGE = stringPreferencesKey("novel_bg_image")
        val NOVEL_BG_IMAGE_ALPHA = floatPreferencesKey("novel_bg_image_alpha")
        val NOVEL_BG_IMAGE_BLUR = floatPreferencesKey("novel_bg_image_blur")
        val NOVEL_BOOK_OVERRIDES = stringPreferencesKey("novel_book_overrides")
        // 阅读时间统计
        val READ_DATE = stringPreferencesKey("read_date")
        val TODAY_READ_MS = longPreferencesKey("today_read_ms")
        val TOTAL_READ_MS = longPreferencesKey("total_read_ms")
        // WebDAV 备份与恢复
        val WEBDAV_URL = stringPreferencesKey("webdav_url")
        val WEBDAV_ACCOUNT = stringPreferencesKey("webdav_account")
        val WEBDAV_PASSWORD = stringPreferencesKey("webdav_password")
        val WEBDAV_DIR = stringPreferencesKey("webdav_dir")
        // 小说朗读引擎（system=系统TTS / network=网络TTS / local=本地大模型预留）
        val TTS_ENGINE = stringPreferencesKey("tts_engine")
        val TTS_PROVIDER = stringPreferencesKey("tts_provider")
        val TTS_API_KEY = stringPreferencesKey("tts_api_key")
        val TTS_VOICE = stringPreferencesKey("tts_voice")
        val TTS_STYLE = stringPreferencesKey("tts_style")
        val TTS_FORMAT = stringPreferencesKey("tts_format")
        val TTS_VOLUME = floatPreferencesKey("tts_volume")
        val TTS_CACHE_SEGMENTS = intPreferencesKey("tts_cache_segments")

        // 朗读配置：多套配置存 JSON 列表 + 当前选中 id；旧的 8 个扁平 tts_* key 保留只为首次迁移
        val TTS_PROFILES = stringPreferencesKey("tts_profiles")
        val TTS_ACTIVE_PROFILE_ID = stringPreferencesKey("tts_active_profile_id")
        // 目录智能排序（小说/漫画阅读器目录弹窗共用开关，默认关=按源顺序）
        val SMART_TOC_SORT = booleanPreferencesKey("smart_toc_sort")
        val LYRIC_EFFECT = stringPreferencesKey("lyric_effect")
        // 373：歌词整体时间校准偏移（毫秒，默认 0；正数=歌词晚点出，负数=提前）
        val LYRIC_OFFSET_MS = longPreferencesKey("lyric_offset_ms")
    }

    /** WebDAV 备份配置（服务器地址、账号、密码、目录）。目录默认 legado，与阅读App保持一致。 */
    data class WebDavConfig(val url: String, val account: String, val password: String, val dir: String)
    val webDavConfig: Flow<WebDavConfig> = context.dataStore.data.map { p ->
        WebDavConfig(
            url = p[Keys.WEBDAV_URL] ?: "",
            account = p[Keys.WEBDAV_ACCOUNT] ?: "",
            password = p[Keys.WEBDAV_PASSWORD] ?: "",
            dir = p[Keys.WEBDAV_DIR] ?: "legado"
        )
    }
    suspend fun setWebDav(url: String, account: String, password: String, dir: String) = context.dataStore.edit { p ->
        p[Keys.WEBDAV_URL] = url
        p[Keys.WEBDAV_ACCOUNT] = account
        p[Keys.WEBDAV_PASSWORD] = password
        p[Keys.WEBDAV_DIR] = dir.ifBlank { "legado" }
    }

    /** 阅读时间统计：(今日毫秒, 累计毫秒)。跨天自动把今日清零。 */
    data class ReadStats(val todayMs: Long, val totalMs: Long)
    val readStats: Flow<ReadStats> = context.dataStore.data.map { p ->
        val today = java.time.LocalDate.now().toString()
        val storedDate = p[Keys.READ_DATE] ?: ""
        val todayMs = if (storedDate == today) (p[Keys.TODAY_READ_MS] ?: 0L) else 0L
        ReadStats(todayMs, p[Keys.TOTAL_READ_MS] ?: 0L)
    }
    /** 累加阅读时长（毫秒）。跨天时重置今日计数。 */
    suspend fun addReadMs(delta: Long) {
        if (delta <= 0) return
        val today = java.time.LocalDate.now().toString()
        context.dataStore.edit { p ->
            val storedDate = p[Keys.READ_DATE] ?: ""
            val baseToday = if (storedDate == today) (p[Keys.TODAY_READ_MS] ?: 0L) else 0L
            p[Keys.READ_DATE] = today
            p[Keys.TODAY_READ_MS] = baseToday + delta
            p[Keys.TOTAL_READ_MS] = (p[Keys.TOTAL_READ_MS] ?: 0L) + delta
        }
    }

    val themeMode: Flow<ThemeMode> = context.dataStore.data.map { p ->
        runCatching { ThemeMode.valueOf(p[Keys.THEME] ?: "SYSTEM") }.getOrDefault(ThemeMode.SYSTEM)
    }
    suspend fun setTheme(mode: ThemeMode) = context.dataStore.edit { it[Keys.THEME] = mode.name }

    val globalReader: Flow<ReaderSettings> = context.dataStore.data.map { p ->
        ReaderSettings(
            bookId = null,
            direction = runCatching { PageDirection.valueOf(p[Keys.DIRECTION] ?: "LTR") }.getOrDefault(PageDirection.LTR),
            scale = p[Keys.SCALE] ?: 1f,
            dualPage = p[Keys.DUAL] ?: false,
            background = p[Keys.BACKGROUND] ?: 0xFF000000L,
            sensitivity = p[Keys.SENSITIVITY] ?: 1f,
            immersive = p[Keys.IMMERSIVE] ?: true,
        )
    }
    suspend fun setDirection(v: PageDirection) = context.dataStore.edit { it[Keys.DIRECTION] = v.name }
    suspend fun setScale(v: Float) = context.dataStore.edit { it[Keys.SCALE] = v }
    suspend fun setDual(v: Boolean) = context.dataStore.edit { it[Keys.DUAL] = v }
    suspend fun setBackground(v: Long) = context.dataStore.edit { it[Keys.BACKGROUND] = v }
    suspend fun setSensitivity(v: Float) = context.dataStore.edit { it[Keys.SENSITIVITY] = v }
    suspend fun setImmersive(v: Boolean) = context.dataStore.edit { it[Keys.IMMERSIVE] = v }

    val cacheLimitMb: Flow<Int> = context.dataStore.data.map { it[Keys.CACHE_LIMIT_MB] ?: 512 }
    suspend fun setCacheLimitMb(v: Int) = context.dataStore.edit { it[Keys.CACHE_LIMIT_MB] = v }

    val logEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.LOG] ?: false }
    suspend fun setLog(v: Boolean) = context.dataStore.edit { it[Keys.LOG] = v }

    val novelReader: Flow<NovelSettings> = context.dataStore.data.map { p ->
        NovelSettings(
            fontSize = p[Keys.NOVEL_FONT_SIZE] ?: 24f,
            lineHeightMul = p[Keys.NOVEL_LINE_HEIGHT] ?: 1.9f,
            letterSpacing = p[Keys.NOVEL_LETTER_SPACING] ?: 0f,
            font = runCatching { NovelFont.valueOf(p[Keys.NOVEL_FONT] ?: "SERIF") }.getOrDefault(NovelFont.SERIF),
            fontWeight = runCatching { NovelWeight.valueOf(p[Keys.NOVEL_WEIGHT] ?: "MEDIUM") }.getOrDefault(NovelWeight.MEDIUM),
            variant = runCatching { ChineseVariant.valueOf(p[Keys.NOVEL_VARIANT] ?: "SIMPLIFIED") }.getOrDefault(ChineseVariant.SIMPLIFIED),
            paragraphSpacing = p[Keys.NOVEL_PARA_SPACING] ?: 16f,
            sideMargin = p[Keys.NOVEL_SIDE_MARGIN] ?: 20f,
            verticalMargin = p[Keys.NOVEL_VERTICAL_MARGIN] ?: 16f,
            indentFirstLine = p[Keys.NOVEL_INDENT] ?: true,
            autoParagraph = p[Keys.NOVEL_AUTO_PARA] ?: true,
            background = p[Keys.NOVEL_BG] ?: 0xFF2B2B2BL,
            textColor = p[Keys.NOVEL_TEXT_COLOR] ?: 0xFFCFC8BCL,
            animation = runCatching { PageAnimation.valueOf(p[Keys.NOVEL_ANIMATION] ?: "SLIDE") }.getOrDefault(PageAnimation.SLIDE),
            bgImage = p[Keys.NOVEL_BG_IMAGE] ?: "",
            bgImageAlpha = p[Keys.NOVEL_BG_IMAGE_ALPHA] ?: 0.35f,
            bgImageBlur = p[Keys.NOVEL_BG_IMAGE_BLUR] ?: 10f,
        )
    }

    /**
     * 单本书的独立阅读设置：bookId → 覆盖配置。
     * 编码用竖线分隔的自定义串（字段固定顺序），避免给模型加 @Serializable 影响别的序列化路径。
     */
    val novelOverrides: Flow<Map<Long, NovelSettings>> = context.dataStore.data.map { p ->
        val raw = p[Keys.NOVEL_BOOK_OVERRIDES] ?: ""
        if (raw.isBlank()) emptyMap()
        else raw.split('\n').mapNotNull { line ->
            val parts = line.split('|')
            if (parts.size < 19) return@mapNotNull null
            val id = parts[0].toLongOrNull() ?: return@mapNotNull null
            val ns = runCatching {
                NovelSettings(
                    fontSize = parts[1].toFloat(),
                    lineHeightMul = parts[2].toFloat(),
                    letterSpacing = parts[3].toFloat(),
                    font = NovelFont.valueOf(parts[4]),
                    fontWeight = NovelWeight.valueOf(parts[5]),
                    variant = ChineseVariant.valueOf(parts[6]),
                    paragraphSpacing = parts[7].toFloat(),
                    sideMargin = parts[8].toFloat(),
                    verticalMargin = parts[9].toFloat(),
                    indentFirstLine = parts[10] == "1",
                    autoParagraph = parts[11] == "1",
                    background = parts[12].toLong(),
                    textColor = parts[13].toLong(),
                    animation = PageAnimation.valueOf(parts[14]),
                    bgImage = parts[15],
                    bgImageAlpha = parts[16].toFloat(),
                    bgImageBlur = parts[17].toFloat(),
                )
            }.getOrNull() ?: return@mapNotNull null
            id to ns
        }.toMap()
    }

    private fun encodeOverride(bookId: Long, ns: NovelSettings): String = listOf(
        bookId.toString(), ns.fontSize.toString(), ns.lineHeightMul.toString(),
        ns.letterSpacing.toString(), ns.font.name, ns.fontWeight.name, ns.variant.name,
        ns.paragraphSpacing.toString(), ns.sideMargin.toString(), ns.verticalMargin.toString(),
        if (ns.indentFirstLine) "1" else "0", if (ns.autoParagraph) "1" else "0",
        ns.background.toString(), ns.textColor.toString(), ns.animation.name,
        ns.bgImage.replace('\n', ' '), ns.bgImageAlpha.toString(), ns.bgImageBlur.toString(),
    ).joinToString("|")

    /** 写入/清除某本书的独立配置；传 null 表示回到跟随全局。 */
    suspend fun setNovelBookOverride(bookId: Long, ns: NovelSettings?) = context.dataStore.edit { p ->
        val raw = p[Keys.NOVEL_BOOK_OVERRIDES] ?: ""
        val keep = if (raw.isBlank()) emptyList() else raw.split('\n').filter { it.isNotBlank() && !it.startsWith("$bookId|") }
        p[Keys.NOVEL_BOOK_OVERRIDES] = if (ns == null) keep.joinToString("\n")
        else (keep + encodeOverride(bookId, ns)).joinToString("\n")
    }

    /** 一次性写入整套小说设置（供「设置面板统一提交」用）。 */
    suspend fun setNovelSettingsAll(ns: NovelSettings) = context.dataStore.edit { p ->
        p[Keys.NOVEL_FONT_SIZE] = ns.fontSize
        p[Keys.NOVEL_LINE_HEIGHT] = ns.lineHeightMul
        p[Keys.NOVEL_LETTER_SPACING] = ns.letterSpacing
        p[Keys.NOVEL_FONT] = ns.font.name
        p[Keys.NOVEL_WEIGHT] = ns.fontWeight.name
        p[Keys.NOVEL_VARIANT] = ns.variant.name
        p[Keys.NOVEL_PARA_SPACING] = ns.paragraphSpacing
        p[Keys.NOVEL_SIDE_MARGIN] = ns.sideMargin
        p[Keys.NOVEL_VERTICAL_MARGIN] = ns.verticalMargin
        p[Keys.NOVEL_INDENT] = ns.indentFirstLine
        p[Keys.NOVEL_AUTO_PARA] = ns.autoParagraph
        p[Keys.NOVEL_BG] = ns.background
        p[Keys.NOVEL_TEXT_COLOR] = ns.textColor
        p[Keys.NOVEL_ANIMATION] = ns.animation.name
        p[Keys.NOVEL_BG_IMAGE] = ns.bgImage
        p[Keys.NOVEL_BG_IMAGE_ALPHA] = ns.bgImageAlpha
        p[Keys.NOVEL_BG_IMAGE_BLUR] = ns.bgImageBlur
    }
    suspend fun setNovelBgImage(v: String) = context.dataStore.edit { it[Keys.NOVEL_BG_IMAGE] = v }
    suspend fun setNovelBgImageAlpha(v: Float) = context.dataStore.edit { it[Keys.NOVEL_BG_IMAGE_ALPHA] = v }
    suspend fun setNovelBgImageBlur(v: Float) = context.dataStore.edit { it[Keys.NOVEL_BG_IMAGE_BLUR] = v }
    suspend fun setNovelFontSize(v: Float) = context.dataStore.edit { it[Keys.NOVEL_FONT_SIZE] = v }
    suspend fun setNovelLineHeight(v: Float) = context.dataStore.edit { it[Keys.NOVEL_LINE_HEIGHT] = v }
    suspend fun setNovelLetterSpacing(v: Float) = context.dataStore.edit { it[Keys.NOVEL_LETTER_SPACING] = v }
    suspend fun setNovelFont(v: NovelFont) = context.dataStore.edit { it[Keys.NOVEL_FONT] = v.name }
    suspend fun setNovelWeight(v: NovelWeight) = context.dataStore.edit { it[Keys.NOVEL_WEIGHT] = v.name }
    suspend fun setNovelVariant(v: ChineseVariant) = context.dataStore.edit { it[Keys.NOVEL_VARIANT] = v.name }
    suspend fun setNovelParaSpacing(v: Float) = context.dataStore.edit { it[Keys.NOVEL_PARA_SPACING] = v }
    suspend fun setNovelSideMargin(v: Float) = context.dataStore.edit { it[Keys.NOVEL_SIDE_MARGIN] = v }
    suspend fun setNovelVerticalMargin(v: Float) = context.dataStore.edit { it[Keys.NOVEL_VERTICAL_MARGIN] = v }
    suspend fun setNovelIndent(v: Boolean) = context.dataStore.edit { it[Keys.NOVEL_INDENT] = v }
    suspend fun setNovelAutoPara(v: Boolean) = context.dataStore.edit { it[Keys.NOVEL_AUTO_PARA] = v }
    suspend fun setNovelBg(v: Long) = context.dataStore.edit { it[Keys.NOVEL_BG] = v }
    suspend fun setNovelTextColor(v: Long) = context.dataStore.edit { it[Keys.NOVEL_TEXT_COLOR] = v }
    suspend fun setNovelTheme(bg: Long, text: Long) = context.dataStore.edit {
        it[Keys.NOVEL_BG] = bg
        it[Keys.NOVEL_TEXT_COLOR] = text
    }
    suspend fun setNovelAnimation(v: PageAnimation) = context.dataStore.edit { it[Keys.NOVEL_ANIMATION] = v.name }

    // 最近用过的自定义底色 / 文字色（逗号分隔 ARGB long，最多 8 个，最近在前）
    val novelRecentBg: Flow<List<Long>> = context.dataStore.data.map { p ->
        (p[Keys.NOVEL_RECENT_BG] ?: "").split(',').mapNotNull { it.trim().toLongOrNull() }.take(8)
    }
    val novelRecentText: Flow<List<Long>> = context.dataStore.data.map { p ->
        (p[Keys.NOVEL_RECENT_TEXT] ?: "").split(',').mapNotNull { it.trim().toLongOrNull() }.take(8)
    }
    private fun prependRecent(existing: String?, color: Long): String {
        val cur = (existing ?: "").split(',').mapNotNull { it.trim().toLongOrNull() }
        val merged = (listOf(color) + cur.filter { it != color }).take(8)
        return merged.joinToString(",")
    }
    suspend fun addNovelRecentBg(color: Long) = context.dataStore.edit {
        it[Keys.NOVEL_RECENT_BG] = prependRecent(it[Keys.NOVEL_RECENT_BG], color)
    }
    suspend fun addNovelRecentText(color: Long) = context.dataStore.edit {
        it[Keys.NOVEL_RECENT_TEXT] = prependRecent(it[Keys.NOVEL_RECENT_TEXT], color)
    }

    // 自定义主题预设：每项 "textColor:bgColor"（各为 ARGB long），; 分隔
    val novelCustomThemes: Flow<List<Pair<Long, Long>>> = context.dataStore.data.map { p ->
        (p[Keys.NOVEL_CUSTOM_THEMES] ?: "").split(';').mapNotNull { seg ->
            val parts = seg.trim().split(':')
            if (parts.size == 2) {
                val t = parts[0].trim().toLongOrNull()
                val b = parts[1].trim().toLongOrNull()
                if (t != null && b != null) t to b else null
            } else null
        }
    }
    suspend fun addNovelCustomTheme(text: Long, bg: Long) = context.dataStore.edit {
        val cur = (it[Keys.NOVEL_CUSTOM_THEMES] ?: "").split(';').filter { s -> s.isNotBlank() }
        val entry = "$text:$bg"
        val merged = (listOf(entry) + cur.filter { s -> s != entry }).take(12)
        it[Keys.NOVEL_CUSTOM_THEMES] = merged.joinToString(";")
    }
    suspend fun removeNovelCustomTheme(text: Long, bg: Long) = context.dataStore.edit {
        val cur = (it[Keys.NOVEL_CUSTOM_THEMES] ?: "").split(';').filter { s -> s.isNotBlank() }
        val entry = "$text:$bg"
        it[Keys.NOVEL_CUSTOM_THEMES] = cur.filter { s -> s != entry }.joinToString(";")
    }

    val filter: Flow<String> = context.dataStore.data.map { it[Keys.FILTER] ?: "全部" }
    suspend fun setFilter(v: String) = context.dataStore.edit { it[Keys.FILTER] = v }
    val sort: Flow<SortMode> = context.dataStore.data.map {
        SortMode.entries.firstOrNull { mode -> mode.name == it[Keys.SORT] } ?: SortMode.RECENT
    }
    suspend fun setSort(v: SortMode) = context.dataStore.edit { it[Keys.SORT] = v.name }

    /** 316：每个文件夹内部排序（folderId -> FolderSortMode），默认 NATURAL。 */
    val folderSorts: Flow<Map<Long, FolderSortMode>> = context.dataStore.data.map { prefs ->
        parseFolderSorts(prefs[Keys.FOLDER_SORT])
    }

    suspend fun setFolderSort(id: Long, mode: FolderSortMode) = context.dataStore.edit { prefs ->
        val map = parseFolderSorts(prefs[Keys.FOLDER_SORT]).toMutableMap()
        map[id] = mode
        prefs[Keys.FOLDER_SORT] = map.entries.joinToString(";") { "${it.key}=${it.value.name}" }
    }

    private fun parseFolderSorts(raw: String?): Map<Long, FolderSortMode> {
        if (raw.isNullOrEmpty()) return emptyMap()
        return raw.split(';').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val id = pair.substring(0, idx).toLongOrNull() ?: return@mapNotNull null
            val mode = FolderSortMode.entries.firstOrNull { it.name == pair.substring(idx + 1) }
                ?: return@mapNotNull null
            id to mode
        }.toMap()
    }

    /** 智能排序总开关：按书源质量（网络状态/健康度/内容质量）自动排序，默认开启。 */
    val autoSortEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.AUTO_SORT_ENABLED] ?: true }
    suspend fun setAutoSortEnabled(v: Boolean) = context.dataStore.edit { it[Keys.AUTO_SORT_ENABLED] = v }

    /** 测试版更新通道，默认关闭：关闭时只检测正式版，打开后连测试版（prerelease）一起检测。 */
    val betaChannel: Flow<Boolean> = context.dataStore.data.map { it[Keys.BETA_CHANNEL] ?: false }
    suspend fun setBetaChannel(v: Boolean) = context.dataStore.edit { it[Keys.BETA_CHANNEL] = v }

    /** 332：已"稍后"忽略的更新版本号（同版本启动不再自动弹窗）。 */
    val skippedUpdateVersion: Flow<String> = context.dataStore.data.map { it[Keys.SKIPPED_UPDATE_VERSION] ?: "" }
    suspend fun setSkippedUpdateVersion(v: String) = context.dataStore.edit { it[Keys.SKIPPED_UPDATE_VERSION] = v }

    /** 漫画超分总开关，默认关闭（需用户主动开启并下载模型）。作用于所有漫画类型：网络 / 本地图片 / PDF 漫画。 */
    val srEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.SR_ENABLED] ?: false }
    suspend fun setSrEnabled(v: Boolean) = context.dataStore.edit { it[Keys.SR_ENABLED] = v }

    /** 超分模型 key（对应 SRModel.key），默认线条 2 倍档（省内存、漫画线条更清晰）。 */
    val srModelKey: Flow<String> =
        context.dataStore.data.map { it[Keys.SR_MODEL] ?: "realcugan_2x" }
    suspend fun setSrModelKey(v: String) = context.dataStore.edit { it[Keys.SR_MODEL] = v }

    /** 漫画自动裁剪白边：默认关闭，避免误裁正常留白。 */
    val autoCropEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.AUTO_CROP_ENABLED] ?: false }
    suspend fun setAutoCropEnabled(v: Boolean) = context.dataStore.edit { it[Keys.AUTO_CROP_ENABLED] = v }

    /** 后台预超分总开关，默认关闭。开启后长按章节批量超分落盘，关闭则阅读页走原实时超分回退。 */
    val preloadSrEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.PRELOAD_SR_ENABLED] ?: false }
    suspend fun setPreloadSrEnabled(v: Boolean) = context.dataStore.edit { it[Keys.PRELOAD_SR_ENABLED] = v }

    /** 预超分仅在 WiFi 下进行，默认开启，避免耗移动流量。 */
    val srWifiOnly: Flow<Boolean> = context.dataStore.data.map { it[Keys.SR_WIFI_ONLY] ?: true }
    suspend fun setSrWifiOnly(v: Boolean) = context.dataStore.edit { it[Keys.SR_WIFI_ONLY] = v }

    /** 预超分磁盘缓存配额（MB），默认 2048。 */
    val srCacheQuotaMb: Flow<Int> = context.dataStore.data.map { it[Keys.SR_CACHE_QUOTA_MB] ?: 2048 }
    suspend fun setSrCacheQuotaMb(v: Int) = context.dataStore.edit { it[Keys.SR_CACHE_QUOTA_MB] = v }

    // ===== 朗读配置（多套，当前一套生效）=====
    private val profileJson = Json { ignoreUnknownKeys = true }

    /** 从旧扁平 tts_* key 迁移出一条“默认配置”，保留用户已填的 API Key / 音色等，不丢数据。 */
    private fun legacyProfile(p: androidx.datastore.preferences.core.Preferences): TtsProfile = TtsProfile(
        id = "default",
        name = "默认配置",
        engine = p[Keys.TTS_ENGINE] ?: "system",
        providerId = p[Keys.TTS_PROVIDER] ?: "mimo",
        apiKey = p[Keys.TTS_API_KEY] ?: "",
        voice = p[Keys.TTS_VOICE] ?: "Chloe",
        style = p[Keys.TTS_STYLE] ?: "",
        format = p[Keys.TTS_FORMAT] ?: "wav",
        volume = p[Keys.TTS_VOLUME] ?: 1f,
        cacheSegments = p[Keys.TTS_CACHE_SEGMENTS] ?: -1,
    )

    private fun parseProfiles(raw: String?): List<TtsProfile>? = raw?.takeIf { it.isNotBlank() }?.let {
        runCatching { profileJson.decodeFromString<List<TtsProfile>>(it) }.getOrNull()
    }

    /** 所有朗读配置。首次没有列表时，用旧扁平 key 虚拟出一条默认配置（不落盘，直到用户改动才写回）。 */
    val ttsProfiles: Flow<List<TtsProfile>> = context.dataStore.data.map { p ->
        parseProfiles(p[Keys.TTS_PROFILES]) ?: listOf(legacyProfile(p))
    }
    val activeTtsProfileId: Flow<String> = context.dataStore.data.map { it[Keys.TTS_ACTIVE_PROFILE_ID] ?: "" }
    /** 当前生效的一套配置；选中 id 失效（被删/老数据）时回退到第一条。 */
    val activeTtsProfile: Flow<TtsProfile> = combine(ttsProfiles, activeTtsProfileId) { list, id ->
        list.firstOrNull { it.id == id } ?: list.firstOrNull() ?: TtsProfile(id = "default")
    }

    /** 改当前生效配置的某个字段；旧扁平 key 尚未迁移时先把迁移出的默认配置写回列表。 */
    private suspend fun updateActive(transform: (TtsProfile) -> TtsProfile) = context.dataStore.edit { p ->
        val list = (parseProfiles(p[Keys.TTS_PROFILES]) ?: listOf(legacyProfile(p))).toMutableList()
        val activeId = p[Keys.TTS_ACTIVE_PROFILE_ID] ?: ""
        val idx = list.indexOfFirst { it.id == activeId }.let { if (it < 0) 0 else it }
        if (list.isNotEmpty()) {
            list[idx] = transform(list[idx])
            p[Keys.TTS_PROFILES] = profileJson.encodeToString(list)
        }
    }

    suspend fun addTtsProfile(name: String) {
        val id = UUID.randomUUID().toString()
        context.dataStore.edit { p ->
            val list = (parseProfiles(p[Keys.TTS_PROFILES]) ?: listOf(legacyProfile(p))).toMutableList()
            list.add(TtsProfile(id = id, name = name))
            p[Keys.TTS_PROFILES] = profileJson.encodeToString(list)
            p[Keys.TTS_ACTIVE_PROFILE_ID] = id
        }
    }

    suspend fun duplicateTtsProfile(id: String) {
        context.dataStore.edit { p ->
            val list = (parseProfiles(p[Keys.TTS_PROFILES]) ?: listOf(legacyProfile(p))).toMutableList()
            val src = list.firstOrNull { it.id == id } ?: return@edit
            val copy = src.copy(id = UUID.randomUUID().toString(), name = src.name + " 副本")
            list.add(copy)
            p[Keys.TTS_PROFILES] = profileJson.encodeToString(list)
            p[Keys.TTS_ACTIVE_PROFILE_ID] = copy.id
        }
    }

    suspend fun renameTtsProfile(id: String, name: String) = context.dataStore.edit { p ->
        val list = (parseProfiles(p[Keys.TTS_PROFILES]) ?: listOf(legacyProfile(p))).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx >= 0) {
            list[idx] = list[idx].copy(name = name)
            p[Keys.TTS_PROFILES] = profileJson.encodeToString(list)
        }
    }

    suspend fun deleteTtsProfile(id: String) = context.dataStore.edit { p ->
        val list = (parseProfiles(p[Keys.TTS_PROFILES]) ?: listOf(legacyProfile(p))).toMutableList()
        if (list.size <= 1) return@edit // 至少留一套，否则没有生效配置
        list.removeAll { it.id == id }
        p[Keys.TTS_PROFILES] = profileJson.encodeToString(list)
        if (p[Keys.TTS_ACTIVE_PROFILE_ID] == id) p[Keys.TTS_ACTIVE_PROFILE_ID] = list.first().id
    }

    suspend fun setActiveTtsProfile(id: String) = context.dataStore.edit { p ->
        p[Keys.TTS_ACTIVE_PROFILE_ID] = id
    }

    // —— 以下单项 getter/setter 改为读写「当前生效配置」，保留旧 API 名，调用方无需改 ——
    /** 朗读引擎，默认系统 TTS。system / network / local */
    val ttsEngine: Flow<String> = activeTtsProfile.map { it.engine }
    suspend fun setTtsEngine(v: String) = updateActive { it.copy(engine = v) }
    val ttsApiKey: Flow<String> = activeTtsProfile.map { it.apiKey }
    suspend fun setTtsApiKey(v: String) = updateActive { it.copy(apiKey = v) }
    val ttsProvider: Flow<String> = activeTtsProfile.map { it.providerId }
    suspend fun setTtsProvider(v: String) = updateActive { it.copy(providerId = v) }
    val ttsBaseUrl: Flow<String> = activeTtsProfile.map { it.baseUrl }
    suspend fun setTtsBaseUrl(v: String) = updateActive { it.copy(baseUrl = v) }
    val ttsModel: Flow<String> = activeTtsProfile.map { it.model }
    suspend fun setTtsModel(v: String) = updateActive { it.copy(model = v) }
    val ttsProtocol: Flow<String> = activeTtsProfile.map { it.protocol }
    suspend fun setTtsProtocol(v: String) = updateActive { it.copy(protocol = v) }
    val ttsAuthMode: Flow<String> = activeTtsProfile.map { it.authMode }
    suspend fun setTtsAuthMode(v: String) = updateActive { it.copy(authMode = v) }

    /** 切换预设：清掉上一家的地址/模型覆盖，并补上这一家的默认音色，避免跨服务串参数。 */
    suspend fun applyTtsPreset(id: String) {
        val preset = com.yg.comic.tts.NetworkTtsRegistry.preset(id)
        updateActive {
            it.copy(
                providerId = id,
                baseUrl = "",
                model = "",
                protocol = "",
                authMode = preset.authMode,
                voice = preset.defaultVoice.ifBlank { preset.voices.firstOrNull()?.id ?: it.voice },
                style = "",
                format = preset.defaultFormat,
            )
        }
    }
    val ttsVoice: Flow<String> = activeTtsProfile.map { it.voice }
    suspend fun setTtsVoice(v: String) = updateActive { it.copy(voice = v) }
    val ttsStyle: Flow<String> = activeTtsProfile.map { it.style }
    suspend fun setTtsStyle(v: String) = updateActive { it.copy(style = v) }
    val ttsFormat: Flow<String> = activeTtsProfile.map { it.format }
    suspend fun setTtsFormat(v: String) = updateActive { it.copy(format = v) }
    val ttsVolume: Flow<Float> = activeTtsProfile.map { it.volume }
    suspend fun setTtsVolume(v: Float) = updateActive { it.copy(volume = v) }
    val ttsCacheSegments: Flow<Int> = activeTtsProfile.map { it.cacheSegments }
    suspend fun setTtsCacheSegments(v: Int) = updateActive { it.copy(cacheSegments = v) }
    /** 朗读语速纳入配置，随配置一起保存。 */
    val ttsRate: Flow<Float> = activeTtsProfile.map { it.rate }
    suspend fun setTtsRate(v: Float) = updateActive { it.copy(rate = v) }

    // ===== 目录智能排序 =====
    /** 默认关=false=按书源原始顺序；开=true=按章号理顺（第一章在前），仅影响目录展示/点选映射。 */
    val smartTocSort: Flow<Boolean> = context.dataStore.data.map { it[Keys.SMART_TOC_SORT] ?: false }
    suspend fun setSmartTocSort(v: Boolean) = context.dataStore.edit { it[Keys.SMART_TOC_SORT] = v }

    // ===== 369 歌词页特效 =====
    /** 歌词页当前特效（11 选 1，持久化）。键值见 com.yg.comic.music.lyrics.LyricEffects。 */
    val lyricEffect: Flow<String> = context.dataStore.data.map { it[Keys.LYRIC_EFFECT] ?: "classic" }
    suspend fun setLyricEffect(v: String) = context.dataStore.edit { it[Keys.LYRIC_EFFECT] = v }

    // ===== 373 歌词时间校准 =====
    /** 歌词整体时间偏移（毫秒，正数=歌词晚点出/晚点亮，负数=提前）。范围 -10000..10000。 */
    val lyricOffsetMs: Flow<Long> = context.dataStore.data.map { (it[Keys.LYRIC_OFFSET_MS] ?: 0L).coerceIn(-10000L, 10000L) }
    suspend fun setLyricOffsetMs(value: Long) = context.dataStore.edit {
        it[Keys.LYRIC_OFFSET_MS] = value.coerceIn(-10000L, 10000L)
    }
}
