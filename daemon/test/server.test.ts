import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import WebSocket from 'ws';
import { tempHome, fakeAdapter, until } from './helpers.ts';
import { loadConfig } from '../src/config.ts';
import { SessionManager } from '../src/sessions.ts';
import { Awake } from '../src/awake.ts';
import { startServer } from '../src/server.ts';

const cleanups: (() => unknown)[] = [];
after(async () => { for (const c of cleanups) await c(); });

async function boot() {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const awake = new Awake(null);
  const srv = await startServer({ config, sessions, awake, adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: 'https://a-b.trycloudflare.com', healthy: true }) });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  return { config, sessions, srv };
}

type Client = { ws: WebSocket; frames: any[]; closed: Promise<number>; req: (type: string, body?: object) => Promise<any> };

function connect(port: number, headers: Record<string, string> = {}): Promise<Client> {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`ws://127.0.0.1:${port}/v1`, { headers });
    const frames: any[] = [];
    let id = 0;
    const waiters = new Map<number, (f: any) => void>();
    const closed = new Promise<number>((r) => ws.on('close', (code) => r(code)));
    ws.on('message', (d) => {
      const f = JSON.parse(String(d));
      frames.push(f);
      if (f.replyTo !== undefined) waiters.get(f.replyTo)?.(f);
    });
    cleanups.unshift(() => ws.terminate());
    ws.on('open', () =>
      resolve({
        ws, frames, closed,
        req: (type, body = {}) => new Promise((r) => { const i = ++id; waiters.set(i, r); ws.send(JSON.stringify({ id: i, type, ...body })); }),
      }),
    );
    ws.on('error', reject);
  });
}

const events = (c: Client) => c.frames.filter((f) => f.type === 'event' && f.sessionId);

function repo(): string {
  const d = mkdtempSync(join(tmpdir(), 'rc-srv-'));
  execFileSync('git', ['init', '-q', '-b', 'main'], { cwd: d });
  execFileSync('git', ['-c', 'user.email=t@t', '-c', 'user.name=t', 'commit', '-q', '--allow-empty', '-m', 'i'], { cwd: d });
  return d;
}

test('bad token → unauthorized and close 4401', async () => {
  const { srv } = await boot();
  const c = await connect(srv.port);
  const r = await c.req('hello', { token: 'nope', protocol: 2, lastSeq: {} });
  assert.equal(r.ok, false);
  assert.equal(r.error.code, 'unauthorized');
  assert.equal(await c.closed, 4401);
  await srv.close();
});

test('non-hello first frame → close 4401', async () => {
  const { srv } = await boot();
  const c = await connect(srv.port);
  c.ws.send(JSON.stringify({ id: 1, type: 'listSessions' }));
  assert.equal(await c.closed, 4401);
  await srv.close();
});

test('hello returns machine and sessions', async () => {
  const { srv, config } = await boot();
  const c = await connect(srv.port);
  const r = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.equal(r.ok, true);
  assert.equal(r.machine.name, config.name);
  assert.deepEqual(r.machine.clis.map((x: any) => x.id), ['fake']);
  assert.deepEqual(r.sessions, []);
  c.ws.terminate();
  await srv.close();
});

test('newSession streams sequenced events; reconnect replays exactly the missed ones', async () => {
  const { srv, config, sessions } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const r = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
  assert.equal(r.ok, true);
  const id = r.session.id;
  await until(() => events(c).some((f) => f.event.kind === 'turn_end'));
  const total = sessions.log(id).lastSeq;
  assert.deepEqual(events(c).map((f) => f.seq), Array.from({ length: total }, (_, i) => i + 1));
  c.ws.terminate();

  const c2 = await connect(srv.port);
  await c2.req('hello', { token: config.token, protocol: 2, lastSeq: { [id]: 2 } });
  await until(() => events(c2).length === total - 2);
  await new Promise((r) => setTimeout(r, 50));
  assert.deepEqual(events(c2).map((f) => f.seq), Array.from({ length: total - 2 }, (_, i) => i + 3));
  c2.ws.terminate();
  sessions.endAll();
  await srv.close();
});

test('permission answered twice → second is conflict', async () => {
  const { srv, config, sessions } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'run ls' });
  await until(() => events(c).some((f) => f.event.kind === 'permission'));
  const rq = events(c).find((f) => f.event.kind === 'permission').event.request;
  const a = await c.req('permission', { sessionId: session.id, requestId: rq.requestId, optionId: 'allow' });
  const b = await c.req('permission', { sessionId: session.id, requestId: rq.requestId, optionId: 'allow' });
  assert.equal(a.ok, true);
  assert.equal(b.error.code, 'conflict');
  sessions.endAll();
  c.ws.terminate();
  await srv.close();
});

test('getChanges lists the session file; discard of a file with prior edits needs confirmation', async () => {
  const { srv, config, sessions } = await boot();
  const cwd = repo();
  writeFileSync(join(cwd, 'x.txt'), 'mine\n'); // owner's uncommitted file before the session
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd, cli: 'fake', askBefore: 'nothing', prompt: 'edit x.txt' });
  await until(() => events(c).some((f) => f.event.kind === 'turn_end'));
  const ch = await c.req('getChanges', { sessionId: session.id });
  const x = ch.files.find((f: any) => f.path === 'x.txt');
  assert.equal(x.fromSession, true);
  assert.equal(x.hadPriorChanges, true);
  assert.equal(ch.otherSessionInRepo, false);
  const d = await c.req('discard', { sessionId: session.id, paths: ['x.txt'], confirmPrior: false });
  assert.equal(d.error.code, 'conflict');
  assert.deepEqual(d.error.paths, ['x.txt']);
  const d2 = await c.req('discard', { sessionId: session.id, paths: ['x.txt'], confirmPrior: true });
  assert.equal(d2.ok, true);
  sessions.endAll();
  c.ws.terminate();
  await srv.close();
});

test('commit commits only session files', async () => {
  const { srv, config, sessions } = await boot();
  const cwd = repo();
  writeFileSync(join(cwd, 'mine.txt'), 'owner\n');
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd, cli: 'fake', askBefore: 'nothing', prompt: 'edit a.txt' });
  await until(() => events(c).some((f) => f.event.kind === 'turn_end'));
  const r = await c.req('commit', { sessionId: session.id, message: 'agent work' });
  assert.equal(r.ok, true);
  assert.match(r.commit, /^[0-9a-f]+$/);
  const left = execFileSync('git', ['status', '--porcelain'], { cwd }).toString();
  assert.match(left, /mine\.txt/);
  assert.doesNotMatch(left, /a\.txt/);
  sessions.endAll();
  c.ws.terminate();
  await srv.close();
});

test('file routes: escapes are bad_request; diff, files and usage work', async () => {
  const { srv, config, sessions } = await boot();
  const cwd = repo();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd, cli: 'fake', askBefore: 'nothing', prompt: 'edit n.txt' });
  await until(() => events(c).some((f) => f.event.kind === 'turn_end'));
  for (const path of ['../x', '/etc/passwd']) {
    assert.equal((await c.req('readFile', { sessionId: session.id, path })).error.code, 'bad_request');
    assert.equal((await c.req('getDiff', { sessionId: session.id, path })).error.code, 'bad_request');
    assert.equal((await c.req('listFiles', { sessionId: session.id, path })).error.code, 'bad_request');
  }
  const d = await c.req('getDiff', { sessionId: session.id, path: 'n.txt' });
  assert.match(d.diff, /\+hello/);
  assert.equal(d.truncated, false);
  const f = await c.req('listFiles', { sessionId: session.id, path: '' });
  assert.ok(f.entries.some((e: any) => e.path === 'n.txt'));
  assert.equal((await c.req('readFile', { sessionId: session.id, path: 'n.txt' })).text, 'hello\n');
  const u = await c.req('getUsage', { days: 7 });
  assert.equal(u.days.length, 7);
  assert.equal(u.days[6].prompts, 1);
  const dirs = await c.req('listDirs', { path: cwd });
  assert.equal(dirs.ok, true);
  sessions.endAll();
  c.ws.terminate();
  await srv.close();
});

test('server listens on 127.0.0.1 only and answers /healthz', async () => {
  const { srv } = await boot();
  const ok = await fetch(`http://127.0.0.1:${srv.port}/healthz`);
  assert.equal(ok.status, 200);
  assert.equal(await ok.text(), 'ok');
  assert.equal((await fetch(`http://127.0.0.1:${srv.port}/`)).status, 404);
  assert.equal(srv.address, '127.0.0.1');
});

test('a client that never says hello is closed within 5 s', async () => {
  const { srv } = await boot();
  const c = await connect(srv.port);
  const t0 = Date.now();
  assert.equal(await c.closed, 4401);
  assert.ok(Date.now() - t0 < 5_500);
});

test('5 bad hellos from one Cloudflare client IP lock it out, even with the right token', async () => {
  const { config, srv } = await boot();
  const bad = { 'CF-Connecting-IP': '203.0.113.9' };
  for (let i = 0; i < 5; i++) {
    const c = await connect(srv.port, bad);
    await c.req('hello', { token: 'f'.repeat(64), protocol: 2, lastSeq: {} });
    await c.closed;
  }
  await assert.rejects(connect(srv.port, bad), /429/);
  const other = await connect(srv.port, { 'CF-Connecting-IP': '198.51.100.4' });
  const r = await other.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.equal(r.ok, true);
});

test('hello reply carries os, tunnel and awake method', async () => {
  const { config, srv } = await boot();
  const c = await connect(srv.port);
  const r = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.equal(r.machine.os, 'mac');
  assert.deepEqual(r.machine.tunnel, { url: 'https://a-b.trycloudflare.com', healthy: true });
  assert.deepEqual(r.machine.awake, { holding: false, lidProtected: false, lidWanted: true, method: null, reason: 'refused', detail: "Keeping awake isn't supported on this computer" });
});

test('broadcastMachine pushes a machine event (used when the tunnel changes)', async () => {
  const { config, srv } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  await srv.broadcastMachine();
  await until(() => c.frames.some((f) => f.type === 'event' && f.sessionId === null && f.event.kind === 'machine'));
});

test('a follow-up queued by a phone that then disconnects still runs, and replays once', async () => {
  const { config, sessions, srv } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'run ls' });
  await until(() => (sessions.get(session.id)!.pending?.length ?? 0) === 1);
  const r = await c.req('prompt', { sessionId: session.id, text: 'echo later' });
  assert.equal(r.ok, true);
  c.ws.close();
  sessions.answer(session.id, sessions.get(session.id)!.pending![0].requestId, 'allow');
  await until(() => sessions.log(session.id).since(0).filter((e) => e.event.kind === 'turn_end').length === 2);
  const c2 = await connect(srv.port);
  await c2.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  await until(() => events(c2).some((f) => f.event.kind === 'turn_end' && f.seq === sessions.get(session.id)!.lastSeq - 1) || events(c2).length >= sessions.get(session.id)!.lastSeq);
  assert.equal(events(c2).filter((f) => f.event.kind === 'user' && f.event.text === 'echo later').length, 1);
});

test('prompt: a full queue and a bad attachment come back as errors', async () => {
  const { config, sessions, srv } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'slow' });
  await until(() => sessions.get(session.id)!.state === 'working');
  for (let i = 0; i < 5; i++) assert.equal((await c.req('prompt', { sessionId: session.id, text: `echo ${i}` })).ok, true);
  const full = await c.req('prompt', { sessionId: session.id, text: 'echo 6' });
  assert.equal(full.error.code, 'conflict');
  const bad = await c.req('prompt', { sessionId: session.id, text: 'x', attachments: [{ kind: 'file', path: '../../etc/passwd' }] });
  assert.equal(bad.error.code, 'bad_request');
  sessions.end(session.id);
});

test('revertHunk: escapes are bad_request; a stale hash is a conflict', async () => {
  const { config, srv } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const cwd = repo();
  writeFileSync(join(cwd, 'n.txt'), 'hello\n');
  const { session } = await c.req('newSession', { cwd, cli: 'fake', askBefore: 'risky' });
  const esc = await c.req('revertHunk', { sessionId: session.id, path: '../x', hunk: 0, hunkHash: 'x' });
  assert.equal(esc.error.code, 'bad_request');
  const stale = await c.req('revertHunk', { sessionId: session.id, path: 'n.txt', hunk: 0, hunkHash: 'nope' });
  assert.equal(stale.error.code, 'conflict');
});

test('newSession with a bad attachment is a bad_request', async () => {
  const { config, srv } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const r = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'x', attachments: [{ kind: 'file', path: '../../etc/passwd' }] });
  assert.equal(r.error.code, 'bad_request');
});

test('setLidProtection saves the choice, applies it and reports it in machine', async () => {
  const { srv, config } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const r = await c.req('setLidProtection', { on: false });
  assert.equal(r.ok, true, JSON.stringify(r));
  assert.equal(loadConfig().lidProtection, false);
  await until(() => c.frames.some((f) => f.type === 'event' && f.event?.kind === 'machine' && f.event.machine?.awake?.lidWanted === false));
  assert.equal((await c.req('setLidProtection', { on: 'yes' })).error?.code, 'bad_request');
});

test('hello advertises the new features; setLidTimeout accepts only the offered choices', async () => {
  const { srv, config } = await boot();
  const c = await connect(srv.port);
  const r = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.deepEqual([...r.machine.features].sort(), ['lidTimeout', 'newSessionTitle', 'questions', 'sendNow']);
  assert.equal((await c.req('setLidTimeout', { minutes: 30 })).ok, true);
  assert.equal(config.lidTimeoutMin, 30);
  assert.equal((await c.req('setLidTimeout', { minutes: 0 })).ok, true);
  assert.equal(config.lidTimeoutMin, undefined);
  assert.equal((await c.req('setLidTimeout', { minutes: 7 })).error.code, 'bad_request');
  c.ws.terminate();
  await srv.close();
});

test('newSession title, sendNow and answerQuestion work over the socket', async () => {
  const { srv, config, sessions } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'ask', title: 'Pick a db' });
  assert.equal(session.title, 'Pick a db');
  await until(() => events(c).some((f) => f.event.kind === 'question'));
  const q = events(c).find((f) => f.event.kind === 'question').event.question;
  const bad = await c.req('answerQuestion', { sessionId: session.id, requestId: q.requestId, action: 'maybe' });
  assert.equal(bad.error.code, 'bad_request');
  const ok = await c.req('answerQuestion', { sessionId: session.id, requestId: q.requestId, action: 'accept', values: { question_0: 'Redis' } });
  assert.equal(ok.ok, true);
  await until(() => events(c).some((f) => f.event.kind === 'turn_end'));
  const nf = await c.req('sendNow', { sessionId: session.id, queueId: 'q-nope' });
  assert.equal(nf.error.code, 'not_found');
  sessions.endAll();
  c.ws.terminate();
  await srv.close();
});

test('a phone that drops while hello is being answered is not counted as connected', async () => {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const counts: number[] = [];
  const awake = new (class extends Awake { setClients(n: number) { counts.push(n); return super.setClients(n); } })(null);
  let release!: () => void;
  const gate = new Promise<void>((r) => (release = r));
  const slow = { ...fakeAdapter, detect: async () => { await gate; return fakeAdapter.detect(); } };
  const srv = await startServer({ config, sessions, awake, adapters: [slow], os: 'mac', tunnel: () => ({ url: null, healthy: false }) });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  const c = await connect(srv.port);
  c.ws.send(JSON.stringify({ id: 1, type: 'hello', token: config.token, protocol: 2, lastSeq: {} }));
  await new Promise((r) => setTimeout(r, 50));
  c.ws.terminate();
  await c.closed;
  await new Promise((r) => setTimeout(r, 50));
  release();
  await new Promise((r) => setTimeout(r, 100));
  assert.ok(!counts.includes(1), `counts ${JSON.stringify(counts)}`);
  await srv.close();
});
