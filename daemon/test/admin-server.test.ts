import test from 'node:test';
import assert from 'node:assert/strict';
import { request } from 'node:http';
import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

import { tempDir } from './helpers.ts';
import { createAdmin, type RunningAdmin } from '../src/admin/index.ts';
import { AdminBus } from '../src/admin/bus.ts';
import { PowerLog } from '../src/admin/powerlog.ts';
import { Timeline } from '../src/admin/timeline.ts';
import { writeLaunch } from '../src/admin/launch.ts';
import type { AdminDeps } from '../src/admin/types.ts';
import { AuthGuard } from '../src/authguard.ts';
import { ClientRegistry } from '../src/clients.ts';
import { ConnectionHistory } from '../src/connhistory.ts';
import { ADMIN_SECURITY_HEADERS } from '../src/constants/index.ts';

const TOKEN = 'a'.repeat(64);

async function boot(over: Partial<AdminDeps> = {}) {
  const home = tempDir('rc-adm-');
  const webDir = tempDir('rc-adm-');
  writeFileSync(join(webDir, 'index.html'), '<!doctype html><title>rc</title>');
  writeFileSync(join(webDir, 'app.js'), 'export {}');
  const calls: string[] = [];
  let lid = true, rotated = false;
  const registry = new ClientRegistry();
  const deps: AdminDeps = {
    config: { machineId: 'm1', name: 'Test PC', token: TOKEN, port: 7420, recentProjects: [] },
    home, os: 'wsl', startedAt: Date.now() - 134 * 60_000, version: { package: '0.1.0', commit: 'abc1234' },
    awake: { status: () => ({ holding: true, lidProtected: lid, lidWanted: lid, method: 'powercfg', reason: lid ? 'protected' : 'off' }) },
    tunnel: () => ({ url: 'https://solid-carry-aids.trycloudflare.com', healthy: true }),
    stats: { sample: () => ({ cpu: 12, mem: 40, battery: 10, charging: true, uptimeS: 100 }) },
    registry, history: new ConnectionHistory(home), timeline: new Timeline(home), guard: new AuthGuard(),
    sessionList: () => [{ id: 's1', title: '<img src=x onerror=alert(1)>', cwd: '/x', project: 'x', cli: 'kiro', askBefore: 'risky', state: 'needs_you', createdAt: '2026-12-27T10:00:00Z', updatedAt: '2026-12-27T11:00:00Z', lastSeq: 1, added: 3, removed: 1, filesChanged: 1, queued: 0, pending: [{ requestId: 'r1', toolCallId: 't', title: 'Run', kind: 'execute', detail: 'npm test\u0000x', options: [] }] } as any],
    usage: () => [],
    powerLog: new PowerLog('wsl', async () => ({ kind: 'ok', stdout: '[]' })),
    dns: async () => true,
    applyLid: async (on) => { lid = on; calls.push(`lid:${on}`); },
    rotateToken: async () => { rotated = true; calls.push('rotate'); return registry.closeAll(4401, 'token rotated'); },
    rotatedSinceStart: () => rotated,
    bus: new AdminBus(), log: (l) => calls.push(l), port: 0, webDir, streamPollMs: 40, streamHeartbeatMs: 80, ...over,
  };
  const admin = await createAdmin(deps);
  return { admin, deps, home, calls };
}

type Res = { status: number; headers: Record<string, any>; body: string };
function raw(port: number, o: { method?: string; path?: string; headers?: Record<string, string | string[]>; body?: string } = {}): Promise<Res> {
  return new Promise((resolve, reject) => {
    const headers: Record<string, any> = { host: `localhost:${port}`, ...(o.headers ?? {}) };
    if (o.body !== undefined) headers['content-length'] = Buffer.byteLength(o.body);
    const q = request({ host: '127.0.0.1', port, method: o.method ?? 'GET', path: o.path ?? '/', headers, setHost: false }, (r) => {
      let b = ''; r.on('data', (c) => (b += c)); r.on('end', () => resolve({ status: r.statusCode!, headers: r.headers, body: b }));
    });
    q.on('error', reject);
    q.end(o.body);
  });
}

async function login(a: RunningAdmin, home: string) {
  const { code } = writeLaunch(home, a.port);
  const r = await raw(a.port, { method: 'POST', path: '/api/session', headers: { 'content-type': 'application/json', origin: `http://localhost:${a.port}` }, body: JSON.stringify({ code }) });
  assert.equal(r.status, 200);
  const session = JSON.parse(r.body).session as string;
  const call = (method: string, path: string, body?: unknown, extra: Record<string, string> = {}) =>
    raw(a.port, { method, path, headers: { 'x-admin-session': session, origin: `http://localhost:${a.port}`, ...(body !== undefined ? { 'content-type': 'application/json' } : {}), ...extra }, body: body === undefined ? undefined : JSON.stringify(body) });
  return { session, call };
}

test('the page and its script are served, with every hardening header', async () => {
  const { admin } = await boot();
  const a = await raw(admin.port, { path: '/' });
  assert.equal(a.status, 200);
  for (const [k, v] of Object.entries(ADMIN_SECURITY_HEADERS)) assert.equal(a.headers[k], v, k);
  assert.match(a.headers['content-type'], /text\/html/);
  assert.equal((await raw(admin.port, { path: '/assets/app.js' })).status, 200);
  await admin.close();
});

test('every refusal is the same empty 404: wrong Host, tunnel headers, absolute URI, bad path', async () => {
  const { admin } = await boot();
  const p = admin.port;
  const cases: Parameters<typeof raw>[1][] = [
    { headers: { host: 'x.trycloudflare.com', 'cf-connecting-ip': '8.8.8.8' } },
    { headers: { 'cf-connecting-ip': '' } },
    { headers: { 'x-forwarded-for': '1.2.3.4' } },
    { headers: { host: 'evil.com' } }, { headers: { host: `localhost:${p + 1}` } }, { headers: { host: 'localhost' } },
    { path: '//x' }, { path: '/%2e%2e/x' }, { path: '/unknown' }, { path: '/assets/nothing.js' }, { path: '/assets/../index.html' },
  ];
  for (const c of cases) {
    const r = await raw(p, c);
    assert.equal(r.status, 404, JSON.stringify(c));
    assert.equal(r.body, '');
  }
  const unknown = await raw(p, { path: '/unknown' });
  const blocked = await raw(p, { headers: { host: 'evil.com' } });
  assert.deepEqual(blocked.headers['content-length'], unknown.headers['content-length']);
  await admin.close();
});

test('an upgrade is refused', async () => {
  const { admin } = await boot();
  const r = await raw(admin.port, { path: '/', headers: { connection: 'Upgrade', upgrade: 'websocket' } });
  assert.ok(r.status === 404 || r.status === 200);
  await admin.close();
});

test('without a session the API says session_expired (401), and the live stream too', async () => {
  const { admin } = await boot();
  const r = await raw(admin.port, { path: '/api/overview' });
  assert.equal(r.status, 401);
  assert.equal(JSON.parse(r.body).error, 'session_expired');
  assert.equal((await raw(admin.port, { path: '/events' })).status, 401);
  assert.equal((await raw(admin.port, { path: '/api/overview', headers: { 'x-admin-session': 'nope' } })).status, 401);
  await admin.close();
});

test('login needs the exact Origin, a JSON type and a good code', async () => {
  const { admin, home } = await boot();
  const { code } = writeLaunch(home, admin.port);
  const body = JSON.stringify({ code });
  const base = { method: 'POST', path: '/api/session', body };
  assert.equal((await raw(admin.port, { ...base, headers: { 'content-type': 'application/json' } })).status, 403);
  assert.equal((await raw(admin.port, { ...base, headers: { 'content-type': 'application/json', origin: 'null' } })).status, 403);
  assert.equal((await raw(admin.port, { ...base, headers: { 'content-type': 'application/json', origin: 'http://evil.com' } })).status, 403);
  assert.equal((await raw(admin.port, { ...base, headers: { 'content-type': 'text/plain', origin: `http://localhost:${admin.port}` } })).status, 415);
  assert.equal((await raw(admin.port, { ...base, headers: { 'content-type': 'application/json', origin: `http://localhost:${admin.port}`, 'sec-fetch-site': 'cross-site' } })).status, 403);
  assert.equal((await raw(admin.port, { ...base, headers: { 'content-type': 'application/json', origin: `http://localhost:${admin.port}` } })).status, 200);
  await admin.close();
});

test('a big body is refused and junk JSON is a 400', async () => {
  const { admin } = await boot();
  const h = { 'content-type': 'application/json', origin: `http://localhost:${admin.port}` };
  assert.equal((await raw(admin.port, { method: 'POST', path: '/api/session', headers: h, body: '{ nope' })).status, 400);
  const big = await raw(admin.port, { method: 'POST', path: '/api/session', headers: h, body: JSON.stringify({ code: 'x'.repeat(10_000) }) }).catch(() => ({ status: 413 }));
  assert.equal(big.status, 413);
  assert.equal((await raw(admin.port, { path: '/' })).status, 200);
  await admin.close();
});

test('after login: overview has the facts and never the token; titles are only data', async () => {
  const { admin, home } = await boot();
  const { call } = await login(admin, home);
  const r = await call('GET', '/api/overview');
  assert.equal(r.status, 200);
  const o = JSON.parse(r.body);
  assert.equal(o.tunnel.host, 'solid-carry-aids.trycloudflare.com');
  assert.equal(o.battery.percent, 10);
  assert.equal(o.rc.version, '0.1.0');
  assert.equal(o.awake.reason, 'protected');
  assert.equal(o.approvals[0].detail, 'npm test x');
  assert.ok(!r.body.includes(TOKEN));
  for (const p of ['/api/clients', '/api/security', '/api/tunnel', '/api/diagnose', '/api/power-history', '/api/timeline', '/api/usage']) {
    const x = await call('GET', p);
    assert.equal(x.status, 200, p);
    assert.ok(!x.body.includes(TOKEN), p);
  }
  await admin.close();
});

test('only the pairing call returns the code, and it is not cached', async () => {
  const { admin, home } = await boot();
  const { call } = await login(admin, home);
  const r = await call('POST', '/api/pairing', {});
  const j = JSON.parse(r.body);
  assert.equal(r.headers['cache-control'], 'no-store, max-age=0');
  assert.ok(j.payload.includes(TOKEN));
  assert.equal(JSON.parse(j.payload).url, 'wss://solid-carry-aids.trycloudflare.com/v1');
  assert.ok(j.matrix.length >= 41 && j.matrix.every((row: boolean[]) => row.length === j.matrix.length));
  assert.equal((await raw(admin.port, { path: '/api/pairing', headers: { 'x-admin-session': 'x' } })).status, 401);
  await admin.close();
});

test('pairing with no tunnel says so and returns no code', async () => {
  const { admin, home } = await boot({ tunnel: () => ({ url: null, healthy: false }) });
  const { call } = await login(admin, home);
  const j = JSON.parse((await call('POST', '/api/pairing', {})).body);
  assert.equal(j.down, true);
  assert.ok(!JSON.stringify(j).includes(TOKEN));
  await admin.close();
});

test('lid off needs a one-time confirm id; lid on does not; the phone logic is the one that runs', async () => {
  const { admin, home, calls } = await boot();
  const { call } = await login(admin, home);
  assert.equal((await call('POST', '/api/awake/lid', { on: false })).status, 403);
  assert.equal((await call('POST', '/api/awake/lid', { on: 'no' })).status, 400);
  const { confirmId } = JSON.parse((await call('POST', '/api/confirm', { action: 'lid-off' })).body);
  assert.equal((await call('POST', '/api/awake/lid', { on: false, confirmId })).status, 200);
  assert.equal((await call('POST', '/api/awake/lid', { on: false, confirmId })).status, 403);
  assert.equal((await call('POST', '/api/awake/lid', { on: true })).status, 200);
  assert.deepEqual(calls.filter((c) => c.startsWith('lid:')), ['lid:false', 'lid:true']);
  assert.ok(calls.some((c) => c.includes('close-lid protection turned off')));
  await admin.close();
});

test('rotate: needs confirm for that action, closes phones, logs a line with no token', async () => {
  const { admin, home, calls, deps } = await boot();
  const { call } = await login(admin, home);
  assert.equal((await call('POST', '/api/pairing/rotate', {})).status, 403);
  const wrong = JSON.parse((await call('POST', '/api/confirm', { action: 'lid-off' })).body).confirmId;
  assert.equal((await call('POST', '/api/pairing/rotate', { confirmId: wrong })).status, 403);
  const id = JSON.parse((await call('POST', '/api/confirm', { action: 'rotate' })).body).confirmId;
  const r = await call('POST', '/api/pairing/rotate', { confirmId: id });
  assert.equal(r.status, 200);
  assert.equal(JSON.parse(r.body).disconnected, 0);
  assert.ok(calls.includes('rotate'));
  assert.ok(calls.some((c) => /token rotated/.test(c)));
  assert.ok(!calls.join('\n').includes(TOKEN));
  assert.equal(deps.rotatedSinceStart(), true);
  await admin.close();
});

test('a failed rotate says the old token still works', async () => {
  const { admin, home } = await boot({ rotateToken: async () => { throw new Error('disk full'); } });
  const { call } = await login(admin, home);
  const id = JSON.parse((await call('POST', '/api/confirm', { action: 'rotate' })).body).confirmId;
  const r = await call('POST', '/api/pairing/rotate', { confirmId: id });
  assert.equal(r.status, 500);
  assert.match(JSON.parse(r.body).message, /old one still works/);
  assert.ok(!r.body.includes('disk full'));
  await admin.close();
});

test('unknown actions, unknown routes and wrong methods get the right codes', async () => {
  const { admin, home } = await boot();
  const { call } = await login(admin, home);
  assert.equal((await call('POST', '/api/confirm', { action: 'delete-everything' })).status, 400);
  assert.equal((await call('GET', '/api/nothing')).status, 404);
  assert.equal((await call('POST', '/api/overview', {})).status, 405);
  assert.equal((await call('GET', '/api/pairing')).status, 405);
  assert.equal((await call('POST', '/', {})).status, 405);
  await admin.close();
});

test('sign out ends the session', async () => {
  const { admin, home } = await boot();
  const { call } = await login(admin, home);
  assert.equal((await call('POST', '/api/signout', {})).status, 200);
  assert.equal((await call('GET', '/api/overview')).status, 401);
  await admin.close();
});

test('requests over the rate limit get 429', async () => {
  const { admin, home } = await boot();
  const { call } = await login(admin, home);
  const codes = await Promise.all(Array.from({ length: 40 }, () => call('GET', '/api/usage').then((r) => r.status)));
  assert.ok(codes.includes(429));
  await admin.close();
});

test('the live stream: snapshot first, heartbeat, change pushes, cap of one per session, closes on sign out', async () => {
  const { admin, home, deps } = await boot();
  const { session, call } = await login(admin, home);
  const chunks: string[] = [];
  let status = 0;
  const req = request({ host: '127.0.0.1', port: admin.port, path: '/events', headers: { host: `localhost:${admin.port}`, 'x-admin-session': session }, setHost: false }, (r) => {
    status = r.statusCode!;
    r.on('data', (c) => chunks.push(String(c)));
  });
  req.end();
  await new Promise((r) => setTimeout(r, 120));
  assert.equal(status, 200);
  assert.ok(chunks[0]!.startsWith('data: {'));
  assert.ok(!chunks.join('').includes(TOKEN));
  await new Promise((r) => setTimeout(r, 200));
  assert.ok(chunks.some((c) => c.includes(': keep-alive')));
  const before = chunks.length;
  deps.bus.changed();
  await new Promise((r) => setTimeout(r, 1200));
  assert.ok(chunks.length > before);
  assert.equal((await call('GET', '/events')).status, 429);
  await call('POST', '/api/signout', {});
  await new Promise((r) => setTimeout(r, 100));
  req.destroy();
  await admin.close();
});

test('closing the portal ends open streams', async () => {
  const { admin, home } = await boot();
  const { session } = await login(admin, home);
  let ended = false;
  const req = request({ host: '127.0.0.1', port: admin.port, path: '/events', headers: { host: `localhost:${admin.port}`, 'x-admin-session': session }, setHost: false }, (r) => { r.on('end', () => (ended = true)); r.on('close', () => (ended = true)); r.resume(); });
  req.on('error', () => {});
  req.end();
  await new Promise((r) => setTimeout(r, 100));
  await admin.close();
  await new Promise((r) => setTimeout(r, 50));
  assert.ok(ended);
});

test('two portals on one port: the second fails with an error the daemon can log', async () => {
  const { admin } = await boot();
  await assert.rejects(boot({ port: admin.port }), /EADDRINUSE/);
  await admin.close();
});

test('the probe asks the tunnel for its health and reports the answer', async () => {
  const fetchFn = (async () => new Response('ok')) as typeof fetch;
  const { admin, home } = await boot({ fetchFn });
  const { call } = await login(admin, home);
  const j = JSON.parse((await call('POST', '/api/probe', {})).body);
  assert.equal(j.ok, true);
  await admin.close();
  mkdirSync(join(home, 'x'), { recursive: true });
});

test('Tier 2: logs tail is bounded and filtered, and takes no file name', async () => {
  const dir = tempDir('rc-adm-');
  const logFile = join(dir, 'daemon.log');
  writeFileSync(logFile, ['[rc] listening', 'cloudflared: connection ok', `[rc] token ${TOKEN} seen`, 'x\u0007y'].join('\n') + '\n');
  const { admin, home } = await boot({ logFile });
  const { call } = await login(admin, home);
  const all = JSON.parse((await call('GET', '/api/logs?lines=2')).body);
  assert.equal(all.lines.length, 2);
  const f = JSON.parse((await call('GET', '/api/logs?q=CLOUDFLARED')).body);
  assert.deepEqual(f.lines.map((l: any) => l.source), ['other']);
  const odd = JSON.parse((await call('GET', '/api/logs?file=/etc/passwd&lines=abc')).body);
  assert.ok(odd.lines.every((l: any) => !l.text.includes('root:')));
  assert.ok(odd.lines.some((l: any) => l.text === 'x y'), 'control characters are replaced');
  await admin.close();
});

test('Tier 2: update, sessions, usage and battery policy answer, and a missing source is not an error', async () => {
  let usageCalls = 0;
  const { admin, home } = await boot({
    update: async () => ({ current: 'aaa', latest: 'bbb', behind: 2, ahead: 0, commits: [{ sha: 'bbb', subject: 'new thing' }], dirty: false, busy: false, restartable: true }),
    usage: () => { usageCalls++; return [{ date: '2026-12-27', prompts: 3, toolCalls: 4, filesChanged: 1, activeMinutes: 9 }]; },
  });
  const { call } = await login(admin, home);
  const u = JSON.parse((await call('GET', '/api/update')).body);
  assert.deepEqual([u.available, u.behind, u.commits[0].subject], [true, 2, 'new thing']);
  const s = JSON.parse((await call('GET', '/api/sessions')).body);
  assert.equal(s.sessions[0].waiting, 1);
  assert.equal(s.sessions[0].title, '<img src=x onerror=alert(1)>', 'text is returned as text; the page never renders it as markup');
  await call('GET', '/api/usage'); await call('GET', '/api/usage');
  assert.equal(usageCalls, 1, 'usage is cached for 30 s');
  const b = JSON.parse((await call('GET', '/api/battery-policy')).body);
  assert.deepEqual([b.ok, b.error], [false, 'unsupported']);
  await admin.close();
  const bare = await boot({ update: undefined });
  const l2 = await login(bare.admin, bare.home);
  assert.equal(JSON.parse((await l2.call('GET', '/api/update')).body).supported, false);
  assert.equal(JSON.parse((await l2.call('GET', '/api/logs')).body).missing, true);
  await bare.admin.close();
});

test('Tier 2: the diagnostics bundle has no token, no machine id and no full IP address', async () => {
  const dir = tempDir('rc-adm-');
  const logFile = join(dir, 'daemon.log');
  writeFileSync(logFile, `[rc] phone 203.0.113.77 used ${TOKEN}\n[rc] id m1-secret-machine\n`);
  const { admin, home, deps } = await boot({ logFile });
  deps.config.machineId = 'm1-secret-machine';
  const { call } = await login(admin, home);
  const r = await call('POST', '/api/diagnostics/bundle', {});
  assert.equal(r.status, 200);
  assert.ok(!r.body.includes(TOKEN));
  assert.ok(!r.body.includes('m1-secret-machine'));
  assert.ok(!r.body.includes('203.0.113.77'));
  assert.match(r.body, /203\.0\.113\.x/);
  const b = JSON.parse(r.body);
  assert.equal(b.kind, 'rc-diagnostics');
  assert.equal(b.config.token, undefined);
  assert.equal(b.diagnose.checks.length, 9);
  await admin.close();
});
