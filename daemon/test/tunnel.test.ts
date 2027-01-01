import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { PassThrough } from 'node:stream';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { tempHome, until } from './helpers.ts';
import { TunnelWatch, cloudflaredAsset, findCloudflared, parseQuickTunnelUrl, runTunnel, wsUrl } from '../src/tunnel.ts';

test('parses the quick tunnel URL from the cloudflared banner', () => {
  assert.equal(parseQuickTunnelUrl('2026-12-05T10:00:00Z INF |  https://calm-river-1832.trycloudflare.com  |'), 'https://calm-river-1832.trycloudflare.com');
  assert.equal(parseQuickTunnelUrl('INF Registered tunnel connection connIndex=0'), null);
});

test('release asset per OS and arch', () => {
  const base = 'https://github.com/cloudflare/cloudflared/releases/latest/download/';
  assert.deepEqual(cloudflaredAsset('mac', 'arm64'), { url: base + 'cloudflared-darwin-arm64.tgz', archive: 'tgz', exe: 'cloudflared' });
  assert.deepEqual(cloudflaredAsset('wsl', 'x64'), { url: base + 'cloudflared-linux-amd64', archive: null, exe: 'cloudflared' });
  assert.deepEqual(cloudflaredAsset('linux', 'arm64'), { url: base + 'cloudflared-linux-arm64', archive: null, exe: 'cloudflared' });
  assert.deepEqual(cloudflaredAsset('windows', 'x64'), { url: base + 'cloudflared-windows-amd64.exe', archive: null, exe: 'cloudflared.exe' });
  assert.throws(() => cloudflaredAsset('linux', 'ia32'));
});

test('findCloudflared prefers PATH, then ~/.remote-control/bin', () => {
  const home = tempHome();
  assert.equal(findCloudflared(home, () => '/usr/local/bin/cloudflared'), '/usr/local/bin/cloudflared');
  assert.equal(findCloudflared(home, () => null), null);
  mkdirSync(join(home, 'bin'));
  writeFileSync(join(home, 'bin', 'cloudflared'), '');
  assert.equal(findCloudflared(home, () => null), join(home, 'bin', 'cloudflared'));
});

test('runTunnel writes the URL to the state file once cloudflared prints it', async () => {
  const stateFile = join(tempHome(), 'tunnel.json');
  let child: any;
  const spawn = ((cmd: string, args: string[]) => {
    child = new EventEmitter();
    child.args = [cmd, ...args];
    child.pid = 4242;
    child.stdout = new PassThrough();
    child.stderr = new PassThrough();
    return child;
  }) as any;
  const done = runTunnel({ bin: '/x/cloudflared', port: 7420, metricsPort: 7421, stateFile, spawn });
  assert.deepEqual(child.args, ['/x/cloudflared', 'tunnel', '--protocol', 'http2', '--url', 'http://127.0.0.1:7420', '--no-autoupdate', '--metrics', '127.0.0.1:7421']);
  child.stderr.write('INF Requesting new quick Tunnel on trycloudflare.com...\n');
  child.stderr.write('INF |  https://a-b.trycloudflare.com  |\n');
  await until(() => existsSync(stateFile));
  const s = JSON.parse(readFileSync(stateFile, 'utf8'));
  assert.equal(s.url, 'https://a-b.trycloudflare.com');
  assert.equal(s.pid, 4242);
  child.emit('exit', 3);
  assert.equal(await done, 3);
});

test('runTunnel stops cloudflared after repeated "Tunnel not found" so the service starts a fresh tunnel', async () => {
  const stateFile = join(tempHome(), 'tunnel.json');
  let child: any;
  let killed = 0;
  const spawn = (() => {
    child = new EventEmitter();
    child.pid = 4243;
    child.stdout = new PassThrough();
    child.stderr = new PassThrough();
    child.kill = () => { killed += 1; child.emit('exit', null); };
    return child;
  }) as any;
  const done = runTunnel({ bin: '/x/cloudflared', port: 7420, metricsPort: 7421, stateFile, spawn });
  const gone = 'ERR Register tunnel error from server side error="Unauthorized: Tunnel not found" connIndex=0\n';
  child.stderr.write(gone);
  child.stderr.write(gone);
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(killed, 0, 'one or two replies may be transient');
  child.stderr.write(gone);
  assert.equal(await done, 1);
  assert.equal(killed, 1);
});

function fakeFetch(o: { metrics?: string | null; health?: string | null; ready?: boolean }) {
  return (async (url: string) => {
    if (url.includes('127.0.0.1:7421/ready')) {
      const ok = o.ready ?? true;
      return new Response(JSON.stringify({ status: ok ? 200 : 503, readyConnections: ok ? 4 : 0 }), { status: ok ? 200 : 503 });
    }
    if (url.includes('127.0.0.1:7421/quicktunnel')) {
      if (o.metrics == null) throw new Error('ECONNREFUSED');
      return new Response(JSON.stringify({ hostname: o.metrics }));
    }
    if (url.endsWith('/healthz')) {
      if (o.health == null) throw new Error('fail');
      return new Response(o.health, { status: o.health === 'ok' ? 200 : 530 });
    }
    throw new Error('unexpected ' + url);
  }) as typeof fetch;
}

test('reads the live URL from cloudflared metrics; a daemon restart sees the same URL', async () => {
  const stateFile = join(tempHome(), 'tunnel.json');
  const f = fakeFetch({ metrics: 'a-b.trycloudflare.com', health: 'ok' });
  const w1 = new TunnelWatch({ metricsPort: 7421, stateFile, fetchFn: f });
  assert.deepEqual(await w1.refresh(), { url: 'https://a-b.trycloudflare.com', healthy: true });
  const w2 = new TunnelWatch({ metricsPort: 7421, stateFile, fetchFn: f });
  assert.equal((await w2.refresh()).url, 'https://a-b.trycloudflare.com');
});

test('cloudflared down: no URL, even if an old state file is lying around', async () => {
  const stateFile = join(tempHome(), 'tunnel.json');
  writeFileSync(stateFile, JSON.stringify({ url: 'https://old-one.trycloudflare.com', pid: 999999, startedAt: 1 }));
  const w = new TunnelWatch({ metricsPort: 7421, stateFile, fetchFn: fakeFetch({ metrics: null }) });
  assert.deepEqual(await w.refresh(), { url: null, healthy: false });
});

test('a short outage never restarts cloudflared (that would change the address); ten minutes in a row does', async () => {
  const stateFile = join(tempHome(), 'tunnel.json');
  writeFileSync(stateFile, JSON.stringify({ url: 'https://a-b.trycloudflare.com', pid: 4242, startedAt: 1 }));
  const killed: number[] = [];
  const changes: any[] = [];
  let t = 1_000_000;
  const w = new TunnelWatch({ metricsPort: 7421, stateFile, fetchFn: fakeFetch({ metrics: 'a-b.trycloudflare.com', health: null }), kill: (p) => killed.push(p), onChange: (s) => changes.push(s), now: () => t });
  for (let i = 0; i < 9; i++) { await w.refresh(); t += 60_000; } // 0 to 8 minutes of failures
  assert.deepEqual(killed, [], 'eight minutes of failures is still within what cloudflared recovers from');
  await w.refresh(); // 9 minutes
  t += 60_000;
  assert.deepEqual(killed, []);
  await w.refresh(); // 10 minutes
  assert.deepEqual(killed, [4242]);
  assert.deepEqual(changes, [{ url: 'https://a-b.trycloudflare.com', healthy: false }]);
});

test('a healthy check, or cloudflared losing its edge, starts the ten minutes again', async () => {
  const stateFile = join(tempHome(), 'tunnel.json');
  writeFileSync(stateFile, JSON.stringify({ url: 'https://a-b.trycloudflare.com', pid: 4242, startedAt: 1 }));
  const killed: number[] = [];
  let t = 1_000_000;
  let mode: { health: string | null; ready: boolean } = { health: null, ready: true };
  const fetchFn = ((u: string, i?: any) => fakeFetch({ metrics: 'a-b.trycloudflare.com', ...mode })(u as any, i)) as typeof fetch;
  const w = new TunnelWatch({ metricsPort: 7421, stateFile, fetchFn, kill: (p) => killed.push(p), now: () => t });
  for (let i = 0; i < 8; i++) { await w.refresh(); t += 60_000; }
  mode = { health: 'ok', ready: true };
  await w.refresh(); t += 60_000; // recovered: the run is broken
  mode = { health: null, ready: true };
  for (let i = 0; i < 8; i++) { await w.refresh(); t += 60_000; }
  mode = { health: null, ready: false };
  await w.refresh(); t += 60_000; // cloudflared is redialling: also breaks the run
  mode = { health: null, ready: true };
  for (let i = 0; i < 9; i++) { await w.refresh(); t += 60_000; }
  assert.deepEqual(killed, [], 'no unbroken ten minutes happened');
});

test('computer offline (cloudflared has no edge connections): never restart, the URL is kept', async () => {
  const stateFile = join(tempHome(), 'tunnel.json');
  writeFileSync(stateFile, JSON.stringify({ url: 'https://a-b.trycloudflare.com', pid: 4242, startedAt: 1 }));
  const killed: number[] = [];
  const w = new TunnelWatch({ metricsPort: 7421, stateFile, fetchFn: fakeFetch({ metrics: 'a-b.trycloudflare.com', health: null, ready: false }), kill: (p) => killed.push(p) });
  for (let i = 0; i < 5; i++) await w.refresh();
  assert.deepEqual(killed, []);
});
