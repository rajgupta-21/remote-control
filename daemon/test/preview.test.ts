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
