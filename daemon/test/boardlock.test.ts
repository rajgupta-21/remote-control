import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { join } from 'node:path';
import { chromium, type Browser, type Page } from 'playwright-core';

// The board page in a real browser with real fingers: the stand-in DOM of boardpage.test.ts has no touch.
const skip = existsSync(chromium.executablePath()) ? false : 'Chromium is not installed';
const html = readFileSync(join(import.meta.dirname, '..', 'web', 'board.html'), 'utf8');
const server = createServer((_q, r) => r.writeHead(200, { 'content-type': 'text/html' }).end(html));
let browser: Browser | null = null;
after(async () => { await browser?.close(); server.close(); });

async function open(): Promise<{ page: Page; finger: (from: number[], to: number[]) => Promise<void>; pinch: () => Promise<void>; state: () => Promise<any>; ops: () => Promise<string[]> }> {
  if (!server.listening) await new Promise<void>((r) => server.listen(0, '127.0.0.1', r));
  browser ??= await chromium.launch({ executablePath: chromium.executablePath(), headless: true, ignoreDefaultArgs: ['--enable-unsafe-swiftshader'] });
  const page = await (await browser.newContext({ viewport: { width: 412, height: 800 }, isMobile: true, hasTouch: true })).newPage();
  page.setDefaultTimeout(4_000);
  await page.addInitScript(() => {
    const w = window as any; w.ops = [];
    const board = { id: 'b1', title: 'Demo', version: 1, createdAt: 'x', updatedAt: 'x', links: [], frames: [{ id: 'a', title: 'Login', x: 0, y: 0, w: 390, h: 844, device: 'phone', status: 'draft', source: { kind: 'wireframe', nodes: [] } }] };
    w.RcBridge = { postMessage(m: string) {
      const o = JSON.parse(m); if (o.t !== 'request') return; const r = JSON.parse(o.json); w.ops.push(r.type);
      setTimeout(() => w.__rcReply({ replyTo: r.id, ok: true, board, comments: [], approvals: [], files: {} }), 0);
    } };
  });
  await page.goto(`http://127.0.0.1:${(server.address() as any).port}/`);
  await page.waitForSelector('.frame .head');
  const c = await page.context().newCDPSession(page);
  const send = (type: string, pts: number[][]) => c.send('Input.dispatchTouchEvent', { type: type as any, touchPoints: pts.map(([x, y], id) => ({ x: x!, y: y!, id })) });
  return {
    page,
    async finger(from, to) { await send('touchStart', [from]); for (let i = 1; i <= 5; i++) await send('touchMove', [[from[0]! + ((to[0]! - from[0]!) * i) / 5, from[1]! + ((to[1]! - from[1]!) * i) / 5]]); await send('touchEnd', []); await page.waitForTimeout(60); },
    async pinch() { await send('touchStart', [[180, 300], [220, 300]]); for (let i = 1; i <= 5; i++) await send('touchMove', [[180 - i * 10, 300], [220 + i * 10, 300]]); await send('touchEnd', []); await page.waitForTimeout(60); },
    state: () => page.evaluate('({ view: { ...S.view }, sel: S.sel, frame: { x: S.board.frames[0].x, y: S.board.frames[0].y, w: S.board.frames[0].w }, open: document.body.classList.contains("sheet") })'),
    ops: () => page.evaluate('window.ops'),
  };
}
const middle = async (page: Page, sel: string) => { const b = (await page.locator(sel).first().boundingBox())!; return [b.x + b.width / 2, b.y + Math.min(b.height / 2, 200)]; };

test('locked: a finger anywhere on a screen moves the view, never the screen', { skip }, async () => {
  const { page, finger, pinch, state, ops } = await open();
  await page.locator('#zLock').tap();
  assert.equal(await page.locator('#zLock').getAttribute('aria-pressed'), 'true');
  for (const where of ['.frame .head', '.frame']) {
    const at = await middle(page, where), was = await state();
    await finger(at, [at[0]! + 40, at[1]! + 60]);
    const now = await state();
    assert.deepEqual([Math.round(now.view.x - was.view.x), Math.round(now.view.y - was.view.y)], [40, 60], where);
    assert.deepEqual(now.frame, was.frame, where);
    assert.equal(now.sel, null, where);
  }
  const was = await state();
  await pinch();
  const now = await state();
  assert.ok(now.view.k > was.view.k * 1.5, `${was.view.k} -> ${now.view.k}`);
  assert.deepEqual(now.frame, was.frame);
  await page.touchscreen.tap(...(await middle(page, '.frame') as [number, number]));
  assert.equal((await state()).sel, null, 'a tap selects nothing');
  assert.equal((await ops()).includes('boardApply'), false);
  await page.reload(); await page.waitForSelector('.frame .head');
  assert.equal(await page.locator('#zLock').getAttribute('aria-pressed'), 'true', 'kept for next time');
});

test('unlocked: dragging the title still moves the screen; a comment can be placed while locked', { skip }, async () => {
  const { page, finger, state, ops } = await open();
  assert.equal((await page.locator('.frame .head').first().innerText()).replace(/\s+/g, ' ').trim(), 'Login Draft');
  const at = await middle(page, '.frame .head'), was = await state();
  await finger(at, [at[0]! + 40, at[1]! + 60]);
  assert.notDeepEqual((await state()).frame, was.frame);
  assert.ok((await ops()).includes('boardApply'));
  await page.evaluate('S.sel = null; render()');
  await page.locator('#zLock').tap();
  await page.evaluate("setTool('comment')");
  await page.touchscreen.tap(...(await middle(page, '.frame') as [number, number]));
  await page.waitForTimeout(100);
  assert.ok(await page.locator('textarea').count() > 0, 'the comment box opened');
});
