package com.yg.comic.shared.ui.about

/** 关于页展示的项目条目。 */
data class AboutProject(
    val name: String,
    val desc: String,
    val url: String,
)

const val YGCOMIC_REPO_URL = "https://github.com/Czz45/ygcomic"

/** 用到的开源项目与参考项目（来源/许可详见仓库 docs/THIRD_PARTY_PORTS.md 与 THIRD_PARTY_NOTICES.md）。 */
val referencedProjects: List<AboutProject> = listOf(
    AboutProject(
        "Miuix",
        "界面组件与澎湃风格主题（Android / Desktop）",
        "https://github.com/miuix-kotlin-multiplatform/miuix",
    ),
    AboutProject(
        "阅读 Legado",
        "书源规则、替换净化与备份导入兼容参考",
        "https://github.com/gedoor/legado",
    ),
    AboutProject(
        "Folia / Mineradio-paused",
        "歌词舞台视觉、星河粒子与「流光」移植来源",
        "https://github.com/ShaoZhige/Mineradio-paused",
    ),
    AboutProject(
        "folia-major",
        "Folia 浮名 / 心象 / 群唱 / 云阶四主题原版核心",
        "https://github.com/chthollyphile/folia-major",
    ),
    AboutProject(
        "openhongguo",
        "红果短剧剧集详情与官方 CDN 播放地址 SDK（Apache-2.0）",
        "https://github.com/beilunyang/openhongguo",
    ),
    AboutProject(
        "KuGouMusicApi",
        "酷狗概念版协议、签名与接口参考（MIT）",
        "https://github.com/MakcRe/KuGouMusicApi",
    ),
    AboutProject(
        "KGM-AUTO-CHECKIN",
        "酷狗每日听歌领取 VIP 流程参考（MIT）",
        "https://github.com/qfmc7040/KGM-AUTO-CHECKIN",
    ),
    AboutProject(
        "Kazumi",
        "番剧规则解析与播放器思路参考",
        "https://github.com/Predidit/Kazumi",
    ),
    AboutProject(
        "Mihon",
        "漫画扩展与书源管理参考",
        "https://github.com/mihonapp/mihon",
    ),
)

/** 主要开源依赖。 */
val dependencyProjects: List<AboutProject> = listOf(
    AboutProject(
        "Jetpack Compose / AndroidX",
        "声明式界面、生命周期、Navigation、WorkManager",
        "https://github.com/androidx/androidx",
    ),
    AboutProject(
        "Android Media3",
        "ExoPlayer / HLS 视频播放与流媒体解密",
        "https://github.com/androidx/media",
    ),
    AboutProject(
        "OkHttp",
        "网络请求、书源抓取与流式下载",
        "https://github.com/square/okhttp",
    ),
    AboutProject(
        "Coil",
        "封面与图片加载",
        "https://github.com/coil-kt/coil",
    ),
    AboutProject(
        "kotlinx.serialization",
        "JSON / Protobuf 编解码",
        "https://github.com/Kotlin/kotlinx.serialization",
    ),
    AboutProject(
        "Three.js",
        "流光歌词星河粒子 WebGL 渲染（MIT）",
        "https://github.com/mrdoob/three.js",
    ),
    AboutProject(
        "jieba",
        "中文按词分词词典（MIT）",
        "https://github.com/fxsjy/jieba",
    ),
    AboutProject(
        "ZXing",
        "酷狗扫码登录二维码兜底生成（Apache-2.0）",
        "https://github.com/zxing/zxing",
    ),
    AboutProject(
        "jsoup / zip4j / junrar",
        "HTML 解析与漫画压缩包导入",
        "https://jsoup.org/",
    ),
)