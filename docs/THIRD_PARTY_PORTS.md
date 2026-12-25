# 第三方开源移植与版权说明

## 「流光」歌词舞台 + 星河粒子镜头背景（375 / 376 直接移植版）

- **来源仓库**：`https://github.com/ShaoZhige/Mineradio-paused`（分支 `Tauri`，维护延续版 v3.3.0；仓库整体 GPL-3.0）
- **许可证**：**AGPL-3.0**（`docs/THIRD_PARTY_PORTS.md:185-217` 明确「流光」/「商籁」以 AGPL-3.0 提供，视觉语言、镜头模型与时序参数源自 `chthollyphile/folia-major` 0.7.27，commit `77d52a3168ab2608174d2e5ad6d51b7bc8befd11`，未复制 Folia 上游源码、shader、字体或资产）
- **原版文件（除 378 的星河可见性修复外未改动视觉代码）**：
  - `app/src/main/assets/liuguang/js/16-folia-classic-lyrics.js` ← `public/js/modules/02-visual/16-folia-classic-lyrics.js`（AGPL-3.0，镜头模型、逐词三态、时序、光环）
  - `app/src/main/assets/liuguang/js/17-cjk-word-segmenter.js` ← `public/js/modules/02-visual/17-cjk-word-segmenter.js`（jieba 词典 DAG 中文按词分词）
  - `app/src/main/assets/liuguang/js/03-lyrics-star-river.js` ← `public/js/modules/02-visual/03-lyrics-star-river.js`（5 泳道星河粒子 WebGL 着色器；378 为 Three.js r128 补零值 `position` 占位属性，并在竖屏/窄屏按相机可见范围调整星河宽高，着色器与逐词高光/节拍逻辑未改）
  - `app/src/main/assets/liuguang/css/lyrics.css` ← `public/css/lyrics.css`（`#folia-classic-lyrics` 全部样式与关键帧）
  - `app/src/main/assets/liuguang/vendor/three.r128.min.js`（Three.js r128，MIT）
  - `app/src/main/assets/liuguang/vendor/jieba-dict.txt.gz`（精简 jieba 词典，MIT）
- **宿主胶水（仅环境/数据投递，不含任何视觉效果）**：
  - `app/src/main/assets/liuguang/index.html`、`js/host-shim.js`、`js/host-boot.js`
  - `app/src/main/java/com/yg/comic/music/lyrics/StageLiuguangWebView.kt`（Compose `AndroidView` + `WebViewAssetLoader` + JS Bridge，喂原版 `lyricsLines`/`getPlaybackCurrentSeconds`/`stageLyricIndexForSeconds`/`stageLyrics.palette`）
- **注册入口**：`LyricEffects.kt` `LIUGUANG("liuguang", "流光", ...)` + `LyricsScreen.kt:425` `LiuguangPortStage(...)`
- **实现范围与诚实说明**：
  - 376 版已删除 375 的 Compose 近似实现（`StageLiuguang.kt`），改为 WebView 原版渲染页，逐词发光/扫光、随机机位、换行镜头过渡、星河粒子着色器均 1:1 原版执行。
  - 原版 `fx` 全局取值器默认参数与原版一致（glow strength 0.28、motion float、字距 0、镜头缩放 1），未接 FX 面板的自定义滑杆与 smooth/glass/shine/glitch 变体；星河粒子不接原版运行时画质预算/深度省电模块，按屏幕面积缩放基础粒子数（380 起基准 1800 × 0.9–1.35，竖屏约 1620 颗）。
  - 378 排查确认：Three.js r128 会跳过缺少 `position` 属性的几何体（`renderer.info.render.calls` 恒为 0），且竖屏窄视野下原版桌面宽度会把星河裁掉大半、透明度在暗底上过淡；现已补占位属性、按视野宽高自适应并提高点径/透明度下限，WebGL 失败时另有原生 Canvas 星河降级。
  - 未搬原版 WebGL 歌词网格粒子聚字（`12/13/14` 模块）与封面粒子晶格（`00` 模块）：「流光」在 16 JS 中通过 `hideStageWebglLyrics(true)` 隐藏 WebGL 歌词组，因此 376–379 仅依赖 `03-lyrics-star-river.js` 星河背景。
  - 380 补回用户期待的「粒子组成歌词」：确认 Folia 原版「流光」本身是 DOM 文字、不含粒子组字，因此在现有 Three.js 舞台新增 `js/18-particle-lyrics.js`——对当前行做折行（≤5 字单行、长句按词/中点折 2–3 行），128px 粗体 Canvas 逐字采样，均匀抽取 1900–5200 个点，用 `THREE.Points` + 自定义着色器先旋转散开、再飞入聚成字形，按逐词时间以「已唱高亮白 / 未唱青色」逐字填充，换行时旧字旋转散开并释放；粒子未就绪或报错时自动移除 `pl-particle-on`，回退到原 DOM 文字层（译文层始终保留）。渲染倍率上限提到 2.0 保证粒子字清晰。
  - 380 另修复本地 LRC 错配：`歌手 - 歌名` 文件名此前会被截断为 `歌手`，导致《发如雪》命中《晴天》《稻香》；现保留完整两段、仅允许「单段落在多段中且不是歌手名」的宽松命中，缓存 key 改 SHA-256 并校验 `trackUri`，旧缓存自动作废。
  - WebView 承载需要 JavaScript 与 `androidx.webkit:webkit`（项目已有依赖，未新增第三方依赖）。

AGPL-3.0 全文见 Mineradio-paused 仓库 `docs/licenses/AGPL-3.0.txt`。
