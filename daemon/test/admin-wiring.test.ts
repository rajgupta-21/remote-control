import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { connect as netConnect } from 'node:net';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import WebSocket from 'ws';

import { tempHome, fakeAdapter, tempDir } from './helpers.ts';
import { loadConfig } from '../src/config.ts';
import { SessionManager } from '../src/sessions.ts';
import { Awake } from '../src/awake.ts';
import { startServer, type ServerDeps } from '../src/server.ts';
import { writeLaunch } from '../src/admin/launch.ts';
import { PowerLog } from '../src/admin/powerlog.ts';

// The admin portal wired into the real server (port 0 for both listeners, a temp home, no real tunnel, DNS or PowerShell).
const cleanups: (() => unknown)[] = [];
after(async () => { for (const c of cleanups) await c(); });

async function boot(admin: boolean, cfg: Record<string, unknown> = {}, extra: Partial<ServerDeps> = {}) {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0, adminPort: 0, ...cfg };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const kHome = tempDir('rc-srv-home-');
  const srv = await startServer({
    config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: 'https://a-b.trycloudflare.com', healthy: true }),
    knowledge: { home: kHome, claudeRoot: join(kHome, '.claude', 'projects') },
    admin, home, adminOverrides: { powerLog: new PowerLog('mac'), dns: async () => true, log: () => {} }, ...extra,
  });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  return { home, config, srv };
}

/** One raw HTTP request; returns the status line and body. */
function raw(port: number, request: string): Promise<string> {
  return new Promise((resolve) => {
    const s = netConnect(port, '127.0.0.1', () => s.write(request));
    let out = '';
    s.on('data', (d) => { out += d; });
    s.on('close', () => resolve(out));
    s.on('error', () => resolve(out));
    setTimeout(() => s.destroy(), 1500).unref();
  });
}

async function api(port: number, method: string, path: string, session?: string, body?: object) {
  const res = await fetch(`http://127.0.0.1:${port}${path}`, {
    method,
    headers: { ...(session ? { 'x-admin-session': session } : {}), ...(method !== 'GET' ? { 'content-type': 'application/json', origin: `http://127.0.0.1:${port}` } : {}) },
    body: method !== 'GET' ? JSON.stringify(body ?? {}) : undefined,
  });
  return { status: res.status, json: await res.json().catch(() => ({})) as any };
}

async function login(home: string, port: number): Promise<string> {
  const { code } = writeLaunch(home, port);
  const r = await api(port, 'POST', '/api/session', undefined, { code });
  assert.equal(r.status, 200);
  return r.json.session;
}

function phone(port: number, token: string, headers: Record<string, string> = {}) {
  return new Promise<{ ws: WebSocket; reply: any; closed: Promise<number> }>((resolve, reject) => {
    const ws = new WebSocket(`ws://127.0.0.1:${port}/v1`, { headers });
    const closed = new Promise<number>((r) => ws.on('close', (c) => r(c)));
    cleanups.unshift(() => ws.terminate());
    ws.on('error', reject);
    ws.on('message', (d) => { const f = JSON.parse(String(d)); if (f.replyTo === 1) resolve({ ws, reply: f, closed }); });
    ws.on('open', () => ws.send(JSON.stringify({ id: 1, type: 'hello', token, protocol: 2, lastSeq: {} })));
  });
}

test('the portal is off unless asked, and off when adminPortal is false', async () => {
  const a = await boot(false);
  assert.equal(a.srv.adminPort, null);
  const b = await boot(true, { adminPortal: false });
  assert.equal(b.srv.adminPort, null);
  const c = await boot(true);
  assert.ok(c.srv.adminPort && c.srv.adminPort !== c.srv.port);
});

test('a malformed request path gets 400 and the daemon keeps answering', async () => {
  const { srv } = await boot(false);
  assert.match(await raw(srv.port, 'GET //[ HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n'), /^HTTP\/1\.1 400/);
  const ok = await fetch(`http://127.0.0.1:${srv.port}/healthz`);
  assert.equal(await ok.text(), 'ok');
});

test('a browser page (Origin header) cannot open /v1, a native client can', async () => {
  const { srv, config } = await boot(false);
  const refused = await new Promise<number>((resolve) => {
    const ws = new WebSocket(`ws://127.0.0.1:${srv.port}/v1`, { headers: { origin: 'http://evil.example' } });
    ws.on('unexpected-response', (_q, res) => resolve(res.statusCode ?? 0));
    ws.on('error', () => {});
  });
  assert.equal(refused, 403);
  const p = await phone(srv.port, config.token);
  assert.equal(p.reply.ok, true);
});

test('the portal shows a phone after hello, and the lid switch matches the phone handler', async () => {
  const { srv, home, config } = await boot(true);
  const port = srv.adminPort!;
  const session = await login(home, port);
  const p = await phone(srv.port, config.token);
  assert.equal(p.reply.ok, true);
  const clients = await api(port, 'GET', '/api/clients', session);
  assert.equal(clients.json.phones.length, 1);
  assert.equal(config.lidProtection, undefined);
  const r = await api(port, 'POST', '/api/awake/lid', session, { on: true });
  assert.equal(r.status, 200);
  assert.equal(config.lidProtection, true);
  const bad = await api(port, 'POST', '/api/awake/lid', session, { on: 'yes' });
  assert.equal(bad.status, 400);
  const off = await api(port, 'POST', '/api/awake/lid', session, { on: false });
  assert.equal(off.status, 403, 'turning protection off needs the server-side confirmation');
});

test('rotating the token saves it, closes every phone and does not count the old phone as a guess', async () => {
  const { srv, home, config } = await boot(true);
  const port = srv.adminPort!;
  const session = await login(home, port);
  const oldToken = config.token;
  const p = await phone(srv.port, oldToken);
  const c = await api(port, 'POST', '/api/confirm', session, { action: 'rotate' });
  assert.equal(c.json.phones, 1);
  const r = await api(port, 'POST', '/api/pairing/rotate', session, { confirmId: c.json.confirmId });
  assert.equal(r.status, 200);
  assert.equal(r.json.disconnected, 1);
  assert.equal(await p.closed, 4401);
  assert.notEqual(config.token, oldToken);
  assert.equal(JSON.parse(readFileSync(join(home, 'config.json'), 'utf8')).token, config.token);
  // the old phone retries: unauthorized, but not counted towards a lock-out
  const retry = await phone(srv.port, oldToken);
  assert.equal(retry.reply.ok, false);
  assert.equal(srv.guard.snapshot().failsLastHour, 0);
  // a random wrong token still counts
  const wrong = await phone(srv.port, 'f'.repeat(64));
  assert.equal(wrong.reply.ok, false);
  assert.equal(srv.guard.snapshot().failsLastHour, 1);
  // the new token works
  const fresh = await phone(srv.port, config.token);
  assert.equal(fresh.reply.ok, true);
});

test('a preview can never point at the daemon, the metrics or the admin port', async () => {
  const { srv, home, config } = await boot(true);
  const p = await phone(srv.port, config.token);
  for (const port of [srv.port, srv.adminPort!, 7421]) {
    const id = 10 + port;
    const reply: any = await new Promise((resolve) => {
      p.ws.on('message', (d) => { const f = JSON.parse(String(d)); if (f.replyTo === id) resolve(f); });
      p.ws.send(JSON.stringify({ id, type: 'previewOpen', port }));
    });
    assert.equal(reply.ok, false, `port ${port}`);
    assert.match(reply.error.message, /belongs to rc/);
  }
  void home;
});

test('with the portal on, the tunnel address and the phone address are recorded', async () => {
  const { srv, home } = await boot(true);
  const port = srv.adminPort!;
  const session = await login(home, port);
  const t = await api(port, 'GET', '/api/tunnel', session);
  assert.equal(t.json.addresses[0].host, 'a-b.trycloudflare.com');
});
