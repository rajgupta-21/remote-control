import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import WebSocket from 'ws';
import { tempHome, fakeAdapter, until, tempDir } from './helpers.ts';
import { loadConfig } from '../src/config.ts';
import { SessionManager } from '../src/sessions.ts';
import { Awake } from '../src/awake.ts';
import { startServer } from '../src/server.ts';

const cleanups: (() => unknown)[] = [];
after(async () => { for (const c of cleanups) await c(); });

async function boot(home = tempHome()) {
  process.env.RC_HOME = home;
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const srv = await startServer({ config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: 'https://a-b.trycloudflare.com', healthy: true }) });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  const ws = new WebSocket(`ws://127.0.0.1:${srv.port}/v1`);
  const frames: any[] = []; const waiters = new Map<number, (f: any) => void>(); let id = 0;
  ws.on('message', (d) => { const f = JSON.parse(String(d)); frames.push(f); if (f.replyTo !== undefined) waiters.get(f.replyTo)?.(f); });
  cleanups.unshift(() => ws.terminate());
  await new Promise((r) => ws.on('open', r));
  const req = (type: string, body: object = {}) => new Promise<any>((r) => { const i = ++id; waiters.set(i, r); ws.send(JSON.stringify({ id: i, type, ...body })); });
  await req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  return { home, sessions, req, frames };
}

function repo(): string {
  const d = join(tempDir('rc-wts-'), 'repo'); // worktrees go to <repo>/../.rc-worktrees, so keep the repo one level down inside the temp folder
  mkdirSync(d);
  const g = (...a: string[]) => execFileSync('git', ['-c', 'user.email=t@t', '-c', 'user.name=t', ...a], { cwd: d });
  g('init', '-q', '-b', 'main'); writeFileSync(join(d, 'a.txt'), 'a\n'); g('add', '.'); g('commit', '-qm', 'i');
  return d;
}
const commitIn = (p: string) => { writeFileSync(join(p, 'a.txt'), 'work\n'); execFileSync('git', ['-c', 'user.email=t@t', '-c', 'user.name=t', 'commit', '-qam', 'w'], { cwd: p }); };

test('merge is refused while the agent is busy; the session and worktree stay', async () => {
  const b = await boot();
  const { session } = await b.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'run ls', worktree: true });
  await until(() => b.frames.some((f) => f.event?.kind === 'permission'));
  const r = await b.req('endSession', { sessionId: session.id, worktree: 'merge' });
  assert.equal(r.error?.code, 'conflict');
  assert.match(r.error.message, /busy|working|waiting/);
  assert.equal(existsSync(session.worktree.path), true);
  assert.notEqual(b.sessions.get(session.id)?.state, 'ended');
});

test('merge ends the session before the worktree folder is removed', async () => {
  const b = await boot();
  const { session } = await b.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'echo hi', worktree: true });
  assert.ok(session.savedId, 'summary carries the agent session id');
  await until(() => b.sessions.get(session.id)?.state === 'done');
  commitIn(session.worktree.path);
  let endedFirst: boolean | undefined;
  const orig = b.sessions.end.bind(b.sessions);
  b.sessions.end = (id: string) => { endedFirst = existsSync(session.worktree.path); return orig(id); };
  const r = await b.req('endSession', { sessionId: session.id, worktree: 'merge' });
  assert.equal(r.ok, true, JSON.stringify(r));
  assert.equal(endedFirst, true);
  assert.equal(existsSync(session.worktree.path), false);
});

test('a kept worktree is listed after a daemon restart and can be finished without its session', async () => {
  const a = await boot();
  const { session } = await a.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'echo hi', worktree: true });
  await a.req('endSession', { sessionId: session.id, worktree: 'keep' });
  const b = await boot(a.home);
  const l = await b.req('listWorktrees');
  assert.deepEqual(l.worktrees.map((w: any) => [w.branch, w.title]), [[session.worktree.branch, session.title]]);
  const f = await b.req('finishWorktree', { path: session.worktree.path, action: 'delete' });
  assert.equal(f.ok, true, JSON.stringify(f));
  assert.equal(existsSync(session.worktree.path), false);
  assert.deepEqual((await b.req('listWorktrees')).worktrees, []);
});
