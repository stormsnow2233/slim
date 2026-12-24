# 参与贡献（Contributing to 拾卷）

感谢你对 **拾卷（Shijuan）** 的关注与支持！无论你是反馈 Bug、提出交互建议、补充书源/漫源解析，还是提交性能优化与新功能 PR，都非常欢迎。

在参与协作前，请先花 1 分钟浏览本指南与 [行为准则](./CODE_OF_CONDUCT.md)。

---

## 1. 反馈问题与提出建议

提交 Issue 前，建议先在 [Issues](https://github.com/stormsnow2233/slim/issues) 搜索是否已有类似记录：

- **Bug 反馈**：请使用「Bug 反馈」模板，并尽量提供：
  - 当前安装的拾卷版本（如 `v4.31 (Build 126)`）
  - 手机型号与 Android 版本
  - 清晰的复现步骤，以及受影响的书名/书源名称（如有）
  - 若涉及加载失败、闪退或解析异常，可在应用内「设置 → 开发者诊断」复制诊断日志附在 Issue 中
- **功能建议**：请使用「功能建议」模板，说明具体使用场景和期望体验，优先保持「轻盈、纯净、低打扰」的产品理念。
- **语音引擎底层问题**：与本地 ONNX 模型量化、推理封装相关的问题可前往配套仓库 [stormsnow2233/mobei-tts](https://github.com/stormsnow2233/mobei-tts) 反馈。

---

## 2. 本地开发环境

### 基础要求
- **JDK**：17
- **Android SDK**：`compileSdk 35` / `targetSdk 35` / `minSdk 24`（仅 64 位 `arm64-v8a`）
- **IDE**：推荐使用最新版 Android Studio（支持 Kotlin + Jetpack Compose）

### 获取代码与构建

```bash
git clone https://github.com/stormsnow2233/slim.git
cd slim
# 在项目根目录的 local.properties 中配置 sdk.dir 指向本机 Android SDK
```

常用开发与自测命令：

```bash
# 快速编译校验（日常开发首选）
./gradlew :app:compileDebugKotlin

# 运行单元测试
./gradlew :app:testDebugUnitTest

# 运行单个测试类（示例）
./gradlew :app:testDebugUnitTest --tests "com.storm.shijuan.data.MobeiLocalOnnxEngineTest"

# 构建调试包
./gradlew :app:assembleDebug
```

> **提示**：日常小改动建议先通过 `:app:compileDebugKotlin` 和对应单元测试验证，确认无误后再构建完整 APK，避免不必要的长耗时等待。

---

## 3. 代码与界面约定

为了让整个代码库保持高集成度、低体积和清爽一致的体验，提交 PR 时请尽量遵守以下约定：

- **零编译告警**：确保 `./gradlew :app:compileDebugKotlin` 输出 **0 warnings**，不要引入新的已废弃 API 调用。
- **多主题与墨水屏兼容**：
  - UI 改动需兼顾 **Prism 靛蓝纸面** 与 **MiuiX 极简** 两套设计语言，以及深色/浅色模式。
  - **E-Ink 电子墨水屏模式**下应禁用装饰性动画、弹簧过渡与看板娘浮层，保证刷新干净利落。
- **设置项文案克制**：设置页副标题保持简短直白（尽量控制在 20 个汉字以内，不使用 `•` 符号拼接冗长说明）。
- **解析热路径性能**：书源/漫源及正文解析中的高频正则表达式应预编译为常量或复用缓存，避免在循环中反复 `Regex(...)` 构造。
- **体积敏感**：拾卷核心卖点之一是安装包精简（当前约 8–9 MB），新增第三方依赖或图片资源前请评估体积开销，优先使用轻量纯 Kotlin 实现和压缩后的 WebP 资源。
- **禁止提交敏感与本地文件**：切勿提交 `local.properties`、`.jks`/`.keystore` 签名文件、任何个人 Token/Cookie 或构建产物 `.apk`。

---

## 4. 书源、漫源与合规底线

- 仅接受访问公开网页或遵循合理公开协议的解析与适配改进。
- **不接受**绕过付费墙、破解 DRM/签名校验、绕过人机验证码（CAPTCHA）或硬编码私有账号凭证/API 密钥的提交。
- 涉及网络抓取时请尽量设置合理的超时与容错逻辑，避免对目标站点造成异常高频请求。

---

## 5. 提交规范与 PR 流程

1. Fork 本仓库并从 `master` 切出清晰命名的特性分支（例如 `feat/reader-line-spacing` 或 `fix/comic-cache-retry`）。
2. 提交信息推荐使用 [Conventional Commits](https://www.conventionalcommits.org/) 风格，例如：
   - `feat(reader): 支持自定义段前段后间距`
   - `fix(shelf): 修复离线状态下已读完角标刷新延迟`
   - `perf(tts): 优化短句拼接停顿耗时`
   - `docs(readme): 更新构建步骤说明`
3. 推送分支并发起 Pull Request，按 PR 模板填写改动说明与自检项；涉及 UI 变化时建议附上对比截图。
4. 尽量保持单个 PR 聚焦一个主题，避免把无关格式化与核心逻辑混在同一次提交中。

---

## 6. 开源协议与版权说明

- 向本仓库提交代码即表示你同意所提交的源代码依据本项目 [Apache License 2.0](./LICENSE) 对外发布。
- 请同时尊重 [`NOTICE`](./NOTICE) 中的品牌与美术声明：请勿在未经许可的 PR 或衍生发布中擅自替换、冒用或商用「拾卷 / Shijuan」品牌标识及看板娘 **「SLIM酱」** 角色素材。
