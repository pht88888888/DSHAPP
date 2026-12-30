# AGENTS.md — DSH Android 客户端

新对话开始时，如根目录有 `AGENTS.local.md`，先读取其中的「新对话交接」一节。本机信息不入库。

原有 `:app`（DSHAPP 融合版）用 Termux 运行 Node 和官方 DSH 引擎，system WebView / GeckoView 加载官方 Web GUI；移动适配走插件接缝。新增的 `:remote:app` 是另一个独立 Android 原生远程客户端，不启动手机本地引擎，AgentLoop 留在配对电脑的 DSH 运行。本机路径和设备信息只放 `AGENTS.local.md`（不入库）。

## 硬约束

- system / gecko 的最终 `applicationId` 分别为 `com.dsh.android` / `com.dsh.webview`，必须各 **15 字符**，以便等长替换 Termux ELF 路径；library `namespace` 和 Kotlin package 不受此限制。`targetSdk` 保持 **28**（29+ 无法执行私有目录二进制）；`minSdk=26`、`compileSdk=35`。
- 保留正式签名、包身份、用户数据和插件状态；默认不卸载、不降级、不清数据。结构调整不顺带改桥协议、存储或降级策略。出厂包在 `$DSH_HOME/node_modules`；profile registry 版本优先，禁用或卸载的插件不因升级复活。Android 保持一个顶层 bundle、14 个原组件。
- 以 [Gradle 模块注册](settings.gradle.kts)和[所有权清单](docs/architecture/current-architecture.md)为准。`app` 只负责装配和宿主动作；底层不反向依赖 Activity、Service、app 的 `R` / `BuildConfig`，也不靠万能上下文绕过边界。状态和资源由所属组件负责创建、取消与释放。
- system / gecko 共用桥契约：签名、snapshot/invoke、异步结果和标注 ack 一致。新增 Web 能力同时接好 Manifest、`WebCapability` / `WebHostCallbacks.capability`、双内核回调与 Activity 串行权限请求，并验证实际行为。

## 构建、验收与发布

先配置 JDK 17、Android SDK 35 和 Node.js 24，准备[锁定资产](docs/agents/regen-assets.md)。工具版本以[工具链锁](catalogs/toolchain.lock.json)和 Gradle Wrapper 为准，不把本机路径或代理写入通用配置。

迁移工作区后先查看本机的 `AGENTS.local.md`（如有），核对当前分支、SDK 路径、插件依赖和资产。Windows x64 按[构建分册](docs/agents/build-and-ship.md)在当前终端设置 `DSH_ESBUILD_BINARY`，用 `gradlew.bat` 执行 Gradle 任务。以下命令适用于 Bash。

```bash
bash gradlew :app:assembleSystemDebug :app:assembleGeckoDebug :remote:app:assembleDebug --console=plain
bash tools/check-architecture.sh
```

- Debug / Release、Windows 命令与产物位置见[构建分册](docs/agents/build-and-ship.md)。构建不等于安装、上传或发布；最终集成覆盖两个 flavor。
- 按[测试手册](docs/runbooks/testing.md)选择 L0–L3，报告实际输入、用例数、跳过数和失败；缺输入不算通过，不抬基线、不弱化守卫。旧 APK 验签不能证明当前源码生效；真机证据须绑定源码和实际测试双包。
- 正式候选按[发布手册](docs/runbooks/release.md)绑定源码、资产、签名与门禁。远端操作须明确授权：核对两个新包均已到目标目录，再归档已确认的旧双包；不覆盖同名不同内容。用夸克 Skill 手工操作时见[夸克网盘上传与归档](docs/runbooks/release.md#夸克网盘-skill-手工上传)，不替代正式发布门禁。

## 模型分工与委派

主代理负责指挥与决策，重活下发给执行子代理。主代理通常是用户指定的高成本强模型（当前约定 `gpt-6.3-astra`），执行子代理默认用 `jiuling/deepseek-v4.1-flash`、`reasoning_effort: high`。

- **主代理职责**：定方案、拆任务、判风险、做裁决、复核 diff 与门禁证据、向用户汇报。不亲自做体力活——大范围读文件、批量改写、反复跑门禁、翻长日志都下发。
- **执行子代理职责**：按已定方案落地改动、跑门禁、抓证据、回报告。任务要自包含（子代理看不到本会话上下文，除非用 `subagent_fork`），写作用域互不重叠，必要时用共享任务声明写入范围与依赖顺序。
- **路由以配置为唯一来源**：可用模型看 profile 的 `subagent-model-selection-settings.allowedModels`（`~/.dsh/profiles/web/cordis.patch.yml`），本文件不抄清单以免过期。指定路由必须同时给 `provider` + `model` + `reasoning_effort`；只给其中一项、给 `provider: ""`、或给不在 allowedModels 里的值都会被拒（`route ... is not allowed for this Session`）。三项全省略则继承父代理路由。
- **选择策略在会话创建时记录**：改了 allowedModels 或开关只对新会话生效，旧会话仍按旧策略；需要换执行模型时新开会话，不要反复重试同一组被拒的参数。
- **委派方式**：1–2 个独立任务用 `subagent`（全新上下文）或 `subagent_fork`（继承本会话已完成轮次，适合延续性分析、复核、收尾）；大量独立文件或批次的审计、迁移、修复用 `workflow` 编排。
- **省钱纪律**：主代理只读子代理的结构化结论和关键证据路径，不把长原始输出拉回自己的上下文；能并行的独立子任务一次发起，不空转等待。
- **不得外包的判断**：门禁是否真通过、签名与包身份是否一致、能否装机或发布、是否满足发布候选条件，这些必须由主代理自己核验证据后下结论；子代理的自我声明不能替代证据。

## 按需查阅

- [开发分册索引](docs/agents/README.md)：构建、双内核、真机调试、插件、日志和故障处理。
- [架构规范](docs/architecture/conventions.md) · [所有权及运行路径](docs/architecture/current-architecture.md) · [实施状态](docs/architecture/execution-status.md)：设计、现行边界与实际验证结果分别看。
- [资产重建](docs/agents/regen-assets.md) · [版本戳](docs/agents/asset-stamps.md) · [插件更新](docs/agents/plugin-updates.md) · [远程插件来源](docs/architecture/remote-plugin-provenance.md)：以独立仓库为远程插件生产入口；不从旧副本发包，不恢复已退休的 keyinject。
