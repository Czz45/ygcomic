# YGComic Desktop（PC 预览版 0.2.0-preview）

Windows 原生桌面端的最小可用版本，与 Android 端放在同一仓库并已并入根 Gradle 构建（`:desktop` 子模块），随主项目一起配置与检查；公共界面与自适应宽度规则从 `:shared` 模块共用。

> 当前阶段只上传源码，不发布安装包 / Release。

## 已实现（最小闭环）

- **资源库**：书架网格、阅读进度保存、全部 / 小说 / 音乐分类、移除藏书
- **找书 + 小说阅读**：内置 Legado 书源聚合搜索 → 详情 → 目录 → 正文，章节上一章 / 下一章、字号调节、进度自动保存
- **本地音乐**：选择音乐文件夹导入（mp3 / flac / wav / m4a / aac / ogg / opus）、播放 / 暂停 / 上一首 / 下一首 / 进度拖动、播完最后一首自动回到第一首
- **设置**：Rust 引擎状态与 DLL 路径、数据目录、已接入书源列表、当前范围说明
- **关于**：与 Android 共用 `:shared` 的澎湃风格彩虹渐变页（项目信息、参考与移植项目、主要开源依赖）
- **自适应布局**：使用 `:shared` 的统一宽度断点（Compact < 600dp、Medium 600–839dp、Expanded ≥ 840dp）；宽屏显示左侧栏，窗口拉窄自动切到底部标签栏，与平板共用同一套规则；宽页面内容限宽居中

## 还没做

- 酷狗概念版在线曲库 / 扫码登录 / 歌词 / 下载
- 漫画、番剧、短剧、听书
- 自定义书源导入、Windows 安装包打包

## 架构

| 层 | 实现 |
| --- | --- |
| 界面 | Kotlin + Compose Multiplatform Desktop 1.13.0 + Miuix Desktop 0.9.5-rc02 |
| 共用层 | 根目录 `:shared`（Kotlin Multiplatform：Android + Desktop），先承载统一宽度断点 `AppWidth` 与彩虹关于页 `SharedAboutScreen` |
| 书源引擎 | 直接复用仓库 `rust/source-engine`，编译为 Windows `source_engine.dll`，沿用原有 `Java_com_yg_comic_source_SourceEngine_*` JNI 导出 |
| 书源数据 | 复用 Android 端 `app/src/main/assets/community_verified_sources.json`，构建时自动拷入桌面资源 |
| 音频播放 | JavaFX Media（Windows 解码） |
| 本地存储 | `~/.ygcomic-desktop/library.json`（书目、进度、曲库） |
| 封面加载 | `java.net.http` + Skia 解码，内存缓存 |

Rust 引擎的 JNI 符号、包名（`com.yg.comic.source.SourceEngine`）与 Android 端保持一致，桌面端只替换了动态库加载方式，因此 `source-engine` 现有源码不需要为 PC 另写一套接口。

## 环境要求

- Windows 10/11 x64
- JDK 21
- Rust 工具链（`cargo`，MSVC 工具链）
- Gradle 9.3.1（或更高，能运行本项目构建脚本即可）
- 首次构建需要联网下载 Gradle 依赖和 Cargo 依赖

## 运行

在仓库根目录执行（`:desktop` 已并入根构建）：

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'
gradle :desktop:run
```

Gradle 会自动执行 `cargo build --release` 编译 Rust 引擎并拷入资源，然后启动桌面窗口。

如果书源访问需要本机代理，Rust 引擎支持通过环境变量指定（不设置则直连）：

```powershell
$env:YG_PROXY = 'http://127.0.0.1:17891'
$env:YG_TIMEOUT_SECS = '20'
gradle run
```

## 无窗口冒烟测试

```powershell
gradle :desktop:smoke         # 只验证 DLL 加载 + 内置书源数量
gradle :desktop:smokeSearch   # 真实聚合搜索「斗罗大陆」，并尝试拉取第一本的详情/目录/第一章正文
```

## 数据位置

- 书目与曲库：`%USERPROFILE%\.ygcomic-desktop\library.json`
- 解压出的引擎 DLL：`%USERPROFILE%\.ygcomic-desktop\native\source_engine.dll`

## 目录结构

```
desktop/
├─ build.gradle.kts
├─ settings.gradle.kts
├─ src/main/kotlin/
│  ├─ com/yg/comic/source/SourceEngine.kt     # JNI 绑定 + Windows DLL 加载
│  └─ com/yg/desktop/
│     ├─ Main.kt                              # 窗口入口 / --smoke 冒烟入口
│     ├─ AppState.kt                          # 页面导航、搜索、阅读、曲库状态
│     ├─ data/                                # 书源读取、Rust 调用封装、JSON 存储、封面加载
│     ├─ model/                               # 数据模型
│     ├─ music/                               # 文件夹扫描 + JavaFX 播放器
│     └─ ui/                                  # 资源库、找书、阅读器、音乐、设置
└─ src/main/resources/                        # 仅放静态资源，DLL 与书源由 Gradle 生成拷贝
```

## 后续计划

1. 补酷狗概念版在线搜索 / 登录 token / 歌词 / 下载
2. 补漫画、番剧、短剧、听书模块
3. 抽平台抽象层、接 SQLite，接入 jpackage 打包 MSI / 免安装 exe