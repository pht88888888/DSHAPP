import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import test from 'node:test';

// Source structure only. Runtime layout, playback and first frame require a device.
const res = new URL('../main/res/', import.meta.url);
const activity = readFileSync(new URL('../main/java/com/dsh/android/ui/MainActivity.kt', import.meta.url), 'utf8');
const parsed = spawnSync('python3', ['-c', `
import json, sys, xml.etree.ElementTree as ET
from pathlib import Path
res = Path(sys.argv[1])
prefix = '{http://schemas.android.com/apk/res/android}'
style = ET.parse(res / 'values/wanjian.xml').find("style[@name='BootTool']")
styles = {'@style/BootTool': {item.attrib['name'].removeprefix('android:'): item.text for item in style}}
def convert(element):
    return {
        'tag': element.tag,
        'attrs': {**styles.get(element.get('style'), {}), **{key.removeprefix(prefix): value for key, value in element.attrib.items()}},
        'children': [convert(child) for child in element],
    }
print(json.dumps([convert(ET.parse(res / 'layout' / f).getroot()) for f in ['activity_main.xml', 'boot_tools.xml']]))
`, res.pathname], { encoding: 'utf8' });
assert.equal(parsed.status, 0, parsed.stderr);
const [root, drawer] = JSON.parse(parsed.stdout);
const byId = new Map();
const parents = new Map();
function index(node, parent) {
  parents.set(node, parent);
  if (node.attrs.id) {
    const id = node.attrs.id.replace('@+id/', '');
    assert.ok(!byId.has(id), `Duplicate view ID: ${id}`);
    byId.set(id, node);
  }
  for (const child of node.children) index(child, node);
}
index(root, null);
index(drawer, null);
function view(id) {
  assert.ok(byId.has(id), `Missing native view ID: ${id}`);
  return byId.get(id);
}
function isWithin(node, ancestor) {
  for (let current = node; current; current = parents.get(current)) if (current === ancestor) return true;
  return false;
}
function wrapping(attrs) {
  assert.equal(attrs.layout_height, 'wrap_content');
  for (const limit of ['maxLines', 'lines', 'singleLine', 'ellipsize', 'maxHeight', 'height']) {
    assert.equal(attrs[limit], undefined, `No truncation via ${limit}`);
  }
}
const nativeActions = ['overlayLogs', 'overlayExport', 'overlayImport', 'overlayRepair'];

test('native artwork keeps the independent official host and real progress', () => {
  assert.equal(view('webContainer').tag, 'FrameLayout');
  assert.equal(view('webContainer').children.length, 0);
  assert.deepEqual(root.children, [view('webContainer'), view('overlay')]);
  assert.equal(view('overlay').attrs.background, '@drawable/boot_background');
  assert.equal(view('bootAnim').tag, 'com.dsh.android.ui.BootAnimationView');
  assert.equal(view('bootAnim').attrs.layout_width, 'match_parent');
  assert.equal(view('overlayTitle').attrs.src, '@drawable/wanjian_signature');
  assert.equal(view('bootProgress').attrs.indeterminate, 'false');
  assert.equal(view('bootProgress').attrs.visibility, 'gone');
  assert.match(activity, /progress = state.percent \/ 100f/);
});

test('bounded scroll, decorative media and pinned native drawer trigger are siblings', () => {
  const scroll = view('overlayContentScroll');
  const actions = view('overlayActions');
  assert.equal(view('overlay').tag, 'com.dsh.android.ui.BootLayout');
  assert.deepEqual(view('overlay').children, [view('bootAnim'), scroll, actions]);
  assert.equal(scroll.tag, 'ScrollView');
  assert.equal(scroll.attrs.fillViewport, 'true');
  assert.equal(scroll.children.length, 1);
  assert.equal(scroll.children[0].attrs.layout_height, 'wrap_content');
  assert.equal(actions.attrs.layout_height, 'wrap_content');
  assert.equal(actions.attrs.visibility, undefined);
  assert.deepEqual(actions.children, [view('overlayTools')]);
  assert.match(activity, /binding\.overlayTools\.setOnClickListener \{ openBootTools\(\) \}/);
});

test('full error detail and both manual recovery controls stay scrollable', () => {
  const scroll = view('overlayContentScroll');
  for (const id of ['overlayTitle', 'overlayText', 'overlayHint', 'overlayRetry', 'overlayShowPage']) {
    assert.ok(isWithin(view(id), scroll), id);
  }
  for (const id of ['overlayText', 'overlayHint']) wrapping(view(id).attrs);
  assert.equal(view('overlayHint').attrs.layout_width, 'match_parent');
  assert.match(activity, /binding\.overlayHint\.text = hint\.orEmpty\(\)/);
  assert.match(activity, /firstFrame\.await\(::hideOverlay\)/);
});

test('native sheet scrolls on short screens and all four real actions are wired independently of startup', () => {
  assert.equal(drawer.tag, 'androidx.core.widget.NestedScrollView');
  const open = activity.slice(activity.indexOf('private fun openBootTools()'), activity.indexOf('private fun initializeMainUi()'));
  assert.doesNotMatch(open, /engine\.|web\?|bootOverlay\./);
  for (const id of nativeActions) {
    assert.ok(isWithin(view(id), drawer));
    assert.ok(!isWithin(view(id), view('overlayContentScroll')));
    assert.ok(open.includes(`tools.${id}.setOnClickListener`));
  }
  for (const call of ['openLogViewer("overlay")', 'BackupDialog.showExport', 'BackupDialog.showImport', 'RepairProtocol.AUTH_ACTIVITY']) {
    assert.ok(open.includes(call), call);
  }
});

test('tools remain visible, focusable, wrapping and at least 48dp tall', () => {
  for (const id of ['overlayTools', ...nativeActions]) {
    const attrs = view(id).attrs;
    wrapping(attrs);
    assert.ok(Number.parseFloat(attrs.minHeight) >= 48 && attrs.minHeight.endsWith('dp'), id);
    assert.equal(attrs.visibility, undefined);
    assert.equal(attrs.clickable, 'true');
    assert.equal(attrs.focusable, 'true');
    if (id !== 'overlayTools') assert.equal(attrs.layout_width, 'match_parent');
  }
});
