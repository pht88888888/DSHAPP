# 构建、发行与发布

本文是 [AGENTS.md](../../AGENTS.md) 的分册。当前发行入口是[分步发布 CLI](../../tools/release/cli.mjs)，完整流程以[发布操作手册](../runbooks/release.md)为准；旧 shell 仅转调 CLI，不默认构建、安装、上传或整理远端文件。

## 构建准备

按[工具链锁](../../catalogs/toolchain.lock.json)准备 JDK 17、Android SDK 35 和 Node.js 24，使用仓库的 Gradle Wrapper。设置本机 `JAVA_HOME`，确认 `node` 在 PATH 中。迁移工作区后，检查根目录 `local.properties` 中的 `sdk.dir` 是否指向当前机器的 Android SDK。这个文件不入库。下文命令均从仓库根目录执行。

首次检出或切换操作系统时，按[资产重建说明](regen-assets.md#插件构建和测试依赖)安装本机依赖，再执行 `node tools/check-runtime-assets.mjs`。如缺少锁定资产，先按同一分册的说明恢复并复查。

### Windows x64 构建准备

[插件构建器](../../tooling/plugins/build.mjs)会优先读取 `DSH_ESBUILD_BINARY`。默认查找的 `esbuild/bin/esbuild` 在 Windows 上可能是脚本，无法直接作为原生程序启动。每次新开终端或更换工作区时，任选下面一组命令指定当前仓库里的 `esbuild.exe`，确认版本为 `0.25.0`，再在**同一终端**运行 Debug 或 Release 命令。

PowerShell

```powershell
$env:DSH_ESBUILD_BINARY = (Resolve-Path -LiteralPath '.\tools\node_modules\@esbuild\win32-x64\esbuild.exe').Path
& $env:DSH_ESBUILD_BINARY --version
```

cmd.exe

```bat
set "DSH_ESBUILD_BINARY=%CD%\tools\node_modules\@esbuild\win32-x64\esbuild.exe"
"%DSH_ESBUILD_BINARY%" --version
```

## 构建两个 flavor

Linux/macOS：

```bash
bash gradlew :app:assembleSystemDebug --console=plain
bash gradlew :app:assembleGeckoDebug --console=plain
```

Windows（PowerShell 或 cmd.exe）

```bat
.\gradlew.bat :app:assembleSystemDebug :app:assembleGeckoDebug --console=plain
```

产物分别位于 `app/build/outputs/apk/system/debug/` 和 `app/build/outputs/apk/gecko/debug/`。system 用系统 WebView，gecko 携带 GeckoView；两种 flavor 都是当前产品，不能把其中一种当作历史版本。

结构迁移中的局部 Kotlin 编译、历史 APK 检查与最终源码构建是不同证据。当前完成情况见[实施状态](../architecture/execution-status.md)，分层输入与执行规则见[测试手册](../runbooks/testing.md)。不因配置阶段或单 flavor 成功而宣布全量验收。

## 签名与版本

最终 applicationId 为 `com.dsh.android`、`com.dsh.webview`，均 15 字符，targetSdk 保持 28。library namespace 不受 15 字符限制。不要通过升 target 或改运行身份修构建错误。

[app 的签名配置](../../app/build.gradle.kts)从根目录 `keystore.properties` 读取 `storeFile`、`storePassword`、`keyAlias` 和 `keyPassword`。迁移时保留原密钥，核对 `storeFile` 指向的文件，建议使用相对于仓库根目录的路径和正斜杠。密钥和配置均不入库，勿在日志中输出凭据。缺少 `keystore.properties` 时 Gradle 可生成未签名包，不能作为正式候选。正式签名是老用户升级身份，必须离线备份并保持一致。debug 与 release 在同 flavor 下共用 applicationId，签名不同不能直接覆盖；默认不卸载自用包或清用户数据。

Linux/macOS：

```bash
bash gradlew :app:assembleSystemRelease --console=plain
bash gradlew :app:assembleGeckoRelease --console=plain
```

Windows（PowerShell 或 cmd.exe，先完成 [esbuild 配置](#windows-x64-构建准备)）

```bat
.\gradlew.bat :app:assembleSystemRelease :app:assembleGeckoRelease --console=plain
```

产物进入 `app/build/outputs/apk/<flavor>/release/`。正式发布需要双包 versionCode 一致、gecko versionName 对应 system 的 `-gecko` 后缀、证书一致。versionCode 单调递增；恢复旧行为通常发行更高 versionCode 的修复包，不能默认安装低版本。

跨机器复核时，为每个 flavor 分别记录构建提交、APK 的 SHA-256 和签名证书的 SHA-256。用 Android SDK Build Tools 的 `apksigner verify --print-certs` 逐包验签，并与已知正式证书比对。即使证书和 ZIP 条目一致，整包摘要也可能不同。切换分支会保留旧构建输出，检查现有 APK 只能说明该文件的情况。

2026-12-01 的啾灵互联 rc.16 配套包是例外的**同版内容更新记录**：Android `versionName` 保持 `0.5.3` / `0.5.3-gecko`、versionCode 保持 `117`，不代表增加了 Android 版本。夸克上传原包先由隔离 checkout 构建，再将源码与锁改动导入本机 `main`；其后在 `main` 上的再构建已完成签名校验，两个 APK 的全部 ZIP 条目分别与夸克原包 966 / 999 项一致，但整体 APK 摘要不同且再构建包未上传。精确摘要、npm 与 APK 内插件版本差别、验收边界见[rc.16 构建记录](../history/2026-12-01-jiuling-rc16.md)。复现构建所需的大型资产可从可信匹配 APK 校验恢复，步骤见[资产重建说明](regen-assets.md)。还须执行当前源码所需门禁，不能把既有 APK 检查或当时发布记录当作本轮新构建/真机验收。

## 本地候选与来源绑定

```bash
node tools/release/cli.mjs help
node --test tools/release/test/*.test.mjs
```

本地阶段为 `source-record`、`inspect`、`prepare`、`check`；参数和顺序见[runbook](../runbooks/release.md)。构建前记录源码，构建后准备不可变候选，绑定双包、运行资产锁、生成插件 manifest、证书、工具和真实门禁报告。

`inspect` 可检查旧 APK，但会明确 `unverified-existing-artifact`；源码陈旧时标记 stale。检查通过不证明旧 APK 包含当前修改。正式候选拒绝 dirty、缺来源绑定、未完成门禁和开发标记；`--development` 只供本地开发检查，不会升级为正式发布证明。不要在其他成员仍改源码时生成最终 source-record。

## 远端发布边界

本仓不附真实网盘 adapter。publish/promote/archive 只有显式提供 adapter 才能执行；命令会产生实际远端动作，需按用户授权的发布范围执行。默认构建、检查和测试均不调用这些阶段。

目录规则为 `jiulingShare/DSH APP/候选版本/<releaseId>` → `当前最新版` → `历史版本`。同一版本两个 flavor 一起检查、上传和提升。先保留旧双包快照，准确新双包均确认在“当前最新版”后才归档旧双包；部分失败保留状态并可幂等重试，不冒充全部完成。文件名、摘要、目录身份和真实结果以 runbook 及 CLI 核验为准，不凭旧 FID 或同名文件猜测。

## 结果与设备验收

验证报告分别记录用例、跳过、真实输入和证据。签名、清单、APK 内 ZIP/manifest 与生成资产一致性由发布检查完成；进程、桥、权限和用户状态由需要设备的层级验收。编译成功不代表页面已生效，手工产物检查也不能替代 fresh 构建与测试报告。

设备安装仅在任务明确需要且候选身份、签名及数据保全条件满足时执行；不默认卸载、降级或清数据。日志与诊断入口见[日志分册](logging.md)，资产生效判据见[asset-stamps](asset-stamps.md)。
