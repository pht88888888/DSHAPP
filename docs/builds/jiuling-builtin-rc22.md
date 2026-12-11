# 出厂内置啾灵互联（0.2.1-rc.22）出包记录

2026-12-11 构建。本版把 `dsh-jiuling-link` 加入出厂内置插件名单，全新安装 APK 后
「插件 → 已安装插件」直接可见且已启用，版本 `0.2.1-rc.22`。

## 产物身份

| 包 | 文件 | 字节数 | SHA-256 |
|---|---|---|---|
| System（`com.dsh.android`） | `app/build/outputs/apk/system/release/app-system-release.apk` | 139,398,216 | `e1e25cdf0ac6522cba0e84fecd44a16bab2954ba9598afe57e394ee57800ca85` |
| Gecko（`com.dsh.webview`） | `app/build/outputs/apk/gecko/release/app-gecko-release.apk` | 222,507,155 | `bef5122becb9c87af9a9e6f48bba51865153904e0438f4f6f1821c7d9ddf90b3` |

应用版本未改动，仍是 `versionCode 117` / `versionName 0.5.3`（Gecko 为 `0.5.3-gecko`）。
**认包请用上面的 SHA-256 与字节数，不要用版本号区分。** 构建产物位于 `build/`，
按仓库规矩不入 Git。

```sh
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ANDROID_HOME=/opt/android-sdk \
  bash gradlew :app:assembleSystemRelease :app:assembleGeckoRelease --offline --console=plain
# BUILD SUCCESSFUL in 45s
```

## 内置资产

| 资产 | 字节数 | 说明 |
|---|---|---|
| `app/src/main/assets/jiuling-link.zip` | 1,860,388 | 出厂 bundle，64 个文件；由 `tools/build-jiuling-builtin.mjs` 从 npm tarball 生成 |
| `app/src/main/assets/jiuling-link.manifest.json` | 10,951 | `assetSha256` + 逐文件 size/sha256；`revision` = `0.2.1-rc.22+sha256.06910ace…` |
| `app/src/main/assets/jiuling-link-bundle.bin` | 342,429 | stage 到 `$DSH_HOME/jiuling-link/releases/` 的兜底包，同步升到 rc.22 |

zip 内的 `package.json` 相比 npm tarball **只多** `dsh.android.builtinId: "jiuling-link"`
（`BuiltinPluginBundles.install()` 的强制校验项）。插件源码不在本仓，生成脚本只读取
插件仓的 tarball，不复制代码。

## 验收结果

| 检查 | 结果 |
|---|---|
| 契约自检（zip sha256 == manifest、manifest.files 与 zip 逐文件匹配、`builtinId`、`cordis.patch.yml` 存在） | PASS（64/64） |
| `node tools/check-runtime-assets.mjs` | 通过：18 项逐字节摘要一致，0 跳过 |
| `DSH_ENGINE_PACKAGE=… node --test …/BuiltinPluginBootstrap.test.mjs` | 13/13 通过 |
| `bash gradlew :app:compileSystemReleaseKotlin` | BUILD SUCCESSFUL |
| 双包 assemble | BUILD SUCCESSFUL |
| 手机实装 | 卸载旧包后全新安装 System 包：`Success`；`firstInstallTime == lastUpdateTime`；`base.apk` 139,398,216 字节与产物一致 |

`BuiltinPluginBootstrap.test.mjs` 需要 `DSH_ENGINE_PACKAGE` 指向已安装的
`@deepseek-ai/dsh/package.json`；`./gradlew` 在本机无执行权限，需用 `bash gradlew`。