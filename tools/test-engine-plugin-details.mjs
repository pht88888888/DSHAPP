import test from 'node:test';
import assert from 'node:assert/strict';
import { validatePluginDetails } from './engine-plugin-details.mjs';
const root = 'node_modules/@deepseek-ai/example';
function fixture(detail = 'docs/DETAIL.zh.md') {
  return new Map([
    [`${root}/locale/zh.json`, JSON.stringify({meta: {detail}})],
    [`${root}/locale/en.json`, JSON.stringify({meta: {detail: 'docs/DETAIL.md'}})],
    [`${root}/docs/DETAIL.md`, 'Text-only detail'],
    [`${root}/docs/DETAIL.zh.md`, '![示例](preview.zh.svg)'],
    [`${root}/docs/preview.zh.svg`, '<svg/>'],
  ]);
}
test('resolves localized images relative to each document and allows text-only details', () => {
  assert.deepEqual(validatePluginDetails(fixture()), {bundles: 1, docs: 2, images: 1});
});
for (const missing of ['DETAIL.zh.md', 'preview.zh.svg']) test(`rejects trimmed ${missing}`, () => {
  const files = fixture(); files.delete(`${root}/docs/${missing}`);
  assert.throws(() => validatePluginDetails(files), /引用缺失/);
});
test('disallows references into a sibling package', () => {
  const files = fixture('../other/doc.md'); files.set('node_modules/@deepseek-ai/other/doc.md', 'x');
  assert.throws(() => validatePluginDetails(files), /越界/);
});
