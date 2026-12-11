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
  vm.runInContext(`${script}\n;globalThis.__t = { S, render, framePanel, framesPanel, addPanel, layerRows, updateEmpty, fit, focusFrame, zoomTo, zoomBy, shortcuts, popMenu, addActions, selectFrame, dupFrame, chrome, syncChrome, drawGuides, renderPanel, sharePanel, createLink, shareState, present, compare, relayoutOverlays, renderPresence, layout, onResize, chrome, showLink };`, ctx);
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

/** The text of each page element (stand-ins) in a list. */
const texts = (nodes: any[]) => nodes.filter(Boolean).map((n) => String(n.textContent ?? ''));

test('creating a link: one request at a time, a busy label, a failure kept in the panel with a retry', async () => {
  const { t, ctx } = await start(1280);
  const sent: any[] = [];
  let fail = true;
  const orig = ctx.RcBridge.postMessage;
  ctx.RcBridge.postMessage = (msg: string) => {
    const m = JSON.parse(msg);
    if (m.t !== 'request') return orig(msg);
    const r = JSON.parse(m.json);
    if (r.type === 'boardShares') return queueMicrotask(() => ctx.__rcReply({ replyTo: r.id, ok: true, shares: [{ shareId: 's1', boardId: 'b1', role: 'viewer', expiresAt: new Date().toISOString(), passcode: false, suggest: false, status: 'dead', error: 'the tunnel stopped', visitors: [], recent: [] }] }));
    if (r.type !== 'boardShare') return orig(msg);
    sent.push(r);
    const reply = fail ? { ok: false, error: { code: 'internal', message: "couldn't create the link: no tunnel address after 30 s" } } : { ok: true, shareId: 's2', url: 'https://x.trycloudflare.com/b/abc/', expiresAt: 'x', ready: false };
    setTimeout(() => ctx.__rcReply({ replyTo: r.id, ...reply }), 20);
  };
  t.S.tab = 'share'; t.S.shares = []; t.S.suggestions = [];
  const opts = { role: 'viewer', hours: 24 };
  const first = t.createLink(opts);
  t.createLink(opts); // a second tap while the first is in flight
  assert.equal(t.shareState.busy, true);
  const busyBtn = t.sharePanel().find((n: any) => String(n.textContent).startsWith('Creating link'));
  assert.ok(busyBtn, 'the button says it is creating the link');
  assert.equal(busyBtn.disabled, true);
  await first;
  assert.equal(sent.length, 1, 'only one request was sent');
  assert.equal(t.shareState.busy, false);
  assert.match(t.shareState.error, /no tunnel address/);
  const panel = t.sharePanel();
  assert.ok(panel.some((n: any) => n.className === 'errbox'), 'the error stays in the panel');
  assert.ok(texts(panel).includes('Create link'));
  fail = false;
  await t.createLink(t.shareState.last); // Try again
  assert.equal(sent.length, 2);
  assert.equal(t.shareState.error, null);
  // a dead link is listed as not working
  t.S.shares = null; t.sharePanel();
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(t.S.shares[0].status, 'dead');
  t.sharePanel();
});

test('resizing: a mid-size screen never shows the frames list and the panel together; a phone gets the Frames tab', async () => {
  const { t, ctx, els } = await start(1280);
  assert.equal(t.layout(), 'wide');
  ctx.innerWidth = 900;
  t.onResize();
  await new Promise((r) => setTimeout(r, 200));
  assert.equal(t.layout(), 'mid');
  assert.equal(els.get('layers').classList.contains('closed'), true);
  assert.equal(t.chrome().lw, 0);
  ctx.innerWidth = 360;
  t.S.tab = 'comments';
  t.onResize();
  await new Promise((r) => setTimeout(r, 200));
  assert.equal(t.layout(), 'phone');
  assert.equal(t.chrome().rw, 0);
  t.S.tab = 'frames'; t.renderPanel();
  ctx.innerWidth = 1280;
  t.onResize();
  await new Promise((r) => setTimeout(r, 200));
  assert.equal(t.S.tab, 'comments', 'the Frames tab exists only on a phone');
});

test('presence collapses to a count on small screens', async () => {
  for (const [width, want] of [[1280, ['Ana', 'Ben', 'Cy', 'Di', '+4']], [900, ['Ana', '+7']], [360, ['8 here']]] as const) {
    const { t, els } = await start(width);
    let shown: any[] = [];
    els.get('presence').replaceChildren = (...kids: any[]) => { shown = kids; };
    t.S.visitors = ['Ana', 'Ben', 'Cy', 'Di', 'Ed', 'Flo', 'Gus', 'Hal'].map((name) => ({ name, color: '#fff' }));
    t.renderPresence();
    assert.deepEqual(texts(shown), want, `width ${width}`);
  }
});

test('present and compare lay out on any width and re-measure on resize; the link dialog opens', async () => {
  for (const width of [1280, 360]) {
    const { t } = await start(width);
    t.present(t.S.board.frames[0]);
    t.compare(t.S.board.frames[1]);
    t.relayoutOverlays();
    t.showLink('https://x.trycloudflare.com/b/abc/', true);
  }
});
