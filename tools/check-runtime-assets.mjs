#!/usr/bin/env node
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, statSync } from 'node:fs';
import { dirname, isAbsolute, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { readEnginePluginFiles, validatePluginDetails } from './engine-plugin-details.mjs';
import { readZip } from '../tooling/plugins/build.mjs';

// The compatibility overlay replaces the engine clients, so each copy must work independently.
export function checkWorkspacePreviewClients(files, archive, prefix) {
  const errors = [];
  function check(pkg, markers) {
    const path = `${prefix}/${pkg}/lib/client.js`;
    const source = files.get(path)?.toString('utf8');
    if (!source) return errors.push(`${archive} 缺少或为空: ${path}`);
    for (const [label, pattern] of markers) {
      if (!pattern.test(source)) errors.push(`${archive} ${path} 缺少 ${label}`);
    }
  }
  check('dsh-api-session-controller', [
    ['workspace.files.imagePreview', /\bworkspace\.files\.imagePreview\b/],
    ['1280', /\b1280\b/],
    ['workspace.files.preview', /\bworkspace\.files\.preview\b/],
  ]);
  check('dsh-client-ui-sidebar-documentpreview', [
    ['jiulingPreview', /\bjiulingPreview\b/],
    ['data-jl-original', /\bdata-jl-original\b/],
    ['原图读取 readBytes(..., {original:true})', /\.readBytes\s*\(\s*[\w$]+\s*,\s*[\w$]+\s*,\s*\{\s*original\s*:\s*(?:true|!0)\s*,?\s*\}\s*\)/],
  ]);
  if (errors.length) throw new Error(errors.join('\n'));
}

export const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
export function checkRuntimeAssets({ root = ROOT, lockPath = join(root, 'catalogs/runtime-assets.lock.json') } = {}) {
  const lock = JSON.parse(readFileSync(lockPath, 'utf8'));
  assert.equal(lock.schemaVersion, 1, '不支持的运行资产锁');
  assert.ok(lock.assets.length > 0, '运行资产锁不能为空');
  const names = new Set();
  for (const asset of lock.assets) {
    assert.ok(!names.has(asset.id), `重复资产 ${asset.id}`);
    names.add(asset.id);
    const path = resolve(root, asset.path);
    const local = relative(root, path);
    assert.ok(!isAbsolute(local) && local !== '..' && !local.startsWith('../'), `资产越界 ${asset.path}`);
    assert.ok(asset.apkEntry.startsWith('assets/') && !asset.apkEntry.split('/').includes('..'), `非法 APK 路径 ${asset.apkEntry}`);
    assert.match(asset.sha256, /^[a-f0-9]{64}$/);
    let data;
    try { assert.ok(statSync(path).isFile()); data = readFileSync(path); }
    catch (error) { throw new Error(`缺少真实运行输入 ${asset.path}：${error.message}；请提供锁定资产，不能用跳过代替通过。`); }
    assert.equal(data.length, asset.bytes, `${asset.id} 字节数漂移`);
    assert.equal(createHash('sha256').update(data).digest('hex'), asset.sha256, `${asset.id} SHA-256 漂移`);
    if (asset.id === 'engine') {
      const files = readEnginePluginFiles(data);
      validatePluginDetails(files);
      checkWorkspacePreviewClients(files, asset.apkEntry, 'node_modules/@deepseek-ai');
    } else if (asset.id === 'webview-compat') {
      checkWorkspacePreviewClients(readZip(data), asset.apkEntry, 'engine');
    }
  }
  return { assets: lock.assets.length, skipped: 0 };
}
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try { const result = checkRuntimeAssets(); console.log(`运行资产锁通过：${result.assets} 项逐字节摘要一致，${result.skipped} 跳过`); }
  catch (error) { console.error(error.message); process.exitCode = 1; }
}
