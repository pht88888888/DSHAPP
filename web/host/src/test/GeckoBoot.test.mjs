import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';

// Exercise the actual page-world script (not a second implementation of the redirect).
const host = readFileSync(new URL('../gecko/java/com/dsh/android/web/GeckoWebHost.kt', import.meta.url), 'utf8');
const origin = 'http://127.0.0.1:39205';
const script = host.match(/val TOKEN_FOLLOW_JS = """([\s\S]*?)"""\.trimIndent/)[1].replace('__ENGINE_ORIGIN__', origin);
const index = '<html><script type="module" src="./assets/index.js"></script><div id="root"></div></html>';
async function replay({ href = origin + '/', body = 'forbidden', root = false, code = 200, html = index,
  type = 'text/html; charset=UTF-8', final = origin + '/', stale = false, fail = false } = {}) {
  const requests = [], jumps = [], timers = [];
  const location = Object.assign(new URL(href), { replace: path => jumps.push(new URL(path, href).href) });
  const document = { body: { textContent: body }, getElementById: id => id === 'root' && root };
  const context = { URL, location, document, AbortSignal, setInterval: fn => timers.push(fn), clearInterval() {},
    fetch: async (path, init) => {
      requests.push({ url: new URL(path, href).href, init });
      if (fail) throw Error('offline');
      if (stale) root = true;
      return { ok: code === 200, status: code, url: final, headers: new Headers({ 'content-type': type }), text: async () => html };
    } };
  context.window = context; context.top = context;
  runInNewContext(script, context, { timeout: 1000 });
  // The old follower needed two ticks before the first request.
  for (const tick of timers) { tick(); tick(); }
  await new Promise(resolve => setImmediate(resolve));
  return { requests, jumps };
}

test('Gecko 303 后裸首页显示 forbidden：同源验证已有登录后仅替换一次首页', async () => {
  const { requests, jumps } = await replay();
  assert.deepEqual(jumps, [origin + '/']);
  assert.deepEqual(requests.map(r => r.url), [origin + '/']);
  assert.equal(requests[0].init.mode, 'same-origin');
  assert.equal(requests[0].init.credentials, 'same-origin');
  assert.equal(requests[0].init.referrerPolicy, 'no-referrer');
});
test('Gecko 停在空白启动入口时只交换当前 URL，转到无参数首页', async () => {
  const href = origin + '/?token=fixture';
  const { requests, jumps } = await replay({ href, body: '' });
  assert.deepEqual(requests.map(r => r.url), [href]);
  assert.deepEqual(jumps, [origin + '/']);
});
test('Gecko 真拒绝、非首页响应、断网或渲染已恢复时不盲跳', async () => {
  for (const extra of [{ code: 401 }, { code: 403 }, { code: 503 }, { stale: true }, { fail: true },
    { html: '<html>login</html>' }, { type: 'text/plain' }, { final: origin + '/different' }, { final: 'http://127.0.0.1:39206/' }]) {
    for (const href of [origin + '/?token=fixture', origin + '/']) {
      const { jumps } = await replay({ href, ...extra });
      assert.deepEqual(jumps, [], JSON.stringify(extra));
    }
  }
});
test('Gecko 正常页面、其他端口及非入口文档不参与恢复', async () => {
  for (const extra of [{ root: true }, { body: 'other error' }, { href: origin + '/?q=1' },
    { href: 'http://127.0.0.1:39206/?token=fixture' }, { href: origin + '/api?token=fixture' }]) {
    assert.deepEqual(await replay(extra), { requests: [], jumps: [] });
  }
});
