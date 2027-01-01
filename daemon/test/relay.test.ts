import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawn, type ChildProcess } from 'node:child_process';
import { existsSync, realpathSync } from 'node:fs';
import { createServer } from 'node:net';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { fakeAdapter, tempDir, tempHome } from './helpers.ts';
import { writeLaunch } from '../src/admin/launch.ts';
import { PowerLog } from '../src/admin/powerlog.ts';
import { Awake } from '../src/awake.ts';
import { loadConfig } from '../src/config.ts';
import { RelayHost } from '../src/relay.ts';
import { RelaySeal, relayRoom } from '../src/relaycrypto.ts';
import { openPoll, openSocket, RelayError, type RelayConfig, type RelayLink } from '../src/relaylink.ts';
import { askRelay } from '../src/relaysetup.ts';
import { startServer } from '../src/server.ts';
import { SessionManager } from '../src/sessions.ts';

// The real relay (relay/src/index.ts) in Cloudflare's local runtime, the real server, and a phone made of the same link code.
const relayDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'relay');
const wrangler = join(relayDir, 'node_modules', '.bin', 'wrangler');
const skip = existsSync(wrangler) ? false : 'run npm install in relay/ first';
const KEY = 'k'.repeat(64);
let relay: RelayConfig, worker: ChildProcess, port: number;
const cleanups: (() => unknown)[] = [];

async function until(fn: () => boolean | Promise<boolean>, ms: number) {
  for (const end = Date.now() + ms; !(await fn());) { if (Date.now() > end) throw new Error('timeout'); await new Promise((r) => setTimeout(r, 50)); }
}
const freePort = () => new Promise<number>((r) => { const s = createServer().listen(0, '127.0.0.1', () => { const p = (s.address() as any).port; s.close(() => r(p)); }); });
async function startWorker() {
  worker = spawn(wrangler, ['dev', '--ip', '127.0.0.1', '--port', String(port), '--inspector-port', '0', '--var', `RELAY_KEY:${KEY}`, '--show-interactive-dev-session=false'],
    { cwd: relayDir, stdio: 'ignore', detached: true, env: { ...process.env, WRANGLER_SEND_METRICS: 'false', CI: '1' } });
  await until(async () => (await fetch(`http://127.0.0.1:${port}/health`).then((r) => r.ok, () => false)), 40_000);
}
const stopWorker = () => { try { process.kill(-worker.pid!, 'SIGKILL'); } catch { /* gone */ } };

before(async () => { if (skip) return; port = await freePort(); relay = { url: `http://127.0.0.1:${port}`, key: KEY }; await startWorker(); });
after(async () => { for (const c of cleanups.reverse()) await c(); if (!skip) stopWorker(); });

async function boot(openers?: ConstructorParameters<typeof RelayHost>[0]['openers']) {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0, adminPort: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const kHome = realpathSync(tempDir('rc-relay-home-'));
  let host: RelayHost;
  const srv = await startServer({
    config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: null, healthy: false }), home, admin: true, knowledge: { home: kHome, claudeRoot: join(kHome, 'p') },
    relay: { config: relay, status: () => host.status() }, onRotate: () => host.rekey(),
    adminOverrides: { powerLog: new PowerLog('mac'), log: () => {} },
  });
  host = new RelayHost({ config, relay, port: srv.port, onBadKey: (ip) => srv.guard.fail(ip), openers, backoff: [100] });
  host.start();
  cleanups.push(() => sessions.endAll(), () => srv.close(), () => host.stop());
  await until(() => host.status().connected, 10_000);
  return { home, config, srv, host };
}

type Phone = { req: (type: string, body?: object) => Promise<any>; closed: Promise<number>; link: RelayLink; ping: () => Promise<void> };
async function phone(open: typeof openSocket, token: string, room = relayRoom(token)): Promise<Phone> {
  const hi = RelaySeal.greeting();
  let seal: RelaySeal | null = null, id = 0, ponged = () => {};
  const waiting = new Map<number, (m: any) => void>();
  let greeted!: () => void, bye!: (c: number) => void;
  const ready = new Promise<void>((r) => { greeted = r; }), closed = new Promise<number>((r) => { bye = r; });
  const link = await open(relay, room, 'phone', {
    onFrame: (b) => {
      if (!seal) { seal = RelaySeal.make('phone', token, hi, b)!; return greeted(); }
      const m = seal.open(b);
      if (m.kind === 'pong') ponged();
      if (m.kind === 'text') { const f = JSON.parse(m.text); waiting.get(f.replyTo)?.(f); }
    },
    onClose: bye,
  });
  cleanups.push(() => link.close());
  link.send(hi);
  await Promise.race([ready, closed]);
  return {
    link, closed, ping: () => new Promise((r) => { ponged = r; link.send(seal!.ping()); }),
    req: (type, body = {}) => new Promise((r) => { const i = ++id; waiting.set(i, r); for (const x of seal!.text(JSON.stringify({ id: i, type, ...body }))) link.send(x); }),
  };
}
const hello = (p: Phone, token: string) => p.req('hello', { token, protocol: 2 });

for (const [name, computerWay] of [['WebSocket', undefined], ['plain HTTPS', [async () => { throw new Error('blocked'); }, openPoll]]] as const) {
  test(`computer over ${name}: phones work over both ways`, { skip }, async () => {
    const { config, srv, host } = await boot(computerWay as any);
    assert.equal(host.status().via, computerWay ? 'https' : 'websocket');
    for (const open of [openSocket, openPoll]) {
      const p = await phone(open as typeof openSocket, config.token);
      const h = await hello(p, config.token);
      assert.equal(h.ok, true);
      assert.deepEqual(h.relay, relay, 'a phone that came through the tunnel learns the relay this way');
      // the answer repeats the request's name, so this checks a message of several records in both directions
      const long = 'é'.repeat(400_000);
      assert.equal((await p.req(long)).error.message, `unknown request ${long}`);
      const many = await Promise.all(Array.from({ length: 50 }, (_, i) => p.req(`n${i}`)));
      assert.deepEqual(many.map((m) => m.error.message), Array.from({ length: 50 }, (_, i) => `unknown request n${i}`));
      await p.ping();
    }
    assert.deepEqual(await askRelay(relay, config.token), { ok: true, computer: true, phones: 2 });
    assert.equal(srv.guard.snapshot().failsLastHour, 0);
  });
}

test('a computer that is not there, and a stranger', { skip }, async () => {
  const token = 'ef'.repeat(32);
  for (const open of [openSocket, openPoll]) {
    const t = Date.now();
    await assert.rejects(open(relay, relayRoom(token), 'phone', { onFrame() {}, onClose() {} }), (e: RelayError) => e.code === 4404);
    assert.ok(Date.now() - t < 2_000, 'said at once');
  }
  const stranger = { ...relay, key: 'x'.repeat(64) };
  await assert.rejects(openSocket(stranger, relayRoom(token), 'phone', { onFrame() {}, onClose() {} }), (e: RelayError) => e.status === 404);
  assert.deepEqual(await askRelay(stranger, token), { ok: false, status: 404 });
});

test('a phone with a wrong token is hung up on and counted, and never reaches the server', { skip }, async () => {
  const { config, srv } = await boot();
  const p = await phone(openSocket, '0'.repeat(64), relayRoom(config.token));
  void hello(p, config.token);
  assert.equal(await p.closed, 4401);
  assert.equal(srv.guard.snapshot().failsLastHour, 1);
});

test('the token is rotated: the old phone hears it, the computer moves to the new room', { skip }, async () => {
  const { home, config, srv } = await boot();
  const old = config.token;
  const p = await phone(openSocket, old);
  assert.equal((await hello(p, old)).ok, true);
  const post = async (path: string, body: object, session?: string) => (await fetch(`http://127.0.0.1:${srv.adminPort}${path}`, {
    method: 'POST', headers: { 'content-type': 'application/json', origin: `http://127.0.0.1:${srv.adminPort}`, ...(session ? { 'x-admin-session': session } : {}) }, body: JSON.stringify(body),
  })).json() as any;
  const { session } = await post('/api/session', { code: writeLaunch(home, srv.adminPort!).code });
  await post('/api/pairing/rotate', { confirmId: (await post('/api/confirm', { action: 'rotate' }, session)).confirmId }, session);
  assert.notEqual(config.token, old);
  assert.equal(await p.closed, 4401);
  await until(async () => { const a = await askRelay(relay, config.token); return a.ok && a.computer; }, 10_000);
  const q = await phone(openSocket, config.token);
  assert.equal((await hello(q, config.token)).ok, true);
});

test('the relay goes away and comes back: the computer is in its room again', { skip }, async () => {
  const { config, host } = await boot();
  stopWorker();
  await until(() => !host.status().connected, 10_000);
  await startWorker();
  await until(() => host.status().connected, 10_000);
  const p = await phone(openSocket, config.token);
  assert.equal((await hello(p, config.token)).ok, true);
});
