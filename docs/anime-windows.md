# 番剧双源验收与交接

## Windows 实源门槛

在 YGComic 根目录执行。需要 Rust/Cargo 和 FFmpeg（支持 HTTPS、MP4 和 H.264）。在这台 Windows 机器上，现有 `imageio_ffmpeg` 可提供 FFmpeg；若网络需要代理，只在本次进程内沿用已配置的 HTTPS 代理，Rust 仍验证 TLS：

```powershell
$env:ANIME_FFMPEG = python -c 'import imageio_ffmpeg; print(imageio_ffmpeg.get_ffmpeg_exe())'
if ($env:HTTPS_PROXY) { $env:ANIME_HTTPS_PROXY = $env:HTTPS_PROXY }
$sources = Join-Path $env:USERPROFILE '.dsh\im\yg253-sources-a46d3'
cargo test --locked --offline --manifest-path rust/anime-engine/Cargo.toml
cargo run --locked --offline --manifest-path rust/anime-engine/Cargo.toml --bin anime-smoke -- --merge (Join-Path $sources 'anime-blender.json') (Join-Path $sources 'anime-cemea.json') 'Caminandes 3' 1 3 60000
```

如 FFmpeg 已在 PATH，可省去第一行。`--offline` 只约束 Cargo 下载依赖，运行的番剧引擎仍访问两个 HTTPS 源。`--merge` 逐个导入两份单源文件，确认打印 `first_import_sources=1 second_import_sources=2`，其余参数是搜索词、季号、集号、验收进度（毫秒）。原双源配置仍可用原命令（省去 `--merge`，只传一个配置文件）。外置样例为 Blender Studio 开源动画，请保留作品和作者署名；APK 和源码不附真实源配置。

验收输出应包含两个 `source=... video=... decoded_pts_ms=0`，第一源的 `playback_blocked_by_local_decoder`，以及第二源同集 `requested_ms=60000 decoded_pts_ms=60000`。两路候选从公共 API 真正搜索及取详情后得到，FFmpeg 各解码一帧；工具仅在本地禁掉第一路尝试的 HTTPS，收到该尝试的失败后，再由 Rust 选下一候选并检查实际解码帧的时间。最后才打印 `LIVE CATALOG GATE PASS`。单独用媒体直链或 `--media-only` 不等价；非零退出不算通过。

## 导入配置

Android 在「首页 → 番剧 → 导入番剧源」每次选一份 UTF-8 JSON，先后导入两份；已配置数量应先到 1、再到 2。重复导入只更新相同 `id`，坏文件或添加第三个不同 `id` 会保留之前两条。旧版双源包同样可以导入。`version` 固定为 `1`，`sources` 每份为 1 或 2 项，`id` 唯一，整个配置最高 2 MiB。公开包不含默认源。此例仅示意单个源的字段，实源验证用独立地址及同集媒体：

```json
{
  "version": 1,
  "sources": [
    {
      "id": "studio-a",
      "name": "Studio A",
      "kind": "peertube",
      "base_url": "https://studio-a.example",
      "shows": [{
        "id": "local-series",
        "title": "Series title",
        "season": 1,
        "external_id": "studio:series",
        "aliases": ["Another title"],
        "episodes": [{
          "video_id": "00000000-0000-4000-8000-000000000001",
          "number": 3,
          "title": "Episode title",
          "match_id": "studio:episode-3"
        }]
      }]
    }
  ]
}
```

- `peertube`：`base_url` 是 HTTPS 站点，不带路径；列出该源公开视频的 UUID。只展示配置中映射且真实 API 搜到的条目，再查公开详情获取 MP4，优先 720p。同一作品/季跨源共用 `external_id` 和 `season`，同一剪辑版的单集共用 `match_id` 和 `number`；各源的 `video_id` 可以不同。没确认相同，就留空共同 ID。标题相似不会触发合并。搜索以各站 API 返回为准，配置不是任意视频的通用网站解析器。
- `https_catalog`：将 `base_url` 和 `shows` 换成一个 `url`，指向 HTTPS JSON `{ "version": 1, "shows": [...] }`。`shows`/`episodes` 同上，但单集的 `video_id` 换成源内 `id` 与 HTTPS `media_url`。
- `inline_catalog`：无需 `url`，把同样的 `shows` 放在该源内；它可用于定向验证，但不能作为实源门槛。首版验证的是渐进式 MP4（推荐 H.264/AAC），没有 HLS、登录或 DRM。

## Android 构建与文件

```powershell
.\rust\anime-engine\build-android.ps1
& "$env:USERPROFILE\gradle-9.3.1\bin\gradle.bat" --offline --max-workers=4 :app:compileDebugKotlin :app:testDebugUnitTest :app:checkReleaseDuplicateClasses --console=plain
```

- [Rust 引擎](../rust/anime-engine/)：源搜索、同季同集合并、选源、保存进度、JSON/JNI 协议、Windows 验收工具与测试。
- [Android 桥接和状态](../app/src/main/java/com/yg/comic/anime/)：[播放页和列表](../app/src/main/java/com/yg/comic/ui/anime/)、[文案](../app/src/main/res/values/strings_anime.xml)、[首页入口](../app/src/main/java/com/yg/comic/ui/home/HomeScreen.kt)、[JVM 测试](../app/src/test/java/com/yg/comic/anime/)。构建接线另涉及 `app/build.gradle.kts`、`gradle/libs.versions.toml` 和 `app/proguard-rules.pro`。
- JNI 脚本生成 `app/src/main/jniLibs/{arm64-v8a,x86_64}/libyg_anime_engine.so`，检查 JNI 导出与 16 KiB ELF LOAD 对齐。务必在同版本源码构建一次。正式签包前按项目规矩剔除内置书源资产，番剧测试 JSON 单独交付。

Android 编译和 JVM 测试不等于真机解码验收。远程 Android 验收：逐份导入，搜 `Caminandes 3`，进选集后点「加入书架」；现有书架筛选「番剧」打开同一季。播放第 3 集，拖到约 1:00 后切另一来源，退出再从书架打开「继续观看」核对进度；测试「移出书架」不影响已保存的观看进度。
