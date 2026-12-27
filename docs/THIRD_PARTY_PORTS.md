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

## Folia 前排主题与「流光」粒子打散重组（381 新增）

- **来源与许可**：视觉语言参考 `chthollyphile/folia-major`（AGPL-3.0）公开仓库的 README/预览图与主题特征，以及 Mineradio-paused（AGPL-3.0）的「流光」舞台桥接；**未复制 Folia 上游 `src/components/visualizer/{fume,cadenza,cappella,partita}` 源码、组件或头像资源**，新增主题的 DOM/CSS/JS 为 YGComic 独立实现。
- **新增文件**：
  - `app/src/main/assets/liuguang/js/19-folia-themes.js`、`app/src/main/assets/liuguang/css/folia-themes.css`：在同一个 WebView 舞台、同一份歌词数据与封面调色板上实现 Folia 前排 4 个主题——
    - 浮名 `fume`：文章/杂志版面，hero/body 段落，镜头推近当前句块，相邻虚化；
    - 心象 `cadenza`：散字如云，逐字从外侧模糊收拢，旧句漂远淡出，当前词高亮；
    - 群唱 `cappella`：聊天气泡栈，左右交替头像、时间戳、当前句气泡放大与逐词点亮；
    - 云阶 `partita`：一行拆 1–3 个阶梯 chunk，左右发光引导线与步号，弹簧横移入场，上一句保留残影；
    - 主题不写新歌词逻辑，歌词行/词时间、译文、封面调色板与 `?style=` 切换仍走 `host-shim.js`/`host-boot.js`/`StageLiuguangWebView.kt`。
  - `LyricEffects.kt` 新增 `FOLIA_FUME/FOLIA_CADENZA/FOLIA_CAPPELLA/FOLIA_PARTITA`（特效枚举 18 → 22）；`LyricsScreen.kt` 四个新分支统一进入 `LiuguangPortStage(style=..., styleLabel=...)`；`StageLiuguangWebView.kt` 增加 `style` 白名单（`classic/fume/cadenza/cappella/partita`）、舞台 URL `?style=`、`setTrackInfo(title, artist)` 与按主题的不可用文案。
- **「流光」粒子歌词 381 重写**（`js/18-particle-lyrics.js`）：
  - 不再使用 380「旧句散开销毁 + 新句新建点云」的两套粒子；改为固定 `POOL_SIZE = 6400` 的单粒子池 `THREE.Points` + 单 `ShaderMaterial`。
  - 换句时把上一句字形坐标写入 `position`（起点），新句字形采样写入 `aTo` 终点；顶点着色器按 `aSeed` 错开延迟，沿 `smoothstep` 插值并叠加只存在于飞行中段（`sin(πt)`）的旋涡与 `aBurst` 径向甩出，最终 `t=1` 精确落回新句字形，形成连续的「字 → 打散 → 重组 → 再打散 → 再重组」。
  - 字形采样改为按字形像素面积计算等距网格（而不是随机抽像素），每行最多 4 字、最多 4 行的自动折行，128px Canvas 600 字重逐字采样；粒子像素尺度使用 `dpr * 0.84`（`host.uniforms.uPixel` 的 dpr×2.1 是星河专用，直接复用会糊成光团）；粒子颜色新旧进度按 `uMorph` 在旧句已唱进度与新句逐词进度间融合，换行不丢高亮。
  - 非 `classic` 样式时 18 号脚本自动隐藏该粒子池，由 `19-folia-themes.js` 接管舞台；Folia 原版「流光」仍是 DOM 文字（16 号脚本），本粒子组字为 YGComic 自有增强，不属于 Folia 原版视觉。

## 0.1.383 · Folia 前排四主题 React/Canvas 原版核心直搬

- **来源**：`chthollyphile/folia-major` v0.8.4 公开源码（`src/components/visualizer/{fume,cadenza,cappella,partita}` 及所依赖的 `VisualizerSubtitleOverlay`、`runtime`、`glowWord*`、`cjkSemanticLayout`、`utils/lyrics` 等），AGPL-3.0；本次**直接复制上游组件源码与内置头像/表情包资源**，替换 0.1.381 中独立重写的简化版 `19-folia-themes.js`（旧文件保留仅供未走 Folia 页面的兼容路径，四个 Folia 主题不再加载）。
- **构建方式**：独立工程 `C:\Users\Administrator\.dsh\im\folia-port`（Vite 8 + React 19 + Tailwind v4），将四个主题组件依赖的 2984 个模块打包为单文件 `app/src/main/assets/folia/assets/folia.js`（约 3.28 MB）与 `style.css`（约 247 KB），并原样拷贝 `avatar2-17.png`、`happy/love/normal/sleepy/vibe*.png` 内置资源；页面入口 `app/src/main/assets/folia/index.html`。
- **宿主适配范围（不改变四主题核心算法/排版/动画）**：
  - `src/components/visualizer/VisualizerShell.tsx`：仅保留原版全屏容器、字体栈与字重；去掉了 Folia 桌面播放器的背景层、返回按钮 chrome 与 Folium mod 舞台层。
  - `src/hooks/usePlayerBottomBarBottomPx.ts`：字幕底距改为竖屏 76px、横屏 24px（不接 Folia 底部播放栏 store）。
  - `src/components/visualizer/renderQuality/lyricRenderQualityPin.ts`：固定 Folia 默认渲染档位（scale 1、antialias auto）。
  - `src/components/visualizer/fume/fumeCamera.ts`：仅对 `<640px` 竖屏把活动行镜头目标高度从 64px 降到短边 9.5%（约 34–56px），避免 Folia 桌面版 64px 行高在手机竖屏把整句裁出屏幕；横屏/桌面公式不变。
  - `react-i18next` 使用最小本地桩（四主题只用到 `useTranslation().t`）；`localMetadataWorkerClient.ts` 置空（本地音乐库 worker 与歌词舞台无关）；`virtual:folia-locale-*` 用构建插件返回空对象；`@folia/folium-source-kit` 直接拷贝原包。
  - 歌词数据适配（`port/main.tsx`）：严格按 Folia `parserCore` 规则把 Kotlin 传来的 `t/duration/text/translation/words` 转成 Folia `Line/Word`；纯行 LRC 用原版 `estimateLrcLineEndTime` + `buildTimedWords`，逐词歌词以最后一个词结束为行尾；当前行用与原版 `findLatestActiveLineIndex` 相同的严格 `startTime <= t <= endTime` 判定，间奏不拖句；进度通过 Framer Motion `MotionValue` 驱动，桥接对象 `LiuguangBridge` 保持 `setLyrics/setPosition/setPlaying/setPalette/setTrackInfo/debugState` 不变。
- **原生接入**：`StageLiuguangWebView.kt` 的 `fume/cadenza/cappella/partita` 四种 style 加载 `assets/folia/index.html?style=...`，`classic` 仍加载原 `assets/liuguang/index.html`；`LiuguangPortStage`、特效枚举与桥数据 JSON 均未改。
- **缺失的外壳项（如实说明）**：Folia 桌面的全局背景层（`latent/monet/common` 等背景注册表，含 WebGL/paper shaders）、歌词视频层、桌面返回按钮与设置面板属于宿主外壳，本次未搬；页面用封面调色板生成暗色径向渐变底（与原版 `theme.backgroundColor` 同基调）。Cappella 默认使用 Folia 内置头像（未传 `coverUrl`）；音频能量由 WebView 侧温和呼吸脉冲模拟（旧舞台未向 WebView 传 FFT 数据）。

## 0.1.384 · Folia 原版背景层与封面桥接补齐

- **补齐 0.1.383 裁掉的外壳项**：
  - 背景层：在移植工程新增薄包装 `port/FoliaBackground.tsx`，直接调用上游六个背景渲染核心——隐现 `LatentBackground`（默认，封面取色点阵 + 流体 MeshGradient，随 `audioPower/audioBands` 响应）、通用 `GeometricBackground`、莫奈 `MonetBackgroundLayer`、漫游 `NomandBackgroundLayer`、空 `SoraBackground`、嵌入 `UrlBackgroundLayer`；不经过 `backgrounds/registry` 与设置面板，避免把 `react-window` 等桌面设置 UI 依赖拖进 WebView。浮名按上游 `entry.backgroundConfig` 默认关闭通用几何图形，由浮名自己的画布画背景物体。
  - 封面：`LiuguangBridge` 新增 `setCover(dataUrl)` 与 `setBackground(mode)`；原生 `LiuguangPortStage` 把 `StageCoverArt.crisp`（512px）在后台线程压成 JPEG data URL 传给 WebView，并写入 sticky 队列避免 ready 前丢失；群唱默认 `avatarSource='cover'` 现在真正使用封面裁切头像，隐现/莫奈/漫游背景也拿到真实封面色。
  - 深底色：`paletteJson` 增加 `deep`，主题 `backgroundColor` 使用原生封面调色板的 `deep`（旧版 `#09090b` 作为缺省兜底）。
  - 背景模式可通过 WebView URL `?bg=latent|common|monet|nomand|sora|url` 或桥 `setBackground(mode)` 切换，原生 `LiuguangPortStage` 增加 `backgroundMode` 参数（默认 `latent`）。
- **依赖**：移植工程补 `@paper-design/shaders-react`、`@paper-design/shaders`、`react-colorful`、`twgl.js`；打包后 `assets/folia/assets/folia.js` 约 4.54 MB，新增 `monetBackground.worker-*.js`。
- **未搬/仍有限**：Folia 桌面背景设置面板与每背景调参 UI、背景切换过渡层（`VisualizerBackgroundTransition`）、TTML 和声叠加层（原生歌词未带背景和声）、真实音频 FFT（仍为 WebView 模拟呼吸脉冲）；嵌入背景 `url` 无图片列表时为空背景。原有 0.1.381 旧文件保留但四个 Folia 主题仍只加载 `assets/folia/`。

## 0.1.397 · Folia 四主题歌词不再闪出 `ui.waitingForMusic` / 间奏不丢句

- **问题**：`port/i18n-stub.tsx` 的最小本地桩只收了两条中文映射；上游 `ui.waitingForMusic` 的翻译值是空串（用于不显示占位），本地桩未收录时直接把 key 原样返回，导致浮名/心象/群唱/云阶在句间空隙、前奏、尾奏居中显示黄色 `ui.waitingForMusic`。
- **修复**：
  - `port/i18n-stub.tsx` 补上 `'ui.waitingForMusic': ''`，空串按上游语义渲染为空文本。
  - `port/main.tsx` 的 `findActiveLineIndex` 改为“取最后一个已开始的行”（`time >= line.startTime`），与原生歌词舞台 `rememberCurrentLineIndex` 一致；行结束到下一句开始之间（间奏）以及尾奏继续保留上一句，不再返回 `-1` 造成“歌词放完就消失/像结束”。
- **产物**：重新 `npm run build`（`folia-port`）并覆盖 `app/src/main/assets/folia/`；`assets/folia.js` 4,535,818 字节。许可证与来源说明仍沿用 AGPL-3.0 条款。

## 0.1.398 · 酷狗概念版在线曲库与每日自动领取 VIP

- **来源与许可**：协议字段、签名算法和扫码登录/搜索/歌词/评论/取流/签到接口按 MIT 许可的 `MakcRe/KuGouMusicApi` v1.6.3 线上实现自行用 Kotlin 重写；每日领取流程参考 `qfmc7040/KGM-AUTO-CHECKIN`（MIT）与酷狗概念版客户端接口。仅查阅了 GPL-3.0 的 `XiaoZhi0729/Sonify` 协议注释、未复制其代码或 `.so`；本地旧项目 `md3Music`（AGPL-3.0）仅用于核对 `vip_token` 字段，本项目未复制其代码。
- **协议层（`music/kugou/`）**：
  - `KugouCrypto.kt`：概念版 `appid=3116 / clientver=11440 / srcappid=2919`，Web/Android 参数排序 MD5 签名与 `tracker_param.key`。
  - `KugouAuthStore.kt`：账号 token / vip_token / VIP 到期与今日领取状态的本地持久化，设备标识登录后保留。
  - `KugouConceptClient.kt`：扫码登录（`/v2/qrcode`、`/v2/get_userinfo_qrcode`）、搜索（`/v2/search/song`，`clientver=201`）、取流（`/v6/priv_url`，完整 resource/tracker_param 字段，直链缓存 15 分钟）、逐曲歌词（`/v1/search` + `/download`）、只读评论（`/mcomment/v1/cmtlist`）、VIP 到期（`/v1/get_union_vip`）、听歌上报（`/youth/v2/report/listen_song`）和广告播放上报（`/youth/v1/ad/play_report`）。
  - `KugouCheckinWorker.kt`：WorkManager 每日 00:10 本地时间触发，听歌上报 + 最多 8 次广告上报（成功后间隔 30 秒，`30002` 次数用光 / `130012` 今日已领即收尾），前台 dataSync 通知展示进度，支持立即领取与跨启动补跑。
  - `KugouTrackCodec.kt`：在线曲目编码为 `kugou://song?hash=...`，未把远程直链落库。
- **播放与歌词/封面接入**：`MusicController.kt` 对在线曲目开播时现取地址、15 分钟缓存、失败停当前曲给重试且不自动跳歌；`LyricRepository.kt` 先用精确 hash 取酷狗官方歌词再回落 AMLL/网易云/酷狗 KRC；`LyricStageShared.kt` 新增远程封面下载与解码；`MusicShelfScreen.kt` 增加「酷狗概念版 · 在线曲库」入口与内嵌页；界面使用 Miuix 原生控件。
- **依赖**：`androidx.work:work-runtime-ktx:2.10.0`（AndroidX Apache-2.0）、`com.google.zxing:core:3.5.3`（ZXing Apache-2.0，用于二维码兜底生成）。
- **已知限制**：未内置任何破解或绕过 VIP；需用户用酷狗概念版 App 扫码登录；真实账号下的 `/v6/priv_url` 取流与每日签到接口结果仍需真机登录后验证。

---

## 0.1.399 · 酷狗概念版取流 20010 修复（概念版免费听授权链 + 登录刷新）

- **问题**：0.1.398 真机扫码登录后播放《晴天》报「播放参数校验失败（20010）」，且账号卡显示「未返回 VIP 凭证」。原因是只走了 `/v6/priv_url` 单一路径、没有 `vip_token`（扫码登录响应未直接带），请求也未携带酷狗网关要求的 Cookie/平台头。
- **协议修复**（对齐 MIT 许可的 `MakcRe/KuGouMusicApi` v1.6.3 `login_token.js`、`song_auth.js`、`song_url_auth.js`、`song_url.js`、`request.js`、`server.js`）：
  - `KugouConceptClient.kt`：所有请求补齐 `kg-rc/kg-thash/kg-rec/kg-rf` 头与 lite 平台 Cookie（`KUGOU_API_PLATFORM/MID/GUID/DEV/MAC/WEBGL`、`dfid`、登录后的 `token/userid/vip_type/vip_token/t1`）；解析并保存响应 `Set-Cookie`。
  - 取流改为三路回退：① 概念版新版「免费听」授权链 `/v1/user_verify → /v1/authorization → /tracker/v5/url`（登录即可取 128K，不依赖 `vip_token`）；② `/v6/priv_url`（`vip` 取账号 `vip_type`，`viptoken` 取账号 `vip_token`）；③ `/v5/url` 兜底。
  - 实现 `/v5/login_by_token` 刷新登录：概念版 AES-CBC `p3`、随机 `params/pk` 原始 RSA、`t1/t2` 与 `secu_params` 解密，成功后回写 `vip_token/vip_type/t1/token`；`p3` 先按 KuGouMusicApi 传 hex 字符串，失败再兼容 `{str: hex}` 对象重试；加互斥与 45 秒冷却避免并发刷新。
  - `KugouAuthStore.kt`：新增设备 `webgl` 指纹与账号 `t1` 持久化；`saveLogin` 支持 `t1` 且换号时清理旧号会员字段；新增 `updateLoginSession`。
  - `KugouCrypto.kt`：新增 AES-CBC/PKCS7 hex 加解密与概念版 RSA 原始加密。
- **界面**：`KugouMusicScreen.kt` 登录确认后自动刷新登录态并拉 VIP 到期时间；进入页面发现已登录但缺 `vip_token` 时自动补刷；账号状态文案无 `vip_token` 时改为「已登录 · 128K 免费听已启用（每日仍可领 VIP）」。
