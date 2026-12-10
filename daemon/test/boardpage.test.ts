// Runs the board page's script against a stand-in DOM, as the app's owner view, with a small board. There is no
// browser in the test environment, so this catches what a browser would throw on start-up and on the main panels:
// a misspelt function, a value used before it exists, a lookup of an element that is not in the markup.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import vm from 'node:vm';

const html = readFileSync(join(import.meta.dirname, '..', 'web', 'board.html'), 'utf8');
const script = /<script>([\s\S]*)<\/script>/.exec(html)![1]!;

/** An object that answers every property read, call and write, so page code can run without a real DOM. */
function stub(): any {
  const store: Record<string | symbol, any> = {};
  return new Proxy(function () {}, {
    get(_t, k) {
      if (k === Symbol.toPrimitive) return () => '';
      if (k === 'then') return undefined;
      if (k in store) return store[k];
      if (k === 'classList') return (store[k] ??= { s: new Set<string>(), add(c: string) { this.s.add(c); }, remove(c: string) { this.s.delete(c); }, toggle(c: string, f?: boolean) { (f ?? !this.s.has(c)) ? this.s.add(c) : this.s.delete(c); }, contains(c: string) { return this.s.has(c); } });
      if (k === 'style') return (store[k] ??= { setProperty() {} });
      if (k === 'dataset') return (store[k] ??= {});
      if (k === 'children') return [stub(), stub(), stub()];
      if (k === 'firstChild') return (store[k] ??= stub());
      if (k === 'getBoundingClientRect') return () => ({ left: 0, top: 0, width: 1000, height: 700, right: 1000, bottom: 700 });
      if (k === 'querySelectorAll') return () => [];
      if (k === 'offsetWidth' || k === 'offsetHeight') return 200;
      return stub();
    },
    set(_t, k, v) { store[k] = v; return true; },
    apply() { return stub(); },
    has() { return true; },
  });
}

const board = {
  id: 'b1', title: 'Demo', version: 2, createdAt: 'x', updatedAt: 'x', links: [{ id: 'l1', from: 'a', to: 'b', label: 'go' }],
  frames: [
    { id: 'a', title: 'Login', x: 0, y: 0, w: 390, h: 844, device: 'phone', status: 'draft', source: { kind: 'wireframe', nodes: [] } },
    { id: 'b', title: 'Home', x: 520, y: 0, w: 1440, h: 900, device: 'desktop', status: 'approved', source: { kind: 'html', artifactId: 'x-1', version: 1 } },
  ],
};

async function start(width: number): Promise<any> {
  const els = new Map<string, any>();
  const document = { getElementById: (id: string) => { if (!els.has(id)) els.set(id, stub()); return els.get(id); }, createElement: () => stub(), createElementNS: () => stub(), createTextNode: () => stub(), querySelectorAll: () => [], documentElement: stub(), body: stub(), activeElement: stub(), addEventListener() {}, removeEventListener() {} };
  const ctx: any = vm.createContext({
    document, console, setTimeout, clearTimeout, structuredClone, atob: (b: string) => Buffer.from(b, 'base64').toString('binary'), Node: class {},
    innerWidth: width, innerHeight: 800, matchMedia: () => ({ matches: false }), localStorage: { getItem: () => '', setItem() {} },
    location: { pathname: '/', host: 'x', protocol: 'http:' }, addEventListener() {}, FileReader: class {}, WebSocket: class {},
    RcBridge: {
      postMessage(msg: string) {
        const m = JSON.parse(msg);
        if (m.t !== 'request') return;
        const r = JSON.parse(m.json);
        const comment = { id: 'c1', frameId: 'a', anchor: { x: 0.5, y: 0.5 }, author: { name: 'Me', role: 'owner' }, text: 'hi', createdAt: new Date().toISOString(), resolved: false, replies: [] };
        const reply = r.type === 'boardGet' ? { ok: true, board, comments: [comment], approvals: [] } : r.type === 'boardApply' ? { ok: true, board: { ...board, version: 3 } } : { ok: true, files: {} };
        queueMicrotask(() => ctx.__rcReply({ replyTo: r.id, ...reply }));
      },
    },
  });
  ctx.window = ctx;
  vm.runInContext(`${script}\n;globalThis.__t = { S, render, framePanel, framesPanel, addPanel, layerRows, updateEmpty, fit, focusFrame, zoomTo, zoomBy, shortcuts, popMenu, addActions, selectFrame, dupFrame, chrome, syncChrome, drawGuides, renderPanel };`, ctx);
  await new Promise((r) => setTimeout(r, 30));
  return { ctx, t: ctx.__t, els };
}

test('the board page starts as the owner and loads a board', async () => {
  const { t } = await start(1280);
  assert.equal(t.S.board.frames.length, 2);
  assert.equal(t.S.owner, true);
});

test('the main views render without errors: canvas, frames list, frame panel, add menu, empty board', async () => {
  const { t, els } = await start(1280);
  t.render();
  assert.equal(t.layerRows().length, 2);
  t.selectFrame('b');
  assert.equal(t.S.sel, 'b');
  t.S.tab = 'frame'; t.renderPanel(); t.framePanel();
  t.addPanel();
  assert.ok(t.addActions().length >= 5, 'phone, tablet, desktop, image and design for the owner');
  t.popMenu(els.get('tAdd') ?? stub(), t.addActions());
  t.shortcuts();
  const keep = t.S.board;
  t.S.board = { ...keep, frames: [], links: [] };
  t.updateEmpty(); t.layerRows();
  t.S.board = keep;
});

test('zoom, fit, focus and snap guides run on a wide and on a phone-sized screen', async () => {
  for (const width of [1280, 360]) {
    const { t } = await start(width);
    t.fit(); t.zoomBy(1.25); t.zoomTo(1); t.focusFrame(t.S.board.frames[0], true);
    t.chrome(); t.syncChrome(); t.drawGuides([{ axis: 'x', at: 10 }, { axis: 'y', at: 20 }]);
    t.framesPanel(); // the phone's Frames tab
  }
});

test('duplicating a frame sends an addFrame that keeps its source and moves it to the right', async () => {
  const sent: any[] = [];
  const { t, ctx } = await start(1280);
  const orig = ctx.RcBridge.postMessage;
  ctx.RcBridge.postMessage = (msg: string) => { const m = JSON.parse(msg); if (m.t === 'request') sent.push(JSON.parse(m.json)); return orig(msg); };
  t.dupFrame(t.S.board.frames[0]);
  await new Promise((r) => setTimeout(r, 30));
  const op = sent.find((r) => r.type === 'boardApply')?.ops?.[0];
  assert.ok(op, 'a boardApply request was sent');
  assert.equal(op.op, 'addFrame');
  assert.equal(op.frame.title, 'Login copy');
  assert.deepEqual(op.frame.source, { kind: 'wireframe', nodes: [] });
  assert.equal(op.frame.x, 390 + 80);
});
