# 小说阅读器加载/体验优化调研（对标成熟方案 + 本项目诊断）

> 调研对象：七猫免费小说、Legado（阅读）、微信读书、通用 RecyclerView 无限流。
> 本项目：YGComic `NovelReaderScreen.kt` / `NovelReaderViewModel.kt` / `engine/TextPagingEngine.kt` / `engine/ReaderChapterLayout.kt`。

## 一、成熟阅读器的通用架构（结论）

主流阅读器（七猫/微信读书）本质是 **自绘 RecyclerView + 自定义 LayoutManager + 页级 ViewHolder 池**：

1. **页是回收单元**：把"一页"做成 ViewHolder，LayoutManager 只填/回收屏幕附近几页。滚动/翻页都是同一个容器，天然连续。
2. **预加载（关键）**：滑动时按方向实时 fill，**空闲时双向 fill**（防止卡帧漏填）。翻页模式缓存"当前页±1"（左右翻页3页足够做任意动画；内存紧就只留当前页+下页）。上下滚动按**像素高度**判断预加载范围（因为滑动惯性可达几十屏）。
3. **预排版与测量分离**：屏幕外/被覆盖的预加载页 **不 invalidate、不重绘**，测量在"预加载/布局前"手动完成，避免 requestLayout 全树重测。
4. **双层缓存**：热缓存复用整页 ViewHolder，冷缓存只复用外层控件。
5. **异步 + 缓存正文**：正文按章缓存到磁盘（Legado 从已读章向后"智能缓存"一整批），网络与排版都在 IO 线程。
6. **文字 Bitmap 化**：把整页文字渲成 Bitmap 减少 onDraw 重复，减少 View 层级/透明背景。

Legado 分页算法就是本项目 `TextPagingEngine` 的来源：视觉宽度加权折行 + 中文避头尾，按"行"聚"页"。

## 二、本项目现状诊断（问题定位）

| 环节 | 现状 | 问题 |
|---|---|---|
| 正文加载 | `ensureWindow(idx)` 预抓 idx+1..idx+19 到磁盘缓存 + netLoadedRaw，整批结束 `rebuildNetRaw()` | 预抓策略**已经不错**，问题在下游 |
| 正文重建 | `rebuildNetRaw()` → `_chapters.value = list`（整本） | 每预抓完一批/切章都改 `_chapters`，触发下游全重排 |
| 分页 | `val pages = remember(rawText, chapters, currentChapterIndex, layoutSpec, measureBlock){ paginateChapterLaidOut(...) }` | **①在 composition 主线程同步跑**；②key 含整本 `rawText`+`chapters`，切章/任一批预抓完成都让当前章**整章重排**；③无"已排版页缓存"，换字号/再进也全重排 |
| 跨章 | `nextChapterFirstPage` remember 里**同步多排一章**做无缝 | 每次翻到章末都同步多算一章 → 翻章卡顿来源 |
| 滚动模式 | `scrollBlocks` remember 同步切段；listState 重建 | 已修"回章首"，但切段仍同步 |
| 空态 | `if (pages.isEmpty())` 显示 `CircularProgressIndicator` 黑圈 | 用户 m02658 说的"黑底圆圈加载界面"就是它；分页没算完就空转 |
| 分页进度粒度 | 一次算完整章所有页 | 长章（几千字×N段）首次进入有明显等待 |

**一句话根因**：分页/排版跑在 UI 线程、且以整本 rawText 为 key 无缓存 → 每次切章、每批预抓、每次调字号都整章重排，用户感知就是"卡、黑圈转、翻章顿一下"。

## 三、优化方案（按性价比排序，供拍板）

### P0 立竿见影（小改动，收益大）
1. **分页移出 UI 线程 + 页级缓存**：把 `paginateChapterLaidOut` 放到 `produceState`/`LaunchedEffect + Dispatchers.Default`，按「书+章号+排版参数」做 LRU 缓存（内存保留最近 3~5 章已排版页）。切章命中缓存即秒开，不再重排。
2. **切章 key 收敛**：`pages` 的 remember key 从整本 `rawText` 改成「当前章文本」+排版参数，预抓其他章不再触发当前章重排。
3. **空白改骨架屏**：`pages.isEmpty()` 时不再纯 `CircularProgressIndicator`，改成与正文同排版的骨架行（几行灰条），视觉上"立刻有内容"。

### P1 体验提升
4. **跨章预排版**：`nextChapterFirstPage` 改异步预计算（在空闲/IO 里算好下一章首页塞缓存），翻到章末零等待。
5. **双向预取**：`ensureWindow` 改为 idx-1 也预抓（回翻不重连），预抓线程串行限速（现在已是串行）。
6. **滚动模式真·连续**：滚动列表把「当前章尾 + 下一章头」拼接（用户 m02702 要的上下章无缝），分段懒加载，滚到边界自动续。

### P2 打磨
7. 文字 Bitmap 化（长章滚动掉帧时再上）。
8. 排版结果落盘（可选）——重启后超大章免重排。

## 四、建议先做的三件（我推荐）
- **P0-1 分页异步 + 页级 LRU 缓存**（解决"卡"的核心）
- **P0-3 骨架屏**（解决"黑圈空转"观感，顺手）
- **P1-4 跨章首页异步预排**（顺带解决翻章顿挫）

做完这三件，"快速加载 + 体验"基本到位，滚动连续（P1-6）作为下一步单独做。
