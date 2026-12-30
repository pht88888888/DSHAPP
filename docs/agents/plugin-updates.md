# 内置插件与市场更新

内置插件随 APK 出厂可用，不依赖联网首次安装。维护者发布 npm 新版本后，用户在市场直接点更新；保留启用状态。兼容的 Host 与页面插件分别由官方 HMR 应用，只有接口明确返回需要重启时才提示重启。页面加载失败、等待同步、需要刷新与 Host 已应用分开显示。

## 组件来源与产物

[catalogs/plugin-components.json](../../catalogs/plugin-components.json) 是 APK 插件资产的唯一组件清单，记录源码、zip、入口和客户端文件。规范实现 [tooling/plugins/build.mjs](../../tooling/plugins/build.mjs) 对客户端统一编译到 Chrome 73，生成固定顺序、时间与权限的 zip，以及包含包版本、源码摘要、工具版本、逐文件摘要的 manifest。[旧 tools 入口](../../tools/build-plugin-components.mjs)仅薄转调，不维护第二份清单。

Android 聚合包源码位于 `plugins/android/bundle`，14 个组件位于 `plugins/android/components/<package>`，多模态、核心记忆与预设等独立包位于 `plugins/standalone/<package>`。按 catalog 的 source/entry 定位源码，不再从旧平铺目录生成产物。

```bash
node tools/build-plugin-components.mjs build --out-dir app/build/generated/plugin-components
node tools/build-plugin-components.mjs check --out-dir app/build/generated/plugin-components
node tools/build-plugin-components.mjs pack-check
node --test tools/test-plugin-components.mjs
```

Gradle 的 `buildBuiltinPluginAssets` 预构建任务生成并校验整组插件后安装资产；保留现有软链对象。不要再手工压缩插件目录，也不要只改 Kotlin 版本戳。运行时以组件 manifest 的内容摘要作为出厂版本判据。

插件 npm 发布内容必须包含 `package.json`、`dsh.bundle` 指向的 patch 与实际入口。发布操作独立执行；`pack-check` 仅检查真实 tarball 内容，不发布包。

## 版本与用户状态归属

出厂包保存在 `$DSH_HOME/node_modules/<package>`，位于 profile 的 pnpm workspace 之外。profile 通过 `dependencies` 的 `link:<绝对路径>` 与 `dsh.profile.bundles` 登记，官方管理器负责启用状态。包声明 `dsh.android.builtinId`，与组件清单的 ID 对应。

登记标记只表示“已经登记过”，不能随版本变化；用户关闭或卸载后，重启与 APK 升级都不得重新启用。既有 registry 依赖优先于出厂链接，APK 不能覆盖它。更新失败时保留独立的旧版恢复结果，不能将配置写入成功当成运行成功。

首次从本地出厂链接转为 registry 版本使用官方更新事务。Android 定向适配仅允许组件白名单、包元数据与实际出厂路径均匹配的本地链接；其他本地包继续遵循官方限制。市场始终调用 `listBundles`、`listVersions` 和 `updateBundle`，不执行自己的 pnpm 安装器。

## 精确版本与结果反馈

新安装传递 `name@version` 与 `saveExact:true`。更新传递本次官方版本查询选出的兼容稳定版本，以及返回的 registry；官方更新内部固定精确版本并保持 enabled。实际版本同时核对更新结果与安装清单。

pnpm 11 默认的 minimum release age 不会把精确版本静默换成旧版；用户显式启用严格等待策略时，保留策略并展示原始错误。不要全局禁用等待期。

首次安装的构建脚本审批可携带原始精确目标重试。官方 `updateBundle` 的 options 只接受 registry 与 requestId，更新遇到脚本审批阻塞时展示原始失败、待审批包及旧版恢复结果；不能将 approvedBuilds 塞入更新调用，也不能伪装成直接安装重试。

`application=applied` 仅证明 Host 已应用。页面插件需观测目标模块修订变化、同步结束且对应 fiber 激活；失败与 release change 分别提示加载失败或刷新。没有这些证据时保持“尚未确认同步”。

## Android 包与内部组件

用户只看到一个 `dsh-android-bundle` 插件包，详情页通过官方 bundle patch 展示 14 个 Android 组件。核心记忆与预设保持独立。内部源码仍按职责拆分；不能把代码模块拆分等同于增加顶层插件条目。

基础 `dsh-android-mobile` 负责布局和已有 UI 适配，不依赖账户余额。设置、宿主连接和余额分别由 `dsh-android-mobile-settings`、`dsh-android-host-bridge` 与 `dsh-android-balance` 负责；各自释放计时器、监听器、观察器和迟到请求。

聚合包携带原名组件依赖，保持官方客户端扫描和模块标识正常工作；不修改引擎的客户端包名解析规则。统一构建器生成聚合包，发布时使用构建输出的 `npm/dsh-android-bundle` 完整目录。旧出厂组件链接首次迁移到聚合包，保留组件配置、禁用与卸载状态；用户选择的市场版本继续优先。

引擎兼容资产只拥有官方 dist 与 engine 客户端文件；不能再包含覆盖 Android 插件的 mobileui 树。compat manifest 记录引擎、polyfill、目标和工具摘要及逐文件摘要。Windows 入口转调同一个 Node 构建器。

## 验证入口

市场行为：在 `plugins/android/components/dsh-android-market` 使用其锁定依赖并运行 `npm test`。移动插件、桥协议、出厂登记与更新适配分别执行所属目录的行为测试。结构和协议检查执行 `bash tools/check-architecture.sh` 与模块守卫；真实引擎、双 flavor、APK 内容和设备验证按[分层测试手册](../runbooks/testing.md)显式输入，不以 fixture 或局部编译代替。视觉与交互变化由用户验收。

引擎源码补丁由 `EngineFilePatches.kt` 的 11 类注册项维护，管理器只负责顺序和日志；`node tools/verify-engine-anchors.mjs` 在真实引擎归档副本上运行同一 Kotlin 注册表，再验证内置更新事务。图片 MIME 补丁必须在兼容资产安装后应用，避免兼容客户端覆盖补丁。

出厂登记测试依赖真实官方模板与解析器，不放入默认的无引擎资产 CI。显式指定引擎包路径后执行：

```bash
DSH_ENGINE_PACKAGE=<engine>/node_modules/@deepseek-ai/dsh/package.json \
  node --test runtime/engine/src/main/java/com/dsh/android/engine/BuiltinPluginBootstrap.test.mjs
```

远程插件不属于 APK 出厂组件清单。正式开发、测试与发包进入[独立仓库](https://github.com/pht88888888/dsh-jiuling-remote-plugins)对应的 `dsh-remote-mobile`、`dsh-remote-desktop`；先核对真实 npm 发布 tarball，再评估候选源码，流程与未解决差异见[来源审计](../architecture/remote-plugin-provenance.md)。

本仓 `remote-plugin/mobile`、`remote-plugin/desktop` 为 reference-only 历史副本，不是安装、测试、打包或发布入口。保留旧差异证据及独有 `pair-server` 和历史集成测试，不能随目录退役一并删除。审计时 npm 精确版本为 mobile 1.2.105、desktop 1.0.56；独立 master 虽然版本号相同，仍有 8 项发布运行文件差异，两个 npm gitHead 在独立仓库不可解析。最新版本必须重新查询，不用旧副本或同版本源码覆盖真实发布基线。

## 啾灵互联独立插件

啾灵互联由独立包 `jiuling-link` 提供，不属于 Android 14 个组件的聚合 bundle。核对出厂版本时，查看[运行资产锁](../../catalogs/runtime-assets.lock.json)中 `jiuling-link-zip`、`jiuling-link-manifest` 和 `jiuling-link-bundle` 的来源与摘要。出厂 ZIP 增加 `dsh.android.builtinId`，后备归档增加 `private: true`，不能直接拿源 tarball 的摘要校验这两份产物。已有 profile 以登记的插件为先，不能只凭 APK 版本判断实际运行版本。

[2026-12-30 双包](../CHANGELOG.md)内置 `jiuling-link@0.4.4-rc.2.2`（npm `next`），要求 DSH `0.4.0-rc.2`。[2026-12-29 双包候选](../history/2026-12-29-dsh-040-rc2.md)的 `.2.1` 插件没有发布到 npm，也没有新版的心跳和网络修复。

手机端显示“暂无工作区”时，需在桌面按设备核验授权并明确选择共享范围。该字样本身不表示远端离线。
