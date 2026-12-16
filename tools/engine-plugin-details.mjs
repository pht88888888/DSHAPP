import assert from 'node:assert/strict';
import { posix } from 'node:path';
import { gunzipSync } from 'node:zlib';

// Runtime contract: a declared localized detail is mandatory (no README fallback).
// Parse USTAR prefix + name exactly as the Android installer does, without extracting files.
export function readEnginePluginFiles(compressed) {
  const tar = gunzipSync(compressed, { maxOutputLength: 512 * 1024 * 1024 });
  const files = new Map();
  for (let offset = 0; offset + 512 <= tar.length;) {
    const header = tar.subarray(offset, offset + 512);
    if (header.every(b => b === 0)) break;
    const field = (start, length) => header.toString('utf8', start, start + length).split('\0')[0];
    const size = Number.parseInt(field(124, 12).trim() || '0', 8);
    const prefix = field(345, 155);
    const path = (prefix ? `${prefix}/` : '') + field(0, 100);
    const type = field(156, 1);
    offset += 512;
    assert.ok(Number.isSafeInteger(size) && size >= 0 && offset + size <= tar.length, `引擎条目截断: ${path}`);
    assert.ok(['', '0', '5'].includes(type), `非设备可读的引擎条目: ${path}`);
    if (type !== '5' && path.startsWith('node_modules/@deepseek-ai/')) {
      assert.ok(!files.has(path), `重复条目: ${path}`);
      files.set(path, tar.subarray(offset, offset + size));
    }
    offset += Math.ceil(size / 512) * 512;
  }
  return files;
}

export function checkEngineDetails(compressed) {
  return validatePluginDetails(readEnginePluginFiles(compressed));
}

export function validatePluginDetails(files) {
  const bundles = new Set(), docs = new Set(), images = new Set();
  for (const [locale, bytes] of files) {
    const match = /^(node_modules\/@deepseek-ai\/[^/]+)\/locale\/[^/]+\.json$/.exec(locale);
    if (!match) continue;
    const detail = JSON.parse(bytes.toString()).meta?.detail;
    if (detail === undefined) continue;
    const root = match[1];
    const local = (base, path) => {
      assert.ok(typeof path === 'string' && path && !path.startsWith('/') && !path.includes('\\'), `非法路径: ${locale}`);
      const resolved = posix.join(base, path);
      assert.ok(resolved.startsWith(root + '/') && files.get(resolved)?.length, `${locale} 引用缺失或越界: ${resolved}`);
      return resolved;
    };
    assert.match(detail, /\.(?:md|markdown)$/i, locale);
    const doc = local(root, detail);
    bundles.add(root);
    if (docs.has(doc)) continue;
    docs.add(doc);
    const markdown = files.get(doc).toString().trim();
    assert.ok(markdown, `空详情: ${doc}`);
    for (const [, image] of markdown.matchAll(/!\[[^\n]*?\]\(\s*<?([^\s)>]+)>?[^)]*\)/g)) {
      images.add(local(posix.dirname(doc), image));
    }
  }
  assert.ok(docs.size, '内置引擎缺少全部插件详情声明');
  return { bundles: bundles.size, docs: docs.size, images: images.size };
}
