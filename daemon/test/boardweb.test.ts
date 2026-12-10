import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import vm from 'node:vm';

const html = readFileSync(join(import.meta.dirname, '..', 'web', 'board.html'), 'utf8');
const script = /<script>([\s\S]*)<\/script>/.exec(html)![1]!;
/** Only the pure helpers block, run without a DOM. */
function pure(): any {
  const start = script.indexOf('const Pure = (() => {');
  const end = script.indexOf("if (typeof module !== 'undefined') module.exports = Pure;");
  const ctx: any = { atob: (b: string) => Buffer.from(b, 'base64').toString('binary') };
  vm.runInNewContext(`${script.slice(start, end)}; this.Pure = Pure;`, ctx);
  return ctx.Pure;
}
const raw = pure();
/** Results come from another realm (vm); compare plain JSON copies. */
const P: any = new Proxy(raw, { get: (t, k) => (typeof t[k] === 'function' && k !== 'history' ? (...a: any[]) => { const r = t[k](...a); return r && typeof r === 'object' ? JSON.parse(JSON.stringify(r)) : r; } : t[k]) });
const b64 = (s: string) => Buffer.from(s).toString('base64');
const n = (id: string, x: number, y: number, w = 100, h = 40) => ({ id, type: 'rect', x, y, w, h, props: {} });

test('the script contains no literal </script (an HTML parser would end the script there)', () => {
  assert.equal(html.match(/<\/script/gi)!.length, 1);
});

test('the page never builds HTML from strings (no injection sinks)', () => {
  for (const bad of ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'document.write', 'eval(', 'new Function']) assert.ok(!script.includes(bad), bad);
});

test('client pages talk only to their own origin; owner pages only through the app bridge', () => {
  assert.match(script, /location\.host\}\$\{base\}ws/);
  assert.ok(!/fetch\(/.test(script));
  assert.match(script, /B\.postMessage\(JSON\.stringify\(\{ t: 'request'/);
});

test('snap: grid, and nearby edges win', () => {
  assert.equal(P.snap(13), 16);
  assert.equal(P.snap(13, [12]), 12);
  assert.equal(P.snap(13, [30]), 16);
});

test('moveNodes snaps the lead node to another node edge', () => {
  const nodes = [n('a', 0, 0), n('b', 200, 0)];
  const out = P.moveNodes(nodes, ['a'], 97, 3); // a's left edge near b's left (200)? no: x=97 → snaps to 96 grid or 100 (center of nothing)…
  assert.equal(out[0].y, 0);
  assert.ok(out[0].x % 8 === 0 || [200, 250, 300].includes(out[0].x));
  const out2 = P.moveNodes(nodes, ['a'], 198, 0);
  assert.equal(out2[0].x, 200);
  assert.deepEqual(out2[1], nodes[1]);
});

test('align left / center / bottom', () => {
  const nodes = [n('a', 10, 10, 100, 40), n('b', 50, 100, 20, 20)];
  assert.deepEqual(P.align(nodes, ['a', 'b'], 'left').map((x: any) => x.x), [10, 10]);
  assert.deepEqual(P.align(nodes, ['a', 'b'], 'center').map((x: any) => x.x), [10, 50]);
  assert.deepEqual(P.align(nodes, ['a', 'b'], 'bottom').map((x: any) => x.y + x.h), [120, 120]);
  assert.deepEqual(P.align(nodes, ['a'], 'left'), nodes); // one node: unchanged
});

test('group keeps positions; ungroup restores them', () => {
  const nodes = [n('a', 10, 20), n('b', 50, 100), n('c', 0, 0)];
  const g = P.group(nodes, ['a', 'b'], 'g1');
  assert.equal(g.length, 2);
  const grp = g.find((x: any) => x.id === 'g1');
  assert.deepEqual([grp.x, grp.y, grp.w, grp.h], [10, 20, 140, 120]);
  const back = P.ungroup(g, 'g1');
  assert.deepEqual(back.filter((x: any) => x.id !== 'c').map((x: any) => [x.id, x.x, x.y]), [['a', 10, 20], ['b', 50, 100]]);
});

test('duplicate offsets the copies and returns their ids', () => {
  let i = 0;
  const r = P.duplicate([n('a', 0, 0)], ['a'], () => `n${++i}`);
  assert.equal(r.nodes.length, 2);
  assert.deepEqual(r.ids, ['n1']);
  assert.deepEqual([r.nodes[1].x, r.nodes[1].y], [16, 16]);
});

test('history: undo, redo, and a new change clears redo', () => {
  const h = P.history([1]);
  h.push([2]); h.push([3]);
  assert.deepEqual(JSON.parse(JSON.stringify(h.undo())), [2]);
  assert.deepEqual(JSON.parse(JSON.stringify(h.redo())), [3]);
  h.undo(); h.push([9]);
  assert.equal(h.canRedo(), false);
  assert.deepEqual(JSON.parse(JSON.stringify(h.get())), [9]);
});

test('srcdoc inlines the bundled Tailwind script and local CSS, leaves remote ones alone', () => {
  const files = {
    'index.html': b64('<html><head><script src="_rc/tailwind.js"></script><link rel="stylesheet" href="s.css"><script src="https://x.test/a.js"></script></head><body>Hé</body></html>'),
    '_rc/tailwind.js': b64('window.tw=1;</script>'),
    's.css': b64('body{color:red}'),
  };
  const d = P.srcdoc(files);
  assert.match(d, /<script\s*>window\.tw=1;<\\\/script><\/script>/);
  assert.match(d, /<style>body\{color:red\}<\/style>/);
  assert.match(d, /src="https:\/\/x\.test\/a\.js"/);
  assert.match(d, /Hé/);
});

test('startFrame picks a frame with no incoming arrow; nextSpot goes to the right', () => {
  const board = { frames: [{ id: 'a', x: 0, y: 0, w: 100, h: 100 }, { id: 'b', x: 200, y: 0, w: 100, h: 100 }], links: [{ from: 'b', to: 'a' }] };
  assert.equal(P.startFrame(board).id, 'b');
  assert.deepEqual(P.nextSpot(board.frames), { x: 380, y: 0 });
  assert.deepEqual(P.nextSpot([]), { x: 0, y: 0 });
});

test('snapFrame: edges and centres of other frames attract, within the threshold only', () => {
  const frames = [{ id: 'a', x: 0, y: 0, w: 100, h: 100 }, { id: 'b', x: 300, y: 50, w: 100, h: 100 }];
  const near = P.snapFrame(frames, 'b', 103, 52, 100, 100, 6); // b's left is 3 from a's right edge (100); its top is 2 from a's centre line (50)
  assert.deepEqual([near.x, near.y], [100, 50]);
  assert.deepEqual(near.guides, [{ axis: 'x', at: 100 }, { axis: 'y', at: 50 }]);
  const far = P.snapFrame(frames, 'b', 160, 160, 100, 100, 6);
  assert.deepEqual([far.x, far.y, far.guides.length], [160, 160, 0]);
  const alone = P.snapFrame([frames[0]], 'a', 2, 2, 100, 100, 6); // a frame never snaps to itself
  assert.deepEqual([alone.x, alone.y, alone.guides.length], [2, 2, 0]);
});

test('zoomAround keeps the chosen point still and clamps the zoom', () => {
  const v = { x: 100, y: 50, k: 1 };
  const z = P.zoomAround(v, 2, 300, 250);
  assert.equal(z.k, 2);
  assert.equal((300 - z.x) / z.k, (300 - v.x) / v.k); // the world point under (300, 250) did not move
  assert.equal((250 - z.y) / z.k, (250 - v.y) / v.k);
  assert.equal(P.zoomAround(v, 99, 0, 0).k, 3);
  assert.equal(P.zoomAround(v, 0.001, 0, 0).k, 0.05);
});

test('resizeRect: the opposite corner stays put and the size has a minimum', () => {
  const r = { x: 100, y: 100, w: 200, h: 200 };
  assert.deepEqual(P.resizeRect(r, 'se', 50, 20), { x: 100, y: 100, w: 250, h: 220 });
  assert.deepEqual(P.resizeRect(r, 'nw', 50, 20), { x: 150, y: 120, w: 150, h: 180 });
  assert.deepEqual(P.resizeRect(r, 'ne', 10, -30), { x: 100, y: 70, w: 210, h: 230 });
  assert.deepEqual(P.resizeRect(r, 'sw', -500, 0), { x: -400, y: 100, w: 700, h: 200 });
  const tiny = P.resizeRect(r, 'nw', 500, 500); // dragged past the opposite corner: stops at the minimum, bottom-right stays at (300, 300)
  assert.deepEqual(tiny, { x: 260, y: 260, w: 40, h: 40 });
});

test('filterFrames matches titles without regard to case', () => {
  const frames = [{ title: 'Login' }, { title: 'Home page' }, { title: 'Log out' }];
  assert.deepEqual(P.filterFrames(frames, 'LOG').map((f: any) => f.title), ['Login', 'Log out']);
  assert.equal(P.filterFrames(frames, '  ').length, 3);
  assert.equal(P.filterFrames(frames, 'zzz').length, 0);
});

test('every element the script looks up by id exists in the markup, and every icon used is defined', () => {
  const markup = html.slice(0, html.indexOf('<script>'));
  const ids = new Set([...markup.matchAll(/\bid="([A-Za-z0-9_-]+)"/g)].map((m) => m[1]));
  const used = [...script.matchAll(/\$\('([A-Za-z0-9_-]+)'\)/g)].map((m) => m[1]!);
  assert.deepEqual(used.filter((id) => !ids.has(id)), []);
  const a = script.indexOf('const ICONS = {'), b = script.indexOf('function icon(');
  const icons = vm.runInNewContext(`(${script.slice(a + 'const ICONS = '.length, b).trim().replace(/;$/, '')})`);
  const wanted = [...[...markup.matchAll(/data-ic="([a-z]+)"/g)].map((m) => m[1]!), 'phone', 'tablet', 'desktop', 'image', 'design'];
  assert.deepEqual(wanted.filter((n) => !icons[n]), []);
});
