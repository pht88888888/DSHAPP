# 重新生成资产

本文是 [AGENTS.md](../../AGENTS.md) 的分册；先区分源码构建、外部资产恢复与运行生效判据。拥有旧二进制不等于已经具备完整重建配方。

## 插件构建和测试依赖

首次检出、切换操作系统或依赖锁更新后，用 Node.js 24 配套的 npm 在仓库根目录安装。两条命令分别按[工具锁](../../tools/package-lock.json)和[市场插件锁](../../plugins/android/components/dsh-android-market/package-lock.json)重建各自的 `node_modules`，已有匹配依赖时可跳过。

```bash
npm ci --prefix tools --include=dev --include=optional --ignore-scripts --no-audit --no-fund
npm ci --prefix plugins/android/components/dsh-android-market --include=dev --ignore-scripts --no-audit --no-fund
```

Windows 可用 `npm.cmd` 执行相同命令。第一条安装 esbuild 及当前平台的原生程序，不要跨系统复制 `node_modules`。Windows x64 还需在运行下列插件命令或 Gradle 前[指定 esbuild.exe](build-and-ship.md#windows-x64-构建准备)。第二条为[市场插件测试](../../plugins/android/components/dsh-android-market/test/market.mjs)安装开发依赖 `zod`，运行 [L0](../runbooks/testing.md) 前需要准备。

## 组件插件与引擎兼容前端

出厂插件的唯一清单是[组件 catalog](../../catalogs/plugin-components.json)，实现为[统一构建器](../../tooling/plugins/build.mjs)；[旧 tools 入口](../../tools/build-plugin-components.mjs)仅作兼容。插件规范源码放在 `plugins/android/bundle`、`plugins/android/components` 和 `plugins/standalone`，映射由 catalog 决定。

```bash
node tools/build-plugin-components.mjs build --out-dir app/build/generated/plugin-components
node tools/build-plugin-components.mjs check --out-dir app/build/generated/plugin-components
node tools/build-plugin-components.mjs pack-check
```

构建器统一编译客户端、生成确定性 zip 和逐文件 manifest；Gradle 的预构建任务消费同一组产物。不要手工压目录或用旧 zip 覆盖市场安装。修改后的实际版本判断见[资产生效规则](asset-stamps.md)及[插件更新](plugin-updates.md)。

引擎 Web 兼容资产只包含官方 dist 与 engine 客户端文件，不再包含 Android mobileui 树。引擎归档、polyfill、编译目标和工具来源都需要匹配 manifest。兼容资产生成与插件构建分别管理，不互相覆盖。

## 从已知 APK 恢复锁定运行资产

大型 `.bin` / `.zip` 运行资产通常不在 Git 工作树中。对于与当前[运行资产锁](../../catalogs/runtime-assets.lock.json)对应的可信 release APK，可用仓库内的 [restore-locked-apk-assets.py](../../tools/restore-locked-apk-assets.py) 将锁定资产恢复到 `app/src/main/assets/`：

```bash
python3 tools/restore-locked-apk-assets.py <trusted-release.apk>
node tools/check-runtime-assets.mjs
```

脚本会先逐项检查 APK 中锁定条目的唯一性、大小与 SHA-256，并在全部条目校验完后才处理目标文件；与锁一致的现有资产不重写，只替换缺失或不匹配项。输入必须来自可信渠道且确实对应当前锁，不能把旧版或未知 APK 当作恢复源。该操作恢复的是已观察制品，不补足上游源码、许可证或从零重建配方，不会更改锁或生成 APK。rc.16 的具体包摘要与范围见[构建记录](../history/2026-12-01-jiuling-rc16.md)。

## 仓库维护的 C 源码

本仓有三份规范源码：

| 源码 | 产物 |
|---|---|
| [linkcompat.c](../../native/linkcompat/linkcompat.c) | `linkcompat.bin` |
| [boosandbox.c](../../native/sandbox/boosandbox.c) | `boosandbox.bin` |
| [boo-sandbox-run.c](../../native/sandbox/boo-sandbox-run.c) | `boo-sandbox-run.bin` |

统一入口为 [native/build.mjs](../../native/build.mjs)，参数、固定 NDK/API/ABI、输出限制和具体命令见[原生来源与配方](../architecture/native-provenance.md)。使用本机 NDK 27.0.12077973 和一个尚不存在的输出目录；工具不下载 NDK，不安装设备，不回写运行 assets。

```bash
node tools/check-native-recipes.mjs
node --test tools/test-native-recipes.mjs
```

这两条是配方与来源校验，不需要 NDK，也不能证明原生产物已编译或已运行。实际编译报告记录命令、编译器和 ELF/符号/字节摘要；新 ELF 与旧资产是否一致、Android 行为是否正确分别验收。不要恢复个人机器编译器绝对路径，也不要重新使用旧 jni 副本作为规范来源。

## 外部运行资产

[运行资产锁](../../catalogs/runtime-assets.lock.json)记录当前持有制品的字节与来源事实，[原生来源文档](../architecture/native-provenance.md)逐项列出仍缺输入。以下项目**不由上述 native runner 重建**：

| 类别 | 仍需恢复或核对的输入 |
|---|---|
| Termux bootstrap、Node | 精确 deb/revision、依赖与完整性、staging 配方 |
| DSH `engine.bin` | 受控的完整依赖锁、staging 配方及传递许可证清单；上游 npm tarball integrity 已写入运行资产锁 |
| require-builtin/system addons | 精确源码、Node headers、NDK 参数、打包与上游完整性 |
| node-pty | 精确源码 revision、Node/Node-addon-api headers、C++/静态链接和封装配方 |
| adb、ripgrep、sharp wasm | 精确上游版本和完整传递依赖、下载完整性、封装来源 |

不得把本机历史 staging 目录当输入恢复方案。Node 安装判据与运行依赖安装器保持一致；外部源缺口填完后才可声称从零重建。node-pty 的平台限制见[PTY 文档](node-pty.md)，历史参数不能代替锁定输入。

pnpm 是独立的纯 JS 运行资产，也不进入 C runner。当前版本和封装以运行锁及 `EngineRuntimeAssets` 为准；归档条目必须直接为 `bin/pnpm.mjs` 等相对路径，不能多套 `package/`。pnpm 历史主线选择及 Android 约束见[平台说明](platform-android.md)。更换资产后核对版本、生效标记与实际条目，不能只替换文件名。

keyinject 已退休，由 gateway 路径替代；安装器只清旧库。它不是 active APK 资产，也不是当前待补原生源码，不重新打包旧 TLS 注入库。

## 裁剪以缩小 APK

[`tools/trim-runtime-assets.mjs`](../../tools/trim-runtime-assets.mjs) 裁掉 sourcemap、`.d.ts`、包内测试、Windows 的 `.pdb` 和非目标平台预编译产物。不能批量删除 `docs/` 或 Markdown：内置插件的 `locale/*.json` 可通过 `meta.detail` 声明运行时详情文件，文内相对图片路径以该文件目录为基准。裁剪输出和运行资产锁均检查这些引用；即使插件默认停用也必须保留。唯一软损失是 bootstrap 的 `include/`（应用内编译原生模块要的头文件），`apt install` 可补。

```bash
node tools/trim-runtime-assets.mjs --check   # 只报告
node tools/trim-runtime-assets.mjs           # 就地重写
```

裁剪后必须同步三处，否则门禁会红或改动不生效：

1. `catalogs/runtime-assets.lock.json` 的 `bytes` / `sha256`（`tools/check-runtime-assets.mjs` 逐字节校验）。
2. `catalogs/native-recipes.lock.json` 里 `engine`、`termux-bootstrap` 的 `observedArtifactSha256`；裁剪后的制品是**派生**而非上游原样，来源缺口说明里要保留这条。
3. 按[资产版本戳](asset-stamps.md)同步 `MainActivity` 和 `RepairValidationService` 的 `assetStamp`；引擎变化须重建 `webview-compat.zip` 并同步其运行资产锁。

**归档格式是硬要求**：`engine.bin` 必须是 POSIX **ustar**。设备侧 `TarGz.kt` 是手写解析器，只认 name(100)+prefix(155) 和 `typeFlag` 的 `0`/`5`；GNU 格式用 `L` 长名条目代替 prefix，真机解包会静默丢一半条目，症状是引擎报 `Cannot find module '@deepseek-ai/dsh-app-boot'`，而本机 `tar -tzf` 一切正常。脚本内置了按设备规则复解析的自检，改脚本时别绕过它。

**资产变小后要删旧 APK 再打包**：Gradle 的增量打包不会截断变短的条目，APK 文件里会留着上一版 `engine.bin` 的尾巴（实测多出 30 MB，`zipfile` 统计的条目合计比文件大小少 30 MB 才发现）。

## 手写运行脚本与桥协议

手写源码不再存放在 APK assets 源目录，规范位置如下：

| 源码位置 | APK 内资产名 |
|---|---|
| [shell runner](../../runtime/scripts/dsh-android-shell.mjs) | `dsh-android-shell.mjs` |
| [root runner](../../runtime/scripts/dsh-android-root.mjs) | `dsh-android-root.mjs` |
| [fetch guard](../../runtime/scripts/dsh-fetch-guard.mjs) | `dsh-fetch-guard.mjs` |
| [UI probe](../../runtime/scripts/ui-probe.js) | `ui-probe.js` |
| [WebView polyfill](../../runtime/webview/webview-polyfill.js) | `webview-polyfill.js` |
| [桥协议](../../contracts/bridge/protocol.json) | `bridge-protocol.json` |

Gradle 的 `stageAndroidAssets` 从规范目录暂存打包，桥协议仅在输出时从 `protocol.json` 改名为 `bridge-protocol.json`。APK 的 `assets.open` 名称与设备落盘名称保持不变；修改源码时不要在旧 assets 目录重建第二份副本。UI probe 保持原生函数表达式和既有语法目标，不因目录移动而改变转译规则。

## 入库与提交

大型生成资产与本机签名凭据不提交；手写脚本、契约、锁、配方和工具版本需受控。assets 下只保留该目录实际负责的静态/生成输入，不再添加已迁移脚本副本；新增受控源码要确认未被根 `.gitignore` 遮住。临时 staging 和一次性脚本放在临时目录或忽略的 build 输出，不作为第二份规范源码。

按当前改动选择检查，不默认安装、上传或运行下游流程。发行候选需绑定真实构建输入和资产，见[构建与发行](build-and-ship.md)及[发布手册](../runbooks/release.md)。
