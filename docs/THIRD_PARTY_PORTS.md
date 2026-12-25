# 第三方开源移植与版权说明

## 「流光」歌词舞台 + 星河粒子镜头背景（375）

- **来源仓库**：`https://github.com/ShaoZhige/Mineradio-paused`（分支 `Tauri`，维护延续版 v3.3.0；仓库整体 GPL-3.0）
- **许可证**：**AGPL-3.0**（`docs/THIRD_PARTY_PORTS.md:185-217` 明确「流光」/「商籁」以 AGPL-3.0 提供，视觉语言、镜头模型与时序参数源自 `chthollyphile/folia-major` 0.7.27，commit `77d52a3168ab2608174d2e5ad6d51b7bc8befd11`，未复制上游源码、shader、字体或资产）
- **参考文件**：
  - `public/js/modules/02-visual/16-folia-classic-lyrics.js`（「流光」镜头模型、逐词三态、时序）
  - `public/js/modules/02-visual/17-cjk-word-segmenter.js`（中文按词分词规则）
  - `public/js/modules/02-visual/03-lyrics-star-river.js`（5 泳道星河粒子镜头背景）
  - `public/css/lyrics.css` `#folia-classic-lyrics`（发光、光环、浮动与入场/退场参数）
- **移植实现**：`app/src/main/java/com/yg/comic/music/lyrics/StageLiuguang.kt`
- **注册入口**：`LyricEffects.kt` `LIUGUANG("liuguang", "流光", ...)` + `LyricsScreen.kt` `LyricsStageHost`
- **实现范围与诚实说明**：
  - 原生 Compose Canvas + Android Paint 实现，无 WebView、无新增第三方依赖。
  - 分词移植词典最大匹配、虚词/空白/标点吸附与相邻非虚词单字合并规则；**未附带 `jieba-dict.txt.gz` 全量词典**，改用精简常用词表，长尾词汇退化为单字合并规则。
  - 星河粒子移植 5 泳道流、曲线/呼吸/闪烁、透视缩放与加色混合；粒子数按屏幕面积缩放（140–560），扁平 FloatArray 缓存，帧内零对象分配；**未实现** WebGL 歌词网格粒子聚字（`12/13/14` 模块）与封面粒子晶格（`00` 模块）。
  - 未实现 FX 面板的自定义镜头缩放/倾角/字距/动效变体（smooth/glass/shine/glitch）与 `prefers-reduced-motion` 自动检测，使用原版默认参数。

AGPL-3.0 全文见 Mineradio-paused 仓库 `docs/licenses/AGPL-3.0.txt`。
