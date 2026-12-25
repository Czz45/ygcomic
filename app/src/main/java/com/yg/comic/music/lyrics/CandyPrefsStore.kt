package com.yg.comic.music.lyrics

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * 374：Zilux2 CANDY「糖果飞行」便捷设置持久化（candy_prefs）。
 * 默认值对齐 Zilux2 candySettings.ts 与 mode=25「果汁对话」。
 */
data class CandyPrefs(
    val layout: Int = 25,          // 0=自动轮换，24..39=原版 edition 编号
    val palette: Int = -1,         // -1=自动，0..3=固定组，4=跟随封面
    val reveal: Int = 0,           // 0=自动混合，1=逐词，2=逐字母
    val style: Int = 0,            // 0=自动编排，1..8=入场风格
    val hold: Int = 0,             // 0=自动轮换，1..5=长音动作
    val spring: Float = 1f,
    val jelly: Float = 1f,
    val levity: Float = 1f,
    val flightSpeed: Float = 0.8f,
    val travel: Long = 1050L,
    val splitChance: Float = 0.55f,
    val showTranslation: Boolean = true,
    val showJewels: Boolean = true,
    val maxParts: Int = 3,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("layout", layout); put("palette", palette); put("reveal", reveal)
        put("style", style); put("hold", hold)
        put("spring", spring.toDouble()); put("jelly", jelly.toDouble())
        put("levity", levity.toDouble()); put("flightSpeed", flightSpeed.toDouble())
        put("travel", travel); put("splitChance", splitChance.toDouble())
        put("showTranslation", showTranslation); put("showJewels", showJewels)
        put("maxParts", maxParts)
    }

    companion object {
        fun fromJson(o: JSONObject): CandyPrefs = CandyPrefs(
            layout = o.optInt("layout", 25),
            palette = o.optInt("palette", -1),
            reveal = o.optInt("reveal", 0),
            style = o.optInt("style", 0),
            hold = o.optInt("hold", 0),
            spring = o.optDouble("spring", 1.0).toFloat().coerceIn(0f, 1.5f),
            jelly = o.optDouble("jelly", 1.0).toFloat().coerceIn(0f, 1.5f),
            levity = o.optDouble("levity", 1.0).toFloat().coerceIn(0f, 1.5f),
            flightSpeed = o.optDouble("flightSpeed", 0.8).toFloat().coerceIn(0.55f, 1.2f),
            travel = o.optLong("travel", 1050L).coerceIn(450L, 1550L),
            splitChance = o.optDouble("splitChance", 0.55).toFloat().coerceIn(0f, 1f),
            showTranslation = o.optBoolean("showTranslation", true),
            showJewels = o.optBoolean("showJewels", true),
            maxParts = o.optInt("maxParts", 3).coerceIn(2, 5),
        )
    }
}

class CandyPrefsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("candy_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<CandyPrefs> = _state.asStateFlow()

    private fun load(): CandyPrefs {
        val raw = prefs.getString("settings", null) ?: return CandyPrefs()
        return runCatching { CandyPrefs.fromJson(JSONObject(raw)) }.getOrDefault(CandyPrefs())
    }

    fun update(transform: (CandyPrefs) -> CandyPrefs) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit().putString("settings", next.toJson().toString()).apply()
    }
}
