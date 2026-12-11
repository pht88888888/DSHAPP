#!/usr/bin/env node
/**
 * 把 dsh-jiuling-link 的 npm tarball 转成 Android 出厂 profile bundle 资产。
 *
 * ## 为什么需要这个工具
 *
 * 啾灵互联的源码在独立插件仓，本仓不接受跨仓复制源码（见 AGENTS.md 工作区分工）。
 * 但它现在和 dsh-core-memory / dsh-preset-razor 一样走 **profile bundle**：
 * APK 里的 `jiuling-link.zip` 会被 `BuiltinPluginBundles` 解包到
 * `$DSH_HOME/node_modules/dsh-jiuling-link` 并登记进 profile，用户才能在
 * 「插件 → 已安装插件」里看到并自己开关。
 *
 * 出厂包格式要求 `package.json` 声明 `dsh.android.builtinId`（启动时校验出厂身份），
 * 而 npm 发布包没有这个字段。本工具只做两件事：
 *   1. 解包 tarball，把 `package.json` 补上 `dsh.android.builtinId`；
 *   2. 复用 `tooling/plugins/build.mjs` 的确定性 zip 写入器（排序、1980 时间、STORE）
 *      重新打包，并生成供 Kotlin 安装器逐文件校验的 manifest。
 *
 * 除 `package.json` 里的 `builtinId` 外，zip 内容与发布 tarball 逐字节一致；
 * `check --bundle` 会重新打包并比对每个字节。
 *
 * ## 用法
 *
 * ```bash
 * node tools/build-jiuling-builtin.mjs build --bundle <dsh-jiuling-link-x.y.z.tgz>
 * node tools/build-jiuling-builtin.mjs check                    # zip/manifest/锁一致性
 * node tools/build-jiuling-builtin.mjs check --bundle <tgz>     # 再与 tarball 逐字节复现
 * ```
 *
 * `build` 默认只写 `app/src/main/assets/`；当输出目录就是仓内资产目录时，同时把
 * `jiuling-link.zip` 与 `jiuling-link.manifest.json` 的最新摘要写进
 * `catalogs/runtime-assets.lock.json`（`--no-lock` 可关闭），避免资产与锁分两次手改。
 *
 * 产物：`app/src/main/assets/jiuling-link.zip` 与 `jiuling-link.manifest.json`。
 * 发布新插件版本时，除重跑 build 外还要同步：
 *   · `EmbeddedJiulingBundle` 的 version/sha256/size（市场页内置 tarball 兜底）
 *   · `BUILTIN_PLUGIN_BUNDLES` 的登记（仅首次）
 */
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, readdirSync, realpathSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createZip, readZip } from '../tooling/plugins/build.mjs';

export const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
export const ID = 'jiuling-link';
export const PACKAGE = 'dsh-jiuling-link';
export const ASSET = 'jiuling-link.zip';
export const MANIFEST = 'jiuling-link.manifest.json';
export const ASSETS = join(ROOT, 'app/src/main/assets');
export const LOCK = join(ROOT, 'catalogs/runtime-assets.lock.json');
export const LOCK_ASSET_ID = 'jiuling-link-zip';
export const LOCK_MANIFEST_ID = 'jiuling-link-manifest';
const sha256 = (data) => createHash('sha256').update(data).digest('hex');
const json = (value) => `${JSON.stringify(value, null, 2)}\n`;

function option(argv, name, fallback) {
  const index = argv.indexOf(`--${name}`);
  if (index < 0) return fallback;
  const value = argv[index + 1];
  if (!value || value.startsWith('--')) throw new Error(`--${name} 需要一个值`);
  return value;
}

function flag(argv, name) {
  return argv.includes(`--${name}`);
}

function walk(directory, prefix = '') {
  const files = [];
  for (const entry of readdirSync(directory, { withFileTypes: true }).sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0))) {
    const path = prefix ? `${prefix}/${entry.name}` : entry.name;
    if (entry.isSymbolicLink()) throw new Error(`插件包不接受符号链接: ${path}`);
    if (entry.isDirectory()) files.push(...walk(join(directory, entry.name), path));
    else if (entry.isFile()) files.push(path);
  }
  return files;
}

/** 解包 npm tarball，返回 `package/` 下的相对路径到内容。 */
export function unpackTarball(bundle) {
  const file = resolve(bundle);
  if (!existsSync(file) || !statSync(file).isFile()) throw new Error(`找不到插件 tarball: ${file}`);
  const temporary = mkdtempSync(join(tmpdir(), 'dsh-jiuling-builtin-'));
  try {
    const result = spawnSync('tar', ['-xzf', file, '-C', temporary], { encoding: 'utf8' });
    if (result.error) throw result.error;
    if (result.status !== 0) throw new Error(`解包失败: ${result.stderr || result.stdout}`);
    const packageRoot = join(temporary, 'package');
    if (!existsSync(packageRoot) || !statSync(packageRoot).isDirectory()) throw new Error('tarball 缺少 package/ 根目录');
    const canonical = realpathSync(packageRoot);
    const files = new Map();
    for (const path of walk(packageRoot)) {
      const target = resolve(packageRoot, path);
      if (!target.startsWith(canonical + sep) && target !== canonical) throw new Error(`tarball 路径越界: ${path}`);
      files.set(path, readFileSync(target));
    }
    const bytes = readFileSync(file);
    return { files, bytes, sha256: sha256(bytes) };
  } finally {
    rmSync(temporary, { recursive: true, force: true });
  }
}

/** 只补 `dsh.android.builtinId`，其余字节保持发布包原样（2 空格缩进、结尾换行）。 */
export function withBuiltinId(source) {
  const text = source.toString('utf8');
  const pkg = JSON.parse(text);
  if (pkg.name !== PACKAGE) throw new Error(`tarball 包名不符: ${pkg.name}`);
  if (!pkg.dsh?.bundle?.patch) throw new Error('tarball 缺少 dsh.bundle.patch');
  const existing = pkg.dsh.android?.builtinId;
  if (existing !== undefined && existing !== ID) throw new Error(`tarball 已声明其它 builtinId: ${existing}`);
  pkg.dsh.android = { ...(pkg.dsh.android ?? {}), builtinId: ID };
  const patched = Buffer.from(json(pkg));
  // 除新增字段外不应改动发布包格式；保持可审计的差异。
  const roundTrip = JSON.parse(source.toString('utf8'));
  if (!source.equals(Buffer.from(json(roundTrip)))) throw new Error('tarball package.json 不是受支持的 2 空格缩进格式，拒绝改写');
  return patched;
}

function digest(files) {
  const rows = [...files.keys()].sort().map((path) => [path, sha256(files.get(path))]);
  return sha256(JSON.stringify(rows));
}

/**
 * 生成 zip 与 manifest。
 *
 * `updateLock` 只应在输出目录就是仓内资产目录时开启；临时目录构建（测试、check
 * 复现）绝不能改写资产锁。
 */
export function build({ bundle, outDir = ASSETS, updateLock = resolve(outDir) === ASSETS }) {
  if (!bundle) throw new Error('build 需要 --bundle <tgz>');
  const unpacked = unpackTarball(bundle);
  const pkg = JSON.parse(unpacked.files.get('package.json').toString('utf8'));
  const files = new Map(unpacked.files);
  files.set('package.json', withBuiltinId(unpacked.files.get('package.json')));
  const asset = createZip(files);
  const contentDigest = digest(files);
  const manifest = {
    id: ID,
    package: PACKAGE,
    version: pkg.version,
    revision: `${pkg.version}+sha256.${contentDigest}`,
    source: {
      kind: 'npm-tarball',
      name: PACKAGE,
      version: pkg.version,
      sha256: unpacked.sha256,
      bytes: unpacked.bytes.length,
    },
    sourceDigest: digest(unpacked.files),
    builtinId: ID,
    asset: ASSET,
    assetSha256: sha256(asset),
    target: null,
    esbuildVersion: null,
    files: [...files.keys()].sort().map((path) => ({ path, size: files.get(path).length, sha256: sha256(files.get(path)) })),
  };
  const manifestBytes = Buffer.from(json(manifest));
  writeFileSync(join(outDir, ASSET), asset);
  writeFileSync(join(outDir, MANIFEST), manifestBytes);
  if (updateLock) updateLockFile({ manifest, manifestBytes, asset, source: manifest.source });
  return { manifest, asset, manifestBytes };
}

function lockEntry({ id, path, manifest, asset, manifestBytes, source, note }) {
  const bytes = id === LOCK_ASSET_ID ? asset : manifestBytes;
  return {
    id,
    path: relative(ROOT, path).replaceAll('\\', '/'),
    apkEntry: `assets/${id === LOCK_ASSET_ID ? ASSET : MANIFEST}`,
    bytes: bytes.length,
    sha256: sha256(bytes),
    source: { ...source },
    build: { status: 'source-recipe', note, abi: null },
  };
}

/** 把两个产物的摘要写进运行资产锁；其它条目逐字节保持不变。 */
export function updateLockFile({ manifest, manifestBytes, asset, source }) {
  const lock = JSON.parse(readFileSync(LOCK, 'utf8'));
  if (lock.schemaVersion !== 1 || !Array.isArray(lock.assets)) throw new Error('不支持的运行资产锁');
  const before = new Map(lock.assets.map((entry) => [entry.id, JSON.stringify(entry)]));
  const entries = [
    lockEntry({
      id: LOCK_ASSET_ID,
      path: join(ASSETS, ASSET),
      manifest,
      asset,
      manifestBytes,
      source,
      note: `node tools/build-jiuling-builtin.mjs build --bundle <${PACKAGE}-${manifest.version}.tgz>；zip 内 package.json 仅比 npm tarball 多 dsh.android.builtinId。`,
    }),
    lockEntry({
      id: LOCK_MANIFEST_ID,
      path: join(ASSETS, MANIFEST),
      manifest,
      asset,
      manifestBytes,
      source,
      note: `由 ${ASSET} 同步生成；安装器逐文件校验的 files[] 与 assetSha256 都在这里。`,
    }),
  ];
  for (const entry of entries) {
    const index = lock.assets.findIndex((existing) => existing.id === entry.id);
    if (index < 0) lock.assets.push(entry);
    else lock.assets[index] = entry;
  }
  // 单测/回归：只允许新增或更新这两个 id，其它资产锁条目一个字都不能动。
  for (const entry of lock.assets) {
    if (entries.some((ours) => ours.id === entry.id)) continue;
    const original = before.get(entry.id);
    if (original === undefined || original !== JSON.stringify(entry)) throw new Error(`资产锁意外改动了 ${entry.id}`);
  }
  writeFileSync(LOCK, json(lock));
  return { entries: entries.length };
}

function lockEntryById(id) {
  const lock = JSON.parse(readFileSync(LOCK, 'utf8'));
  return lock.assets.find((asset) => asset.id === id);
}

function verifyLockEntry(id, path, bytes) {
  const entry = lockEntryById(id);
  if (!entry) throw new Error(`运行资产锁缺少 ${id}（先跑 build）`);
  if (resolve(ROOT, entry.path) !== resolve(path)) throw new Error(`${id} 路径漂移: ${entry.path}`);
  if (entry.apkEntry !== `assets/${id === LOCK_ASSET_ID ? ASSET : MANIFEST}`) throw new Error(`${id} apkEntry 不符`);
  if (entry.bytes !== bytes.length || entry.sha256 !== sha256(bytes)) throw new Error(`${id} 字节数/SHA-256 与锁不一致`);
}

export function check({ bundle, outDir = ASSETS } = {}) {
  const assetPath = join(outDir, ASSET);
  const manifestPath = join(outDir, MANIFEST);
  const asset = readFileSync(assetPath);
  const manifestBytes = readFileSync(manifestPath);
  const manifest = JSON.parse(manifestBytes.toString('utf8'));
  // 契约 1：id / package / asset 与安装器 BuiltinPluginBundles.install() 的预期一致。
  if (manifest.id !== ID || manifest.package !== PACKAGE || manifest.asset !== ASSET) throw new Error('manifest 身份不符');
  // 契约 2：zip 的 SHA-256 必须等于 manifest.assetSha256。
  if (manifest.assetSha256 !== sha256(asset)) throw new Error('zip 与 manifest.assetSha256 不一致');
  const entries = readZip(asset);
  // 契约 3：manifest.files 与 zip 内每个非目录条目逐一匹配（多一个少一个都不行）。
  const listed = new Map(manifest.files.map((file) => [file.path, file]));
  if (entries.size !== listed.size) throw new Error(`zip 条目数 ${entries.size} 与 manifest ${listed.size} 不一致`);
  for (const [path, bytes] of entries) {
    const file = listed.get(path);
    if (!file) throw new Error(`manifest 缺少 zip 条目: ${path}`);
    if (file.size !== bytes.length || file.sha256 !== sha256(bytes)) throw new Error(`zip 条目与 manifest 不一致: ${path}`);
  }
  // 契约 4：包身份、bundle patch 与安装器一致。
  const pkg = JSON.parse(entries.get('package.json').toString('utf8'));
  if (pkg.name !== PACKAGE || pkg.version !== manifest.version) throw new Error('zip package.json 名称/版本与 manifest 不一致');
  if (pkg.dsh?.android?.builtinId !== ID) throw new Error('zip package.json 缺少 builtinId');
  if (!pkg.dsh?.bundle?.patch) throw new Error('zip package.json 缺少 dsh.bundle.patch');
  if (!entries.has(pkg.dsh.bundle.patch.replace(/^\.\//, ''))) throw new Error('zip 缺少 dsh.bundle.patch 指向的 patch');
  // 契约 5：资产锁逐字节覆盖两个产物。
  verifyLockEntry(LOCK_ASSET_ID, assetPath, asset);
  verifyLockEntry(LOCK_MANIFEST_ID, manifestPath, manifestBytes);
  if (bundle) {
    const directory = mkdtempSync(join(tmpdir(), 'dsh-jiuling-check-'));
    try {
      const rebuilt = build({ bundle, outDir: directory, updateLock: false });
      if (rebuilt.manifest.source.sha256 !== manifest.source.sha256 || rebuilt.manifest.source.bytes !== manifest.source.bytes) throw new Error('内置 tarball 与 manifest 记录的来源不一致');
      if (!asset.equals(rebuilt.asset)) throw new Error('zip 不是该 tarball 的确定性产物');
      if (!manifestBytes.equals(rebuilt.manifestBytes)) throw new Error('manifest 不是该 tarball 的确定性产物');
    } finally {
      rmSync(directory, { recursive: true, force: true });
    }
  }
  return {
    files: entries.size,
    version: manifest.version,
    bytes: asset.length,
    sha256: sha256(asset),
    revision: manifest.revision,
    builtinId: pkg.dsh.android.builtinId,
    patch: pkg.dsh.bundle.patch,
  };
}

function main(argv = process.argv.slice(2)) {
  const [command, ...rest] = argv;
  const outDir = resolve(option(rest, 'out-dir', ASSETS));
  const bundle = option(rest, 'bundle', null);
  if (command === 'build') {
    const { manifest, asset } = build({ bundle, outDir, updateLock: resolve(outDir) === ASSETS && !flag(rest, 'no-lock') });
    console.log(`已生成 ${ASSET}: ${asset.length} 字节, SHA-256 ${sha256(asset)}`);
    console.log(`manifest: ${manifest.package}@${manifest.version} revision ${manifest.revision} (${manifest.files.length} 个文件)`);
    if (resolve(outDir) === ASSETS) console.log(`已同步 ${LOCK_ASSET_ID} / ${LOCK_MANIFEST_ID} 到 catalogs/runtime-assets.lock.json`);
  } else if (command === 'check') {
    const result = check({ bundle, outDir });
    console.log(`出厂插件资产一致：${PACKAGE}@${result.version}，${result.files} 个文件，${result.bytes} 字节，SHA-256 ${result.sha256}`);
    console.log(`builtinId=${result.builtinId} patch=${result.patch} revision=${result.revision}；zip/manifest/资产锁三项均通过`);
  } else {
    throw new Error('用法: build --bundle <tgz> [--out-dir <dir>] [--no-lock] | check [--bundle <tgz>] [--out-dir <dir>]');
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try { main(); }
  catch (error) { console.error(error.message); process.exitCode = 1; }
}