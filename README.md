<div align="center">

<img src="docs/images/slim_avatar.png" height="108" alt="拾卷 · SLIM酱" />

# 拾卷（Shijuan）

**轻盈、纯净、无广告的原生 Android 小说 · 漫画 · 离线听书阅读器**

<img src="https://img.shields.io/badge/Release-v4.50%20%28Build%20129%29-4F6EF7?style=flat-square" alt="Release v4.50 (Build 129)" />
<img src="https://img.shields.io/badge/Android-7.0%2B%20%28arm64--v8a%29-34C759?style=flat-square" alt="Android 7.0+ (arm64-v8a)" />
<img src="https://img.shields.io/badge/APK-9.48%20MB-8E5AF7?style=flat-square" alt="APK 9.48 MB" />
<img src="https://img.shields.io/badge/License-Apache--2.0-FF9500?style=flat-square" alt="Apache-2.0" />

[下载安装](#下载与安装) · [更新日志](https://github.com/stormsnow2233/slim/releases) · [社区讨论](https://github.com/stormsnow2233/slim/discussions) · [漠北语音引擎](https://github.com/stormsnow2233/mobei-tts) · [iOS 版](https://github.com/stormsnow2233/slim-ios) · [参与贡献](./CONTRIBUTING.md) · [问题反馈](https://github.com/stormsnow2233/slim/issues)

</div>

基于 Kotlin 与 Jetpack Compose 纯原生构建，集多源小说阅读、多源书评与章评、漫画浏览、漠北本地离线神经语音（ONNX TTS）、端到端加密云同步、Obsidian 阅读笔记同步、阅读统计与桌面小组件、自定义字体及看板娘「SLIM酱」陪伴于一体，安装包仅 **9.48 MB**。

## 主要功能

| 功能 | 说明 |
| --- | --- |
| **小说阅读与评论** | 多书源并发聚合搜索、自动/手动换源、轻小说文库 v2.0 中继秒开、左右翻页/日漫/仿真卷页/上下滚动、简繁转换、插图混排、窄边距调节；接入番茄 / QQ 阅读 / ESJ Zone / 轻小说百科 / SF 轻小说书评与章节评论右侧抽屉 |
| **漫画浏览** | 动漫屋、漫画人、漫画柜、包子漫画等多源聚合，自带防盗链处理、目录乱序自动纠偏、手动更新目录与新增话数提示、简介自动折叠、整页缩放与多阅读模式 |
| **漠北离线听书** | 基于自研 [mobei-tts](https://github.com/stormsnow2233/mobei-tts) 本地 ONNX 神经语音，提供 Weight-Only FP16 无损轻量化语音包（28–38 MB）、分句动态韵律、男女声分角对白、男声后台静默预热与锁屏媒体控制 |
| **笔记与加密云同步** | 长按正文复制/划线高亮、自定义标签、全文搜索、书摘卡片及 Markdown / 交互式 HTML 导出、Obsidian Vault 知识库一键同步；支持 Cloudflare D1 端到端加密同步码（`SJE1`）与 WebDAV 双后端云同步，进书自动检测云端进度 |
| **看板娘「SLIM酱」** | 启动页迎宾立绘、书架 6 表情随机互动卡、阅读页低打扰护眼/深夜/章节里程碑提示、空状态坐书堆陪伴与 4 帧抱书加载动画（支持设置中一键开关，墨水屏自动隐藏） |
| **统计与时间线** | 应用内周/月/年/全部阅读报告、24 小时阅读高峰与 13 周热力图、长图月报分享；Apple Books 风格「已读完」香槟金边框、自定义读完日期与读完时间线 |
| **桌面小组件** | 「月度阅读卡」与「阅读热力图」两款桌面插件，原生支持 2×2 与 4×2 尺寸无缝自适应缩放及深浅色切换 |
| **字体与外观** | Material 3、Prism 靛蓝纸面、MiuiX 极简与独立电子书 E-Ink 墨水屏四套主题体系，支持多款主题预设（含「岁朝赤金」）与自定义种子色，支持全局与阅读器独立导入 `.ttf` / `.otf` / `.ttc` 字体 |
| **缓存、导入与分享** | 全卷/分卷/更新三档增量缓存；本地 TXT / EPUB / PDF 导入书架（纯图包可识别为漫画）；在线书导出 TXT / 带目录 EPUB；极短 `shijuan://o/` 书本与漫画分享深链（支持剪贴板自动识别） |
| **书源与诊断** | 兼容导入「阅读 3.0」JSON 书源（文件/剪贴板/订阅链接），内置安全验证弹窗、可选匿名书源健康度遥测与开发者全链路耗时/日志诊断 |

## 界面预览

<div align="center">

**Prism 靛蓝纸面 · 多源阅读 · 看板娘「SLIM酱」陪伴**

<img src="docs/images/preview_splash.webp" height="400" alt="拾卷启动页迎宾" />
<img src="docs/images/preview_shelf.webp" height="400" alt="拾卷综合书架与 SLIM酱互动" />
<img src="docs/images/preview_comic_detail.webp" height="400" alt="拾卷漫画详情与金边已读完" />

<sub>看板娘「SLIM酱」动态陪伴预览（抱书加载 · 空状态陪伴 · 阅读提示）</sub>

<img src="docs/images/slim_loading.gif" height="128" alt="SLIM酱抱书加载动画" />
<img src="docs/images/slim_empty.gif" height="128" alt="SLIM酱空状态陪伴动画" />
<img src="docs/images/slim_tip.gif" height="128" alt="SLIM酱阅读小提示动画" />

</div>

## 下载与安装

前往 [GitHub Releases](https://github.com/stormsnow2233/slim/releases) 下载最新的 `Shijuan-v4.50.apk` 安装即可，老版本直接覆盖安装不会丢失书架与阅读进度。

如果你使用 [Obtainium](https://github.com/ImranR98/Obtainium)，可点击下方按钮一键订阅 GitHub Releases 自动更新：

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fapp%2F%257B%2522id%2522%253A%2522com.storm.shijuan%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgithub.com%252Fstormsnow2233%252Fslim%2522%252C%2522author%2522%253A%2522stormsnow2233%2522%252C%2522name%2522%253A%2522Shijuan%2522%257D"><img src="https://img.shields.io/badge/Obtainium-%E4%B8%80%E9%94%AE%E8%AE%A2%E9%98%85%E6%9B%B4%E6%96%B0-7C3AED?style=flat-square&logo=android&logoColor=white" alt="通过 Obtainium 一键订阅更新" /></a>

- **系统要求**：Android 7.0+（`minSdk 24`，仅 64 位 `arm64-v8a`）
- **安装包体积**：约 **9.48 MB**（离线语音包按需在应用内通过国内加速节点下载）
- **交流反馈**：QQ 交流群 `892101334`、[GitHub Discussions](https://github.com/stormsnow2233/slim/discussions) 或提交 [GitHub Issue](https://github.com/stormsnow2233/slim/issues)

## 最近更新（v4.50）

- **小说评论区**：接入番茄书评 / 章节评论 / 楼中楼、QQ 阅读、ESJ Zone、轻小说百科与 SF 轻小说评论；详情页支持右滑或点击顶栏气泡唤出右侧评论抽屉，阅读器底栏支持一键查看「本章评论」。
- **漫画体验与修复**：漫画详情页新增手动「更新目录」按钮及新增话数提示；修复包子漫画图床失效导致封面与章节图片无法加载的问题。
- **外观与平板适配**：主题预设新增「岁朝赤金」配色，移除实验性「液态玻璃」选项；修复平板横屏下主侧边栏截断与详情页长简介溢出压扁目录的问题（#4、#5）。
- **架构重构**：完成源码工程领域子包模块化重构（感谢 `@LanlanMC` 的 PR #2）。

完整历史版本记录见 [Releases 页面](https://github.com/stormsnow2233/slim/releases)。

## 自行构建

构建需要 **JDK 17** 与 **Android SDK**（`compileSdk 35`）：

```bash
git clone https://github.com/stormsnow2233/slim.git
cd slim
# 在 local.properties 中配置 sdk.dir 指向本地 Android SDK
./gradlew :app:assembleRelease
```

编译产物位于 `app/build/outputs/apk/release/app-release.apk`。

## 项目结构

```text
├── app/                                # Android 主工程（Kotlin + Jetpack Compose）
│   └── src/main/
│       ├── kotlin/com/storm/shijuan/
│       │   ├── MainActivity.kt         # 应用入口与深链解析
│       │   ├── AppChrome.kt            # 导航壳层与侧边栏框架
│       │   ├── data/                   # core / model / network / notes / source / storage / sync / tts
│       │   ├── ui/                     # comic / components / notes / reader / settings / shelf / sources / theme
│       │   └── widget/                 # 2×2 / 4×2 自适应阅读桌面小组件
│       └── res/                        # 主题、字体、小组件布局与 SLIM酱透明 WebP 素材
└── docs/                               # 文档与展示素材
```

## 致谢

- [Kotlin](https://kotlinlang.org/) & [Jetpack Compose](https://developer.android.com/jetpack/compose) — 核心开发语言与声明式 UI 框架
- [Miuix](https://github.com/compose-miuix-ui/miuix) — 极简界面组件库
- [ONNX Runtime](https://onnxruntime.ai/) — 端侧神经网络推理引擎
- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) & [Piper](https://github.com/rhasspy/piper) — 开源中文神经语音模型生态
- [mobei-tts](https://github.com/stormsnow2233/mobei-tts) — 拾卷配套离线神经语音引擎与轻量化脚本
- [OkHttp](https://square.github.io/okhttp/) / [Coil](https://coil-kt.github.io/coil/) / [Jsoup](https://jsoup.org/) / [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/) — 网络、图像、HTML 解析与语音包解压
- [FlClash](https://github.com/chen08209/FlClash) — Prism 卡片层次、弹簧动效与抽屉视觉参考
- [Obsidian](https://obsidian.md/) — 阅读笔记 Vault 知识库同步与 Markdown 导出生态
- [静读天下 (Moon+ Reader)](https://www.moondownload.com/) — 云同步设置项与进书进度同步交互参考
- [MewX LightNovelLibrary](https://github.com/MewX/light-novel-library_Wenku8_Android) — 轻小说文库中继加速架构思路参考

## 开源协议与版权声明

- **源代码协议**：本项目源代码采用 [Apache License 2.0](./LICENSE) 开源；二次开发或分发请保留原始版权及 [`NOTICE`](./NOTICE) 声明。
- **参与协作**：欢迎提交 Issue、参与 [Discussions](https://github.com/stormsnow2233/slim/discussions) 或提交 Pull Request，开发与提交约定见 [贡献指南](./CONTRIBUTING.md)，社区交流请遵守 [行为准则](./CODE_OF_CONDUCT.md)，安全漏洞请参照 [安全策略](./SECURITY.md) 私密反馈。
- **品牌与看板娘形象版权**：项目名称（「拾卷」「Shijuan」）、应用 Logo 以及看板娘 **「SLIM酱」** 的全部角色设定与美术素材（`app/src/main/res/drawable-nodpi/slim_*.webp` 及 `docs/images/slim_*`）归原作者 `stormsnow2233` 保留所有权利，未经书面许可不得用于冒充官方发布或商业用途。
- **免责声明**：所有在线书源与漫画源内容均来自公开网页，项目仅供个人学习交流与日常阅读使用。

<div align="center">

<sub>源码版本 v4.50（Build 129） · 更新于 2026-12-29 · Made by [stormsnow2233](https://github.com/stormsnow2233)</sub>

</div>
