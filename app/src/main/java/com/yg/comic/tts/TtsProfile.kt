package com.yg.comic.tts

import kotlinx.serialization.Serializable

/**
 * 一套可保存的朗读配置。多套配置存在 DataStore 里，用户可为不同书/不同场景各存一套
 * （各自 API Key、音色、风格、语速等），用的时候在朗读设置页选一套作为当前生效配置。
 *
 * 语速在早期版本只是当场内存值、没落盘；从多配置改造起纳入 profile，随配置一起保存。
 */
@Serializable
data class TtsProfile(
    val id: String = "",
    val name: String = "默认配置",
    /** system=系统TTS / network=网络TTS / local=本地大模型(预留占位) */
    val engine: String = "system",
    /** 网络 TTS 服务商/预设 id，对应 NetworkTtsRegistry.presets；custom=自定义 */
    val providerId: String = "mimo",
    /** 服务地址（完整 endpoint）；留空则用预设内置的地址 */
    val baseUrl: String = "",
    /** 模型名；留空则用预设内置的模型 */
    val model: String = "",
    /** 接口协议：speech=OpenAI /v1/audio/speech 二进制音频；chat=chat/completions 返回 base64 音频 */
    val protocol: String = "",
    /** 认证方式：bearer / api-key / x-api-key / none */
    val authMode: String = "bearer",
    /** 用户自行填入，存 DataStore，代码里绝不硬编码 */
    val apiKey: String = "",
    val voice: String = "Chloe",
    val style: String = "",
    val format: String = "wav",
    val volume: Float = 1f,
    /** -1=不缓存 / 0=全缓存 / >0=缓存前 N 段 */
    val cacheSegments: Int = -1,
    /** 朗读语速，系统走 setSpeechRate，网络走风格指令近似 */
    val rate: Float = 1.0f,
)
