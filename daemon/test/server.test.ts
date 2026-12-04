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
import { tailscaleIp } from '../src/net.ts';

const cleanups: (() => unknown)[] = [];
after(async () => { for (const c of cleanups) await c(); });

async function boot() {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const awake = new Awake(async () => ({ code: 0 }), (() => ({ on() {}, kill() {} })) as any);
  const srv = await startServer({ config, sessions, awake, adapters: [fakeAdapter], hosts: ['127.0.0.1'] });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  return { config, sessions, srv };
}

type Client = { ws: WebSocket; frames: any[]; closed: Promise<number>; req: (type: string, body?: object) => Promise<any> };

function connect(port: number): Promise<Client> {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`ws://127.0.0.1:${port}/v1`);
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
  const r = await c.req('hello', { token: 'nope', protocol: 1, lastSeq: {} });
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
  const r = await c.req('hello', { token: config.token, protocol: 1, lastSeq: {} });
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
  await c.req('hello', { token: config.token, protocol: 1, lastSeq: {} });
  const r = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
  assert.equal(r.ok, true);
  const id = r.session.id;
  await until(() => events(c).some((f) => f.event.kind === 'turn_end'));
  const total = sessions.log(id).lastSeq;
  assert.deepEqual(events(c).map((f) => f.seq), Array.from({ length: total }, (_, i) => i + 1));
  c.ws.terminate();

  const c2 = await connect(srv.port);
  await c2.req('hello', { token: config.token, protocol: 1, lastSeq: { [id]: 2 } });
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
  await c.req('hello', { token: config.token, protocol: 1, lastSeq: {} });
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
  await c.req('hello', { token: config.token, protocol: 1, lastSeq: {} });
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
  await c.req('hello', { token: config.token, protocol: 1, lastSeq: {} });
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

test('tailscaleIp picks the 100.64/10 address', () => {
  const ifs: any = {
    lo0: [{ family: 'IPv4', address: '127.0.0.1', internal: true }],
    en0: [{ family: 'IPv4', address: '192.168.1.5', internal: false }],
    utun4: [{ family: 'IPv6', address: 'fd7a::1', internal: false }, { family: 'IPv4', address: '100.101.7.9', internal: false }],
  };
  assert.equal(tailscaleIp(ifs), '100.101.7.9');
  assert.equal(tailscaleIp({ en0: ifs.en0 }), undefined);
});

test('file routes: escapes are bad_request; diff, files and usage work', async () => {
  const { srv, config, sessions } = await boot();
  const cwd = repo();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 1, lastSeq: {} });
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
