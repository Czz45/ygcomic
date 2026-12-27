# Third-party notices

## openhongguo

- Project: https://github.com/beilunyang/openhongguo
- Artifact: `io.github.beilunyang:openhongguo:0.4.2` (Maven Central, Android AAR)
- License: Apache License 2.0 (see `third_party/openhongguo/LICENSE`)
- Usage in YGComic: 用于匿名获取红果短剧的剧集详情、全量分集列表，以及官方 CDN 的分清晰度播放地址与内容密钥。
- 说明：YGComic 仅通过 Gradle 依赖引用该 SDK 的预编译产物，未复制其源码；项目内的 MP4/CENC 流式解密（`Mp4StreamingPlan.kt` / `DramaStreamProxy.kt`）为按 MP4、CENC 及 AES-CTR 规范自行实现，未拷贝其他项目代码。