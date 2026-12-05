import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import WebSocket from 'ws';
import { tempHome, fakeAdapter, until } from './helpers.ts';
import { loadConfig } from '../src/config.ts';
import { SessionManager } from '../src/sessions.ts';
import { Awake } from '../src/awake.ts';
import { startServer } from '../src/server.ts';
import { TerminalManager, type PtyFactory } from '../src/terminals.ts';
import { listScripts } from '../src/scripts.ts';

const cleanups: (() => unknown)[] = [];
after(async () => { for (const c of cleanups) await c(); });

const written: string[] = [];
let emit: (s: string) => void = () => {};
const fake: PtyFactory = () => ({ pid: 1, onData: (cb) => { emit = cb; }, onExit: () => {}, write: (s) => { written.push(s); }, resize: () => {}, kill: () => {} });

async function boot(project: string) {
  tempHome();
  const config = { ...loadConfig(), port: 0, recentProjects: [project] };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(mkdtempSync(join(tmpdir(), 'rc-s-')), 'sessions') });
  const srv = await startServer({ config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: 'https://a.trycloudflare.com', healthy: true }), terminals: new TerminalManager({ spawnPty: fake }) });
  cleanups.push(() => srv.close());
  const ws = new WebSocket(`ws://127.0.0.1:${srv.port}/v1`);
  const frames: any[] = [];
  let id = 0;
  ws.on('message', (d) => frames.push(JSON.parse(String(d))));
  await new Promise((r) => ws.on('open', r));
  cleanups.unshift(() => ws.terminate());
  const req = async (type: string, body: object = {}) => {
    const i = ++id; ws.send(JSON.stringify({ id: i, type, ...body }));
    await until(() => frames.some((f) => f.replyTo === i));
    return frames.find((f) => f.replyTo === i);
  };
  const hello = await req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  return { req, frames, hello };
}

test('listScripts picks the package manager from the lockfile', () => {
  const d = mkdtempSync(join(tmpdir(), 'rc-pkg-'));
  writeFileSync(join(d, 'package.json'), JSON.stringify({ scripts: { dev: 'next dev', test: 'vitest' } }));
  assert.deepEqual(listScripts(d), { manager: 'npm', scripts: [{ name: 'dev', cmd: 'next dev' }, { name: 'test', cmd: 'vitest' }] });
  writeFileSync(join(d, 'pnpm-lock.yaml'), '');
  assert.equal(listScripts(d).manager, 'pnpm');
  assert.deepEqual(listScripts(mkdtempSync(join(tmpdir(), 'rc-empty-'))), { manager: 'npm', scripts: [] });
});

test('termOpen outside known projects is refused', async () => {
  const p = mkdtempSync(join(tmpdir(), 'rc-proj-'));
  const { req } = await boot(p);
  assert.equal((await req('termOpen', { cwd: tmpdir(), cols: 80, rows: 24 })).error.code, 'bad_request');
  assert.equal((await req('termOpen', { cwd: join(p, '..'), cols: 80, rows: 24 })).error.code, 'bad_request');
});

test('open, input, output events, replay and list through the server', async () => {
  const p = mkdtempSync(join(tmpdir(), 'rc-proj-'));
  const { req, frames } = await boot(p);
  const r = await req('termOpen', { cwd: join(p, 'sub', '..'), cmd: 'npm run dev', cols: 80, rows: 24 });
  assert.equal(r.ok, true);
  const tid = r.terminal.termId;
  emit('ready on :3000\r\n');
  await until(() => frames.some((f) => f.type === 'event' && f.event?.kind === 'term'));
  const ev = frames.find((f) => f.event?.kind === 'term').event;
  assert.deepEqual([ev.termId, ev.offset, ev.data], [tid, 16, 'ready on :3000\r\n']);
  await req('termInput', { termId: tid, data: 'q' });
  assert.deepEqual(written, ['q']);
  assert.equal((await req('termReplay', { termId: tid, fromOffset: 6 })).data, 'on :3000\r\n');
  assert.equal((await req('termList')).terminals[0].title, 'npm run dev');
  assert.equal((await req('listScripts', { cwd: p })).ok, true);
});
