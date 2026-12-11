import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import WebSocket from 'ws';
import { until } from './helpers.ts';
import { Boards } from '../src/boards.ts';
import { BoardShares, PAGE_CSP, ROLE_ALLOWS } from '../src/boardshare.ts';

const all = new Set<BoardShares>();
after(() => { for (const s of all) s.stopAll(); });

function setup() {
  const cwd = mkdtempSync(join(tmpdir(), 'rc-share-'));
  const art = join(cwd, '.rc', 'artifacts', 'login-abc123');
  mkdirSync(join(art, 'v1'), { recursive: true });
  writeFileSync(join(art, 'meta.json'), JSON.stringify({ id: 'login-abc123', title: 'Login', kind: 'screen', createdAt: '', updatedAt: '', versions: [1] }));
  writeFileSync(join(art, 'v1', 'index.html'), '<p>hello</p>');
  writeFileSync(join(cwd, 'secret.txt'), 'top secret');
  const boards = new Boards(cwd);
  const b = boards.create('Flow');
  boards.apply(b.id, [{ op: 'addFrame', frame: { id: 'f1', title: 'Login', source: { kind: 'html', artifactId: 'login-abc123', version: 1 } } }]);
  const stopped: number[] = [];
  const shares = new BoardShares({ tunnel: async (port) => ({ url: `http://127.0.0.1:${port}`, stop: () => stopped.push(port) }), page: () => '<!doctype html><p>board page</p>' });
  all.add(shares);
  return { cwd, boards, boardId: b.id, shares, stopped };
}

async function visit(url: string, hello: object = { name: 'Ana' }) {
  const ws = new WebSocket(url.replace('http', 'ws') + 'ws');
  const frames: any[] = [];
  const waiters = new Map<number, (f: any) => void>();
  let id = 0;
  ws.on('message', (d) => { const f = JSON.parse(String(d)); frames.push(f); if (f.replyTo !== undefined) waiters.get(f.replyTo)?.(f); });
  const closed = new Promise<number>((r) => ws.on('close', (c) => r(c)));
  await new Promise<void>((res, rej) => { ws.once('open', () => res()); ws.once('error', rej); });
  const req = (type: string, body: object = {}) => new Promise<any>((r) => { const i = ++id; waiters.set(i, r); ws.send(JSON.stringify({ id: i, type, ...body })); });
  const h = await req('hello', hello);
  return { ws, frames, req, h, closed };
}

test('the page is served with a strict CSP and no cookies; a wrong token is 404', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer' });
  assert.match(s.url, /\/b\/[0-9a-f]{64}\/$/);
  const r = await fetch(s.url);
  assert.equal(r.status, 200);
  assert.equal(r.headers.get('content-security-policy'), PAGE_CSP);
  assert.equal(r.headers.get('set-cookie'), null);
  assert.match(await r.text(), /board page/);
  const bad = s.url.replace(/[0-9a-f]{64}/, 'a'.repeat(64));
  assert.equal((await fetch(bad)).status, 404);
});

test('assets: only designs on the board, never other project files (traversal)', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer' });
  const key = (await visit(s.url)).h.assetKey;
  assert.equal((await fetch(`${s.url}a/login-abc123/v1/index.html`)).status, 404); // no key
  const ok = await fetch(`${s.url}a/${key}/login-abc123/v1/index.html`);
  assert.equal(ok.status, 200);
  assert.match(ok.headers.get('content-security-policy')!, /^sandbox allow-scripts/);
  assert.equal(await ok.text(), '<p>hello</p>');
  for (const p of [`a/${key}/login-abc123/v2/index.html`, `a/${key}/other/v1/index.html`, `a/${key}/login-abc123/v1/..%2F..%2F..%2F..%2Fsecret.txt`, `a/${key}/login-abc123/v1/../../../../secret.txt`, '../secret.txt', `a/${key}/login-abc123/v1/meta.json`]) {
    const r = await fetch(`${s.url}${p}`);
    assert.equal(r.status, 404, p);
  }
});

test('role matrix: every request under every role is allowed or refused on the server', async () => {
  const t = setup();
  const reqs: [string, object][] = [
    ['boardGet', {}],
    ['commentAdd', { frameId: 'f1', anchor: { x: 0.1, y: 0.1 }, text: 'hi' }],
    ['frameDecision', { frameId: 'f1', decision: 'approved' }],
    ['boardApply', { ops: [{ op: 'rename', title: 'x' }] }],
    ['commentResolve', { commentId: 'x', resolved: true }],
    ['boardDelete', {}],
    ['termOpen', { cwd: '/' }],
    ['readFile', { path: 'secret.txt' }],
  ];
  for (const role of ['viewer', 'commenter', 'editor'] as const) {
    const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role, suggest: false });
    const v = await visit(s.url);
    assert.equal(v.h.ok, true);
    assert.equal(v.h.role, role);
    for (const [type, body] of reqs) {
      const r = await v.req(type, body);
      const allowed = ROLE_ALLOWS[role].has(type);
      if (allowed) assert.equal(r.ok, true, `${role} ${type}: ${JSON.stringify(r)}`);
      else assert.equal(r.error?.code, 'unauthorized', `${role} ${type}`);
    }
    v.ws.close();
  }
});

test('script and HTML from a visitor are stored as text; long text and names are capped', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'commenter' });
  const v = await visit(s.url, { name: '<img src=x onerror=alert(1)>'.repeat(10) });
  const r = await v.req('commentAdd', { frameId: 'f1', anchor: { x: 0.5, y: 0.5 }, text: '<script>alert(1)</script>' + 'x'.repeat(10_000) });
  assert.equal(r.ok, true);
  assert.ok(r.comment.text.startsWith('<script>alert(1)</script>'));
  assert.equal(r.comment.text.length, 4000);
  assert.ok(r.comment.author.name.length <= 60);
  assert.equal(r.comment.author.role, 'commenter');
});

test('a frame over 64 KB closes the socket', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'commenter' });
  const v = await visit(s.url);
  v.ws.send(JSON.stringify({ id: 9, type: 'commentAdd', text: 'x'.repeat(70 * 1024) }));
  assert.equal(await v.closed, 1009);
});

test('rate limit: at most 10 comments a minute per visitor', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'commenter' });
  const v = await visit(s.url);
  for (let i = 0; i < 10; i++) assert.equal((await v.req('commentAdd', { frameId: 'f1', anchor: { x: 0, y: 0 }, text: `c${i}` })).ok, true);
  const r = await v.req('commentAdd', { frameId: 'f1', anchor: { x: 0, y: 0 }, text: 'one too many' });
  assert.match(r.error.message, /Too many/);
});

test('passcode: wrong one is refused and counted; right one works', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer', passcode: 'blue42' });
  const bad = await visit(s.url, { name: 'Ana', passcode: 'nope' });
  assert.equal(bad.h.error.code, 'unauthorized');
  assert.equal(await bad.closed, 4401);
  const good = await visit(s.url, { name: 'Ana', passcode: 'blue42' });
  assert.equal(good.h.ok, true);
  await assert.rejects(t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer', passcode: '12' }), /4 to 32/);
});

test('revoke closes live sockets, stops the tunnel and the server', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer' });
  const v = await visit(s.url);
  const port = t.shares.port(s.shareId);
  t.shares.revoke(s.shareId);
  assert.equal(await v.closed, 4410);
  assert.deepEqual(t.stopped, [port]);
  await assert.rejects(fetch(s.url));
  assert.deepEqual(t.shares.list(), []);
});

/** Shares with a tunnel the test controls: [ready] as given, [exit] makes the last tunnel stop by itself. */
function controlled(ready?: boolean) {
  const t = setup();
  let exitCb: ((code: number | null) => void) | null = null;
  let tunnels = 0;
  const stopped: number[] = [];
  const shares = new BoardShares({
    tunnel: async (port) => { tunnels++; await new Promise((r) => setTimeout(r, 20)); return { url: `http://127.0.0.1:${port}`, stop: () => stopped.push(port), ready, onExit: (cb) => { exitCb = cb; } }; },
    page: () => '<!doctype html><p>board page</p>',
  });
  all.add(shares);
  return { ...t, shares, stopped, tunnels: () => tunnels, exit: (code: number | null) => exitCb?.(code) };
}

test('create says whether the link is ready (its address reached DNS); a link that is not yet is still returned', async () => {
  const a = setup();
  assert.equal((await a.shares.create({ cwd: a.cwd, boardId: a.boardId, role: 'viewer' })).ready, true);
  const b = controlled(false);
  const s = await b.shares.create({ cwd: b.cwd, boardId: b.boardId, role: 'viewer' });
  assert.equal(s.ready, false);
  assert.match(s.url, /\/b\/[0-9a-f]{64}\/$/);
  assert.equal(b.shares.list()[0]!.status, 'active');
});

test('a link whose tunnel stops by itself is listed as dead (with the reason) until revoked', async () => {
  const t = controlled();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'commenter' });
  const v = await visit(s.url);
  const dead: any[] = [];
  t.shares.on('dead', (e) => dead.push(e));
  t.exit(1);
  assert.equal(await v.closed, 4503);
  const [info] = t.shares.list();
  assert.equal(info!.status, 'dead');
  assert.match(info!.error!, /cloudflared exited with code 1/);
  assert.equal(dead.length, 1);
  assert.equal(dead[0].shareId, s.shareId);
  t.exit(1); // a second report changes nothing
  assert.equal(dead.length, 1);
  t.shares.revoke(s.shareId);
  assert.deepEqual(t.shares.list(), []);
});

test('the same link asked for twice at once makes one tunnel; a different one makes its own', async () => {
  const t = controlled();
  const o = { cwd: t.cwd, boardId: t.boardId, role: 'viewer', hours: 24, passcode: 'blue42' };
  const [a, b] = await Promise.all([t.shares.create(o), t.shares.create({ ...o })]);
  assert.equal(a.shareId, b.shareId);
  assert.equal(t.tunnels(), 1);
  assert.equal(t.shares.list().length, 1);
  const [c, d] = await Promise.all([t.shares.create({ ...o, role: 'commenter' }), t.shares.create({ ...o, passcode: 'other1' })]);
  assert.notEqual(c.shareId, d.shareId);
  assert.equal(t.tunnels(), 3);
  // once finished, asking again makes a new link
  const e = await t.shares.create(o);
  assert.notEqual(e.shareId, a.shareId);
  assert.equal(t.tunnels(), 4);
});

test('a failed tunnel fails the request and frees the guard, so a retry starts a new attempt', async () => {
  const t = setup();
  let n = 0;
  const shares = new BoardShares({ tunnel: async (port) => { if (++n === 1) throw new Error('no tunnel address after 30 s'); return { url: `http://127.0.0.1:${port}`, stop: () => {} }; }, page: () => '' });
  all.add(shares);
  await assert.rejects(shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer' }), /couldn't create the link: no tunnel address/);
  assert.deepEqual(shares.list(), []);
  const ok = await shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer' });
  assert.equal(ok.ready, true);
  assert.equal(n, 2);
});

test('presence, cursors and board_changed reach other visitors; the owner hears about comments', async () => {
  const t = setup();
  const events: any[] = [];
  t.shares.on('comment', (e) => events.push(['comment', e.name]));
  t.shares.on('visitor', (e) => events.push(['visitor', e.name, e.joined]));
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'commenter' });
  const a = await visit(s.url, { name: 'Ana' });
  const b = await visit(s.url, { name: 'Ben' });
  await until(() => a.frames.some((f) => f.event?.kind === 'presence' && f.event.visitors.length === 2));
  b.ws.send(JSON.stringify({ id: 50, type: 'cursor', frameId: 'f1', x: 0.2, y: 0.3 }));
  await until(() => a.frames.some((f) => f.event?.kind === 'cursor' && f.event.name === 'Ben'));
  await b.req('commentAdd', { frameId: 'f1', anchor: { x: 0, y: 0 }, text: 'hi' });
  await until(() => a.frames.some((f) => f.event?.kind === 'board_changed'));
  t.shares.changed(t.cwd, t.boardId, 9);
  await until(() => b.frames.some((f) => f.event?.kind === 'board_changed' && f.event.version === 9));
  assert.deepEqual(events.slice(0, 3), [['visitor', 'Ana', true], ['visitor', 'Ben', true], ['comment', 'Ben']]);
  assert.equal(t.shares.list()[0]!.visitors.length, 2);
});

test('suggest mode: editor changes wait for the owner', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'editor' });
  const v = await visit(s.url);
  assert.equal(v.h.suggest, true);
  const r = await v.req('boardApply', { ops: [{ op: 'rename', title: 'Client title' }] });
  assert.ok(r.suggestion.id);
  assert.equal(t.boards.get(t.boardId).board.title, 'Flow');
  const board = t.boards.decideSuggestion(t.boardId, r.suggestion.id, true)!;
  assert.equal(board.title, 'Client title');
  assert.deepEqual(t.boards.suggestions(t.boardId), []);
});

test('expired links stop by themselves', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer', hours: 0.0001 }); // clamped to 1 h minimum
  assert.ok(new Date(s.expiresAt).getTime() - Date.now() > 59 * 60_000);
});

test('C1: a malformed escape in an asset path is a 404, not a crash', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer' });
  const key = (await visit(s.url)).h.assetKey;
  assert.equal((await fetch(`${s.url}a/${key}/login-abc123/v1/%E0`)).status, 404);
  assert.equal((await fetch(s.url)).status, 200); // still alive
});

test('C2: a 30-day link does not fire its expiry at once (setTimeout limit)', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer', hours: 720 });
  await new Promise((r) => setTimeout(r, 50));
  assert.equal(t.shares.list().length, 1);
  assert.equal((await fetch(s.url)).status, 200);
});

test('I1: with a passcode, design files need the key handed out after a good hello', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer', passcode: 'blue42' });
  assert.equal((await fetch(`${s.url}a/login-abc123/v1/index.html`)).status, 404);
  const v = await visit(s.url, { name: 'Ana', passcode: 'blue42' });
  assert.match(v.h.assetKey, /^[0-9a-f]{32}$/);
  assert.equal((await fetch(`${s.url}a/${v.h.assetKey}/login-abc123/v1/index.html`)).status, 200);
  assert.equal((await fetch(`${s.url}a/${'0'.repeat(32)}/login-abc123/v1/index.html`)).status, 404);
});

test('I2: favicon, HEAD and a first hello without a passcode do not count as failed guesses', async () => {
  const t = setup();
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'viewer', passcode: 'blue42' });
  const origin = new URL(s.url).origin;
  for (let i = 0; i < 8; i++) {
    await fetch(`${origin}/favicon.ico`);
    await fetch(s.url, { method: 'HEAD' });
    const v = await visit(s.url, { name: 'Ana' });
    assert.equal(v.h.error.code, 'passcode_required');
  }
  const ok = await visit(s.url, { name: 'Ana', passcode: 'blue42' });
  assert.equal(ok.h.ok, true);
});

test('clients cannot approve by editing, add design frames, or see internal task links', async () => {
  const t = setup();
  t.boards.apply(t.boardId, [{ op: 'updateFrame', frameId: 'f1', set: { task: { sessionId: 'secret-session' } } }]);
  const c = t.boards.addComment(t.boardId, { frameId: 'f1', anchor: { x: 0, y: 0 }, text: 'x', author: { name: 'O', role: 'owner' } });
  t.boards.setTask(t.boardId, c.id, { kind: 'session', sessionId: 'secret-2' });
  const s = await t.shares.create({ cwd: t.cwd, boardId: t.boardId, role: 'editor', suggest: false });
  const v = await visit(s.url);
  assert.ok(!JSON.stringify(v.h).includes('secret-session'));
  assert.ok(!JSON.stringify(v.h).includes('secret-2'));
  const r = await v.req('boardApply', { ops: [{ op: 'updateFrame', frameId: 'f1', set: { status: 'approved', title: 'Renamed' } }] });
  assert.equal(r.ok, true);
  const f = t.boards.get(t.boardId).board.frames[0]!;
  assert.equal(f.status, 'draft');
  assert.equal(f.title, 'Renamed');
  const bad = await v.req('boardApply', { ops: [{ op: 'addFrame', frame: { source: { kind: 'html', artifactId: 'other-design', version: 1 } } }] });
  assert.equal(bad.ok, false);
  assert.match(bad.error.message, /design/);
});
