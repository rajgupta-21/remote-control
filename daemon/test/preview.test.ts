import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { createServer, request, type IncomingMessage } from 'node:http';
import WebSocket, { WebSocketServer } from 'ws';
import { PreviewProxy } from '../src/preview.ts';

const cleanups: (() => unknown)[] = [];
after(async () => { for (const c of cleanups) await c(); });

const seen: IncomingMessage[] = [];
async function target(): Promise<number> {
  const big = Buffer.alloc(2 * 1024 * 1024, 7);
  const srv = createServer((req, res) => {
    seen.push(req);
    if (req.url === '/redirect') { res.writeHead(302, { location: `http://localhost:${port}/login`, 'set-cookie': 'sid=1; Domain=localhost; Path=/; HttpOnly' }); return res.end(); }
    if (req.url === '/api') { let b = ''; req.on('data', (d) => (b += d)); req.on('end', () => { res.writeHead(201, { 'content-type': 'application/json' }); res.end(JSON.stringify({ got: b })); }); return; }
    if (req.url === '/big') { res.writeHead(200, { 'content-type': 'image/png' }); return res.end(big); }
    if (req.url === '/stream') { res.writeHead(200, { 'content-type': 'text/plain' }); res.write('first'); setTimeout(() => res.end('second'), 300); return; }
    res.writeHead(200, { 'content-type': 'text/html' }); res.end('<h1>hi</h1>');
  });
  const wss = new WebSocketServer({ server: srv });
  wss.on('connection', (ws) => ws.on('message', (m) => ws.send(`echo:${m}`)));
  await new Promise<void>((r) => srv.listen(0, '127.0.0.1', () => r()));
  const port = (srv.address() as any).port;
  cleanups.push(() => { wss.close(); srv.closeAllConnections(); srv.close(); });
  return port;
}

async function proxy() {
  const t = await target();
  const p = new PreviewProxy({ target: t });
  const port = await p.start();
  cleanups.push(() => p.stop());
  return { p, port, t };
}

function get(port: number, path: string, o: { cookie?: string; method?: string; body?: string; headers?: Record<string, string> } = {}): Promise<{ status: number; headers: any; body: Buffer; firstChunkAt?: number; t0: number }> {
  return new Promise((res, rej) => {
    const t0 = Date.now();
    const r = request({ host: '127.0.0.1', port, path, method: o.method ?? 'GET', headers: { ...(o.cookie ? { cookie: o.cookie } : {}), ...o.headers } }, (resp) => {
      const chunks: Buffer[] = []; let first: number | undefined;
      resp.on('data', (c) => { first ??= Date.now(); chunks.push(c); });
      resp.on('end', () => res({ status: resp.statusCode!, headers: resp.headers, body: Buffer.concat(chunks), firstChunkAt: first, t0 }));
    });
    r.on('error', rej);
    r.end(o.body);
  });
}

test('requests without the cookie get 403, HTTP and WebSocket', async () => {
  const { port } = await proxy();
  assert.equal((await get(port, '/')).status, 403);
  assert.equal((await get(port, '/_next/static/x.js', { cookie: 'rc_preview=wrong' })).status, 403);
  const ws = new WebSocket(`ws://127.0.0.1:${port}/_next/webpack-hmr`);
  const code = await new Promise<number>((r) => { ws.on('unexpected-response', (_q, resp) => r(resp.statusCode!)); ws.on('open', () => r(101)); ws.on('error', () => {}); });
  assert.equal(code, 403);
});

test('forwards with Host/Origin as localhost, strips our cookie, rewrites redirects and cookie domains', async () => {
  const { p, port, t } = await proxy();
  const r = await get(port, '/redirect', { cookie: `theme=dark; rc_preview=${p.cookie}`, headers: { origin: 'https://abc.trycloudflare.com' } });
  const up = seen.at(-1)!;
  assert.equal(up.headers.host, `localhost:${t}`);
  assert.equal(up.headers.origin, `http://localhost:${t}`);
  assert.equal(up.headers.cookie, 'theme=dark');
  assert.equal(r.status, 302);
  assert.equal(r.headers.location, '/login');
  assert.deepEqual(r.headers['set-cookie'], ['sid=1; Path=/; HttpOnly']);
});

test('captures text bodies, streams binary untouched with size only', async () => {
  const { p, port } = await proxy();
  const nets: any[] = [];
  p.on('net', (n) => nets.push(n));
  const c = `rc_preview=${p.cookie}`;
  const a = await get(port, '/api', { cookie: c, method: 'POST', body: '{"q":1}', headers: { 'content-type': 'application/json' } });
  assert.equal(a.status, 201);
  const b = await get(port, '/big', { cookie: c });
  assert.equal(b.body.length, 2 * 1024 * 1024);
  const [ra, rb] = p.records();
  assert.equal(ra.method, 'POST'); assert.equal(ra.reqBody, '{"q":1}'); assert.equal(ra.resBody, '{"got":"{\\"q\\":1}"}'); assert.equal(ra.status, 201);
  assert.equal(rb.resBody, undefined); assert.equal(rb.resSize, 2 * 1024 * 1024);
  assert.deepEqual(nets.map((n) => [n.method, n.url, n.status]), [['POST', '/api', 201], ['GET', '/big', 200]]);
});

test('streams chunked responses without buffering', async () => {
  const { p, port } = await proxy();
  const r = await get(port, '/stream', { cookie: `rc_preview=${p.cookie}` });
  assert.equal(r.body.toString(), 'firstsecond');
  assert.ok(r.firstChunkAt! - r.t0 < 250, 'first chunk should arrive before the second is written');
});

test('WebSocket upgrades are proxied (HMR)', async () => {
  const { p, port } = await proxy();
  const ws = new WebSocket(`ws://127.0.0.1:${port}/_next/webpack-hmr`, { headers: { cookie: `rc_preview=${p.cookie}` } });
  await new Promise((r) => ws.on('open', r));
  ws.send('ping');
  const m = await new Promise<string>((r) => ws.on('message', (d) => r(String(d))));
  assert.equal(m, 'echo:ping');
  ws.close();
});

test('replay re-sends a captured request as a new entry; rotate invalidates the old cookie', async () => {
  const { p, port } = await proxy();
  const old = p.cookie;
  await get(port, '/api', { cookie: `rc_preview=${old}`, method: 'POST', body: 'x' });
  const first = p.records()[0];
  const again = await p.replay(first.id);
  assert.notEqual(again.id, first.id); assert.equal(again.status, 201); assert.equal(again.reqBody, 'x');
  p.rotate();
  assert.equal((await get(port, '/', { cookie: `rc_preview=${old}` })).status, 403);
});

import { PreviewManager } from '../src/preview.ts';

test('manager: one proxy + tunnel per port, cookie rotates on reopen, stops when the port goes away', async () => {
  const t = await target();
  let tunnels = 0; const stopped: number[] = [];
  let listening = true;
  const m = new PreviewManager({ tunnel: async (p) => { tunnels++; return { url: `https://t${tunnels}.trycloudflare.com`, stop: () => stopped.push(p) }; }, isListening: async () => listening });
  cleanups.push(() => m.stopAll());
  const a = await m.open(t);
  const b = await m.open(t);
  assert.equal(tunnels, 1); assert.equal(a.url, b.url); assert.equal(a.previewId, b.previewId); assert.notEqual(a.cookie, b.cookie);
  listening = false;
  await m.check();
  assert.equal(stopped.length, 1);
  listening = true;
  const c = await m.open(t);
  assert.equal(tunnels, 2); assert.equal(c.url, 'https://t2.trycloudflare.com');
});

test('manager: nothing listening → bad request; tunnel failure → readable error and no leftover proxy', async () => {
  const m = new PreviewManager({ tunnel: async () => { throw new Error('cloudflared not found'); }, isListening: async (p) => p !== 1 });
  await assert.rejects(m.open(1), (e: any) => e.name === 'BadRequest');
  await assert.rejects(m.open(4321), /couldn't open the preview tunnel: cloudflared not found/);
  assert.equal(m.list().length, 0);
});

import { connect as tcp } from 'node:net';

test('fix: request ids are unique across proxies (a restarted dev server starts a new proxy)', async () => {
  const t = await target();
  const a = new PreviewProxy({ target: t }); const b = new PreviewProxy({ target: t });
  const pa = await a.start(); const pb = await b.start();
  cleanups.push(() => a.stop(), () => b.stop());
  await get(pa, '/', { cookie: `rc_preview=${a.cookie}` }); await get(pb, '/', { cookie: `rc_preview=${b.cookie}` });
  assert.notEqual(a.records()[0].id, b.records()[0].id);
});

test('fix: an upgrade the dev server refuses closes the connection (no unchecked tunnel)', async () => {
  const hits: string[] = [];
  const plain = createServer((req, res) => { hits.push(req.url!); res.writeHead(404, { connection: 'keep-alive' }); res.end('no'); });
  await new Promise<void>((r) => plain.listen(0, '127.0.0.1', () => r()));
  cleanups.push(() => { plain.closeAllConnections(); plain.close(); });
  const p = new PreviewProxy({ target: (plain.address() as any).port });
  const port = await p.start(); cleanups.push(() => p.stop());
  const s = tcp(port, '127.0.0.1');
  await new Promise((r) => s.on('connect', r));
  s.write(`GET /ws HTTP/1.1\r\nHost: x\r\nConnection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nCookie: rc_preview=${p.cookie}\r\n\r\n`);
  let got = '';
  s.on('data', (d) => (got += d));
  await new Promise((r) => setTimeout(r, 300));
  if (!s.destroyed) s.write('GET /secret HTTP/1.1\r\nHost: x\r\n\r\n');
  await new Promise((r) => setTimeout(r, 300));
  s.destroy();
  assert.match(got, /404/);
  assert.ok(!hits.includes('/secret'), 'a request without the cookie reached the dev server');
});

test('fix: a slow client applies backpressure instead of buffering the whole body', async () => {
  let sent = 0;
  // other test files' daemons probe local node ports with HEAD (dev-server detection): count only our GET
  const big = createServer((req, res) => {
    if (req.method !== 'GET') { res.writeHead(200); return res.end(); }
    res.writeHead(200, { 'content-type': 'application/octet-stream' });
    const chunk = Buffer.alloc(64 * 1024);
    const pump = () => { while (sent < 200 * 1024 * 1024) { sent += chunk.length; if (!res.write(chunk)) return void res.once('drain', pump); } res.end(); };
    pump();
  });
  await new Promise<void>((r) => big.listen(0, '127.0.0.1', () => r()));
  cleanups.push(() => { big.closeAllConnections(); big.close(); });
  const p = new PreviewProxy({ target: (big.address() as any).port });
  const port = await p.start(); cleanups.push(() => p.stop());
  const r = request({ host: '127.0.0.1', port, path: '/', headers: { cookie: `rc_preview=${p.cookie}` } }, (resp) => resp.pause());
  r.end();
  await new Promise((res) => setTimeout(res, 1500));
  r.destroy();
  assert.ok(sent < 40 * 1024 * 1024, `upstream pushed ${sent >> 20} MB into the proxy`);
});

test('fix: a client that goes away releases the upstream request and records it', async () => {
  let upstreamClosed = false;
  const sse = createServer((req, res) => { res.writeHead(200, { 'content-type': 'text/event-stream' }); res.write('data: 1\n\n'); req.on('close', () => { upstreamClosed = true; }); });
  await new Promise<void>((r) => sse.listen(0, '127.0.0.1', () => r()));
  cleanups.push(() => { sse.closeAllConnections(); sse.close(); });
  const p = new PreviewProxy({ target: (sse.address() as any).port });
  const port = await p.start(); cleanups.push(() => p.stop());
  const r = request({ host: '127.0.0.1', port, path: '/events', headers: { cookie: `rc_preview=${p.cookie}` } }, (resp) => resp.once('data', () => r.destroy()));
  r.on('error', () => {});
  r.end();
  await new Promise((res) => setTimeout(res, 500));
  assert.equal(upstreamClosed, true);
  assert.equal(p.records()[0]?.error, 'client closed');
});

test('fix: upstream gets no accept-encoding (readable capture) and no x-forwarded-host', async () => {
  const { p, port } = await proxy();
  await get(port, '/', { cookie: `rc_preview=${p.cookie}`, headers: { 'accept-encoding': 'gzip, br', 'x-forwarded-host': 'abc.trycloudflare.com' } });
  const up = seen.at(-1)!;
  assert.equal(up.headers['accept-encoding'], undefined);
  assert.equal(up.headers['x-forwarded-host'], undefined);
});

test('waitForDns waits until the tunnel host resolves, and gives up after the timeout', async () => {
  const { waitForDns } = await import('../src/preview.ts');
  let n = 0;
  assert.equal(await waitForDns('a.trycloudflare.com', async () => { if (++n < 3) throw new Error('ENOTFOUND'); }, 2_000, 10), true);
  assert.equal(n, 3);
  assert.equal(await waitForDns('b.trycloudflare.com', async () => { throw new Error('ENOTFOUND'); }, 50, 10), false);
});

test('cloudflaredTunnel: onExit reports a tunnel that stopped by itself, not one stopped with stop()', async () => {
  const { cloudflaredTunnel } = await import('../src/preview.ts');
  const { EventEmitter } = await import('node:events');
  const { PassThrough } = await import('node:stream');
  const fake = () => {
    const child: any = new EventEmitter();
    child.stdout = new PassThrough(); child.stderr = new PassThrough();
    child.kill = () => { setImmediate(() => child.emit('exit', null)); return true; };
    setImmediate(() => child.stderr.write('INF |  https://brave-fox-one.trycloudflare.com  |\n'));
    return child;
  };
  let child: any;
  const t = await cloudflaredTunnel('/bin/cf', 2_000, ((..._a: any[]) => (child = fake())) as any)(1234);
  assert.equal(t.url, 'https://brave-fox-one.trycloudflare.com');
  const codes: any[] = [];
  t.onExit!((c) => codes.push(c));
  child.emit('exit', 1);
  assert.deepEqual(codes, [1]);
  t.onExit!((c) => (codes as unknown[]).push(c)); // registered after the exit: told at once
  assert.deepEqual(codes, [1, 1]);

  const t2 = await cloudflaredTunnel('/bin/cf', 2_000, ((..._a: any[]) => (child = fake())) as any)(1235);
  const codes2: (number | null)[] = [];
  t2.onExit!((c) => codes2.push(c));
  t2.stop();
  await new Promise((r) => setTimeout(r, 20));
  assert.deepEqual(codes2, []);
});
