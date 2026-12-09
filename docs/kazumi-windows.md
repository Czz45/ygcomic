# 番剧规则仓库：使用与验收

「书源 → 番剧 → 规则仓库」默认列出 KazumiRules。点某个仓库或点刷新才请求该仓库；底部「＋ 添加仓库」接受同格式的 HTTPS `index.json` 地址，成功预览后逐条选装。加入后留在仓库页，选中项显示「已加入」。回到书源的番剧页可逐条启停、删除。安装更多规则时不会覆盖已安装的同名规则，每个仓库的规则独立保存；最多启用两条 Kazumi 规则。原来单独导入的 PeerTube/目录源和观看进度不受影响。

只兼容公开静态 GET/XPath 搜索与选集、直接可播放的 HTTPS MP4。API/POST 规则、动态播放器、反爬配置、登录、DRM、HLS 和不支持的 XPath 不会被当成可播。没有足够身份依据时，不跨规则合并番剧或切到另一集。选装规则前只读列表，不预装任何规则或片源。

## Windows 复跑

在 YGComic 根目录执行。FFmpeg 在 PATH 中时可省第一行。

```powershell
$env:ANIME_FFMPEG = python -c 'import imageio_ffmpeg; print(imageio_ffmpeg.get_ffmpeg_exe())'
if ($env:HTTPS_PROXY) { $env:ANIME_HTTPS_PROXY = $env:HTTPS_PROXY }
$fixture = Join-Path $env:USERPROFILE '.dsh\im\yg-kazumi-licensed-fixture.json'
cargo run --locked --offline --manifest-path rust/anime-engine/Cargo.toml --bin anime-smoke -- --kazumi-index
cargo run --locked --offline --manifest-path rust/anime-engine/Cargo.toml --bin anime-smoke -- --kazumi-fixture $fixture 'Caminandes 3' 1 60000
```

- 官方索引：实际请求了 KazumiRules 的 HTTPS 索引，本次返回 18 条，无预装。`awaiting_rule_validation` 仅表示索引上的播放器标志未排除，**不是**可播放数。
- 受控验收：外置 JSON 提供受控仓库索引、规则、搜索结果、目录和单集 HTML，经正式 Rust 引擎预览、选装并重新读取安装状态。从 HTML 解析出 Blender Studio 的 CC BY 4.0 片源 [Caminandes 3: Llamigos](https://video.blender.org/w/23f3ef79-15dc-44c5-aa45-cf92e78a4509)，实际解码 H.264 1280×720，开始帧为 0 毫秒，恢复帧为 60000 毫秒。这里的 `1` 指受控目录的第一条，不表示原片第 1 集。测试夹具不是可导入仓库；只有视频是线上内容，未访问官方规则所指向的播放站。
- [旧双源验收](anime-windows.md)已复跑：逐个导入显示 1→2，两路均出画；主源模拟失败，第二路在同一集的 60000 毫秒出画。

## 本机构建

```powershell
cargo test --locked --offline --manifest-path rust/anime-engine/Cargo.toml
.\rust\anime-engine\build-android.ps1
& "$env:USERPROFILE\gradle-9.3.1\bin\gradle.bat" --offline --max-workers=4 :app:compileDebugKotlin :app:testDebugUnitTest :app:checkReleaseDuplicateClasses --console=plain
```

本轮无真机/模拟器、版本变更或发布。没有对官方 18 条规则逐站做播放验收。
