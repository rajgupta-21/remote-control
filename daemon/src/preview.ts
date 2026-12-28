// Preview: a cookie-gated reverse proxy in front of a dev server on this machine, recording network traffic.
import { EventEmitter } from 'node:events';
import { createServer, request, type IncomingHttpHeaders, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import { connect, type Socket } from 'node:net';
import { randomBytes, timingSafeEqual } from 'node:crypto';

export const PREVIEW_COOKIE = 'rc_preview';
const BODY_CAP = 64 * 1024;
const RING = 500;
const TEXT = /^(text\/|application\/(json|javascript|xml|x-www-form-urlencoded|graphql|ld\+json)|[^;]*\+json)/i;

export type NetRecord = {
  id: string; method: string; url: string; status: number; type: string;
  reqHeaders: Record<string, string | string[]>; resHeaders: Record<string, string | string[]>;
  reqBody?: string; resBody?: string; reqSize: number; resSize: number; truncated: boolean;
  start: number; ttfb: number; end: number; error?: string;
};
export type NetSummary = { id: string; method: string; url: string; status: number; type: string; size: number; ms: number; error?: string };

export const summarize = (r: NetRecord): NetSummary => ({ id: r.id, method: r.method, url: r.url, status: r.status, type: r.type, size: r.resSize, ms: r.end - r.start, ...(r.error ? { error: r.error } : {}) });

function cookieOk(header: string | undefined, want: string): boolean {
  const v = (header ?? '').split(/;\s*/).find((c) => c.startsWith(PREVIEW_COOKIE + '='))?.slice(PREVIEW_COOKIE.length + 1) ?? '';
  const a = Buffer.from(v), b = Buffer.from(want);
  return a.length === b.length && timingSafeEqual(a, b);
}

function stripOurCookie(header: string | undefined): string | undefined {
  const rest = (header ?? '').split(/;\s*/).filter((c) => c && !c.startsWith(PREVIEW_COOKIE + '=')).join('; ');
  return rest || undefined;
}

const flat = (h: IncomingHttpHeaders) => Object.fromEntries(Object.entries(h).filter(([, v]) => v !== undefined)) as Record<string, string | string[]>;

/** Captures up to BODY_CAP bytes of a text body. */
class Tap {
  private chunks: Buffer[] = [];
  size = 0;
  truncated = false;
  private readonly text: boolean;
  constructor(text: boolean) { this.text = text; }
  push(c: Buffer) {
    this.size += c.length;
    if (!this.text) return;
    const room = BODY_CAP - (this.size - c.length);
    if (room <= 0) { this.truncated = true; return; }
    if (c.length > room) { this.chunks.push(c.subarray(0, room)); this.truncated = true; } else this.chunks.push(c);
  }
  body(): string | undefined { return this.text && this.size > 0 ? Buffer.concat(this.chunks).toString('utf8') : undefined; }
}

export class PreviewProxy extends EventEmitter {
  readonly target: number;
  cookie = randomBytes(32).toString('hex');
  private server?: Server;
  private ring: NetRecord[] = [];
  private seq = 0;
  /** Distinguishes this proxy's request ids from an earlier one for the same port. */
  private readonly nonce = randomBytes(3).toString('hex');
  private sockets = new Set<Socket>();

  constructor(o: { target: number }) {
    super();
    this.target = o.target;
  }

  rotate(): string { this.cookie = randomBytes(32).toString('hex'); return this.cookie; }
  records(): NetRecord[] { return [...this.ring]; }
  get(id: string): NetRecord | undefined { return this.ring.find((r) => r.id === id); }

  start(): Promise<number> {
    const srv = createServer((req, res) => this.handle(req, res));
    srv.on('upgrade', (req, sock: Socket, head) => this.upgrade(req, sock, head));
    srv.on('connection', (s) => { this.sockets.add(s); s.on('close', () => this.sockets.delete(s)); });
    this.server = srv;
    return new Promise((r) => srv.listen(0, '127.0.0.1', () => r((srv.address() as any).port)));
  }

  stop(): Promise<void> {
    this.sockets.forEach((s) => s.destroy());
    return new Promise((r) => (this.server ? this.server.close(() => r()) : r()));
  }

  private upstreamHeaders(h: IncomingHttpHeaders): IncomingHttpHeaders {
    const out: IncomingHttpHeaders = { ...h, host: `localhost:${this.target}` };
    if (h.origin) out.origin = `http://localhost:${this.target}`;
    const c = stripOurCookie(h.cookie);
    if (c) out.cookie = c; else delete out.cookie;
    // plain bodies so captures are readable (Cloudflare compresses toward the phone anyway);
    // no forwarded host, so frameworks comparing it with Origin (Next.js Server Actions) see localhost on both
    delete out['accept-encoding'];
    delete out['x-forwarded-host'];
    return out;
  }

  private rewriteResponse(h: IncomingHttpHeaders): IncomingHttpHeaders {
    const out = { ...h };
    const loc = out.location;
    if (typeof loc === 'string') out.location = loc.replace(new RegExp(`^https?://(localhost|127\\.0\\.0\\.1):${this.target}(?=/|$)`), '') || '/';
    if (out['set-cookie']) out['set-cookie'] = out['set-cookie'].map((c) => c.replace(/;\s*Domain=(localhost|127\.0\.0\.1)/i, ''));
    return out;
  }

  private record(r: NetRecord) {
    this.ring.push(r);
    if (this.ring.length > RING) this.ring.shift();
    this.emit('net', summarize(r));
  }

  private handle(req: IncomingMessage, res: ServerResponse) {
    if (!cookieOk(req.headers.cookie, this.cookie)) { res.writeHead(403, { 'content-type': 'text/plain' }); res.end('Open this preview from the Remote Control app.'); return; }
    const headers = this.upstreamHeaders(req.headers);
    const reqTap = new Tap(TEXT.test(String(req.headers['content-type'] ?? 'text/plain')));
    const rec: NetRecord = { id: `${this.nonce}-${++this.seq}`, method: req.method ?? 'GET', url: req.url ?? '/', status: 0, type: '', reqHeaders: flat(headers), resHeaders: {}, reqSize: 0, resSize: 0, truncated: false, start: Date.now(), ttfb: 0, end: 0 };
    let recorded = false;
    const finish = (extra: Partial<NetRecord>) => {
      if (recorded) return;
      recorded = true;
      Object.assign(rec, { end: Date.now(), reqBody: reqTap.body(), reqSize: reqTap.size }, extra);
      this.record(rec);
    };
    let resTap: Tap | undefined;
    const up = request({ host: '127.0.0.1', port: this.target, method: req.method, path: req.url, headers }, (ur) => {
      rec.ttfb = Date.now(); rec.status = ur.statusCode ?? 0;
      const rh = this.rewriteResponse(ur.headers);
      rec.resHeaders = flat(rh); rec.type = String(ur.headers['content-type'] ?? '').split(';')[0];
      const tap = new Tap(TEXT.test(rec.type));
      resTap = tap;
      res.writeHead(rec.status, rh);
      ur.on('data', (c: Buffer) => tap.push(c));
      ur.pipe(res); // pipe = backpressure: a slow phone slows the dev server instead of filling our memory
      ur.on('end', () => finish({ resSize: tap.size, resBody: tap.body(), truncated: reqTap.truncated || tap.truncated }));
      ur.on('error', () => res.destroy());
    });
    up.on('error', (e) => {
      if (!res.headersSent) { res.writeHead(502, { 'content-type': 'text/plain' }); res.end(`The dev server on port ${this.target} isn't answering.`); }
      finish({ status: rec.status || 502, error: e.message });
    });
    // the phone went away (left the page, SSE/long-poll closed): release the dev server's side too
    res.on('close', () => {
      if (res.writableFinished) return;
      up.destroy();
      finish({ error: 'client closed', resSize: resTap?.size ?? 0, resBody: resTap?.body() });
    });
    req.on('data', (c: Buffer) => reqTap.push(c));
    req.pipe(up);
  }

  private upgrade(req: IncomingMessage, sock: Socket, head: Buffer) {
    if (!cookieOk(req.headers.cookie, this.cookie)) { sock.end('HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n'); return; }
    const h = this.upstreamHeaders(req.headers);
    const up = connect(this.target, '127.0.0.1', () => {
      const lines = [`${req.method} ${req.url} HTTP/1.1`];
      for (let i = 0; i < req.rawHeaders.length; i += 2) {
        const k = req.rawHeaders[i].toLowerCase();
        if (k === 'host' || k === 'origin' || k === 'cookie') continue;
        lines.push(`${req.rawHeaders[i]}: ${req.rawHeaders[i + 1]}`);
      }
      lines.push(`Host: ${h.host}`);
      if (h.origin) lines.push(`Origin: ${h.origin}`);
      if (h.cookie) lines.push(`Cookie: ${h.cookie}`);
      up.write(lines.join('\r\n') + '\r\n\r\n');
      if (head.length) up.write(head);
      // Only a 101 becomes a raw two-way pipe; anything else is passed back and the connection closed,
      // so later requests on this socket can't skip the cookie check.
      let buf = Buffer.alloc(0);
      const onHead = (c: Buffer) => {
        buf = Buffer.concat([buf, c]);
        if (buf.indexOf('\r\n\r\n') < 0 && buf.length < 16 * 1024) return;
        up.off('data', onHead);
        if (/^HTTP\/1\.[01] 101 /.test(buf.toString('latin1', 0, 16))) { sock.write(buf); up.pipe(sock); sock.pipe(up); }
        else { sock.end(buf); up.destroy(); }
      };
      up.on('data', onHead);
    });
    this.sockets.add(up);
    up.on('close', () => { this.sockets.delete(up); sock.destroy(); });
    up.on('error', () => sock.destroy());
    sock.on('error', () => up.destroy());
    sock.on('close', () => up.destroy());
  }

  /** Re-send a captured request to the dev server and record the result as a new entry. */
  replay(id: string): Promise<NetRecord> {
    const orig = this.get(id);
    if (!orig) return Promise.reject(new Error('that request is no longer in the list'));
    return new Promise((resolve) => {
      const rec: NetRecord = { ...orig, id: `${this.nonce}-${++this.seq}`, status: 0, resHeaders: {}, resBody: undefined, resSize: 0, start: Date.now(), ttfb: 0, end: 0, error: undefined };
      const headers = { ...orig.reqHeaders };
      delete headers['content-length'];
      const r = request({ host: '127.0.0.1', port: this.target, method: orig.method, path: orig.url, headers: { ...headers, ...(orig.reqBody !== undefined ? { 'content-length': String(Buffer.byteLength(orig.reqBody)) } : {}) } }, (ur) => {
        rec.ttfb = Date.now(); rec.status = ur.statusCode ?? 0; rec.resHeaders = flat(ur.headers); rec.type = String(ur.headers['content-type'] ?? '').split(';')[0];
        const tap = new Tap(TEXT.test(rec.type));
        ur.on('data', (c: Buffer) => tap.push(c));
        ur.on('end', () => { Object.assign(rec, { end: Date.now(), resSize: tap.size, resBody: tap.body(), truncated: tap.truncated }); this.record(rec); resolve(rec); });
      });
      r.on('error', (e) => { Object.assign(rec, { status: 502, end: Date.now(), error: e.message }); this.record(rec); resolve(rec); });
      r.end(orig.reqBody);
    });
  }
}

// ---- previews per dev port ----
import { spawn as nodeSpawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { Resolver } from 'node:dns/promises';
import { BadRequest, NotFound } from './errors.ts';
import { parseQuickTunnelUrl } from './tunnel.ts';

/** [onExit] (cloudflared tunnels) reports a tunnel that stopped by itself after it was handed out, not one stopped with [stop]. */
export type PreviewTunnel = { url: string; stop(): void; onExit?(cb: (code: number | null) => void): void };
export type PreviewInfo = { previewId: string; port: number; url: string; cookie: string };
type Entry = { port: number; proxy: PreviewProxy; tunnel: PreviewTunnel };

/** `cloudflared tunnel --url` for a preview proxy; resolves with the public URL, fails after [timeoutMs]. */
export function cloudflaredTunnel(bin: string | null, timeoutMs = 30_000, spawn = nodeSpawn) {
  return (port: number): Promise<PreviewTunnel> => new Promise((resolve, reject) => {
    if (!bin) return reject(new Error('cloudflared is not installed — run rc install'));
    const child = spawn(bin, ['tunnel', '--url', `http://127.0.0.1:${port}`, '--no-autoupdate'], { stdio: ['ignore', 'pipe', 'pipe'] });
    let stopped = false, exited = false, exitCode: number | null = null;
    const exitCbs: ((code: number | null) => void)[] = [];
    const stop = () => { stopped = true; try { child.kill('SIGTERM'); } catch { /* gone */ } };
    const onExit = (cb: (code: number | null) => void) => { if (exited) { if (!stopped) cb(exitCode); } else exitCbs.push(cb); };
    const timer = setTimeout(() => { stop(); reject(new Error(`no tunnel address after ${timeoutMs / 1000} s`)); }, timeoutMs);
    for (const s of [child.stdout, child.stderr]) if (s) createInterface({ input: s }).on('line', (l) => {
      const url = parseQuickTunnelUrl(l);
      if (url) { clearTimeout(timer); resolve({ url, stop, onExit }); }
    });
    child.on('error', (e) => { clearTimeout(timer); reject(e); });
    child.on('exit', (c) => {
      clearTimeout(timer); exited = true; exitCode = c;
      reject(new Error(`cloudflared exited (${c})`)); // no-op once the address was handed out
      if (!stopped) for (const cb of exitCbs.splice(0)) cb(c);
    });
  });
}

/** Poll until [host] resolves (a new quick tunnel takes a few seconds to reach DNS), so the phone's first lookup
 * succeeds instead of caching "not found". Returns false after [timeoutMs]. */
export async function waitForDns(host: string, resolve: (host: string) => Promise<unknown>, timeoutMs = 20_000, intervalMs = 1_000): Promise<boolean> {
  const end = Date.now() + timeoutMs;
  for (;;) {
    try { await resolve(host); return true; } catch { /* not yet */ }
    if (Date.now() + intervalMs > end) return false;
    await new Promise((r) => setTimeout(r, intervalMs));
  }
}

/** Looks a host up on public resolvers, not the laptop's (which may cache the miss). */
export function publicResolve(): (host: string) => Promise<unknown> {
  const r = new Resolver({ timeout: 2_000, tries: 1 });
  r.setServers(['1.1.1.1', '8.8.8.8']);
  return (host) => r.resolve4(host);
}

export class PreviewManager extends EventEmitter {
  private readonly byPort = new Map<number, Entry>();
  private readonly opening = new Map<number, Promise<Entry>>();
  private readonly o: { tunnel: (proxyPort: number) => Promise<PreviewTunnel>; isListening: (port: number) => Promise<boolean>; denied?: () => number[] };

  /** [denied]: ports a preview may never point at (the daemon itself, cloudflared's metrics, the admin portal). */
  constructor(o: { tunnel: (proxyPort: number) => Promise<PreviewTunnel>; isListening: (port: number) => Promise<boolean>; denied?: () => number[] }) {
    super();
    this.o = o;
  }

  private id(port: number) { return `p${port}`; }
  list(): PreviewInfo[] { return [...this.byPort.values()].map((e) => ({ previewId: this.id(e.port), port: e.port, url: e.tunnel.url, cookie: e.proxy.cookie })); }

  async open(port: number): Promise<PreviewInfo> {
    if (this.o.denied?.().includes(port)) throw new BadRequest(`port ${port} belongs to rc and cannot be previewed`);
    if (!Number.isInteger(port) || port <= 0 || port > 65535 || !(await this.o.isListening(port))) throw new BadRequest(`nothing is listening on port ${port}`);
    let e = this.byPort.get(port);
    if (e) e.proxy.rotate();
    else {
      let p = this.opening.get(port);
      if (!p) { p = this.start(port).finally(() => this.opening.delete(port)); this.opening.set(port, p); }
      e = await p;
    }
    return { previewId: this.id(port), port, url: e.tunnel.url, cookie: e.proxy.cookie };
  }

  private async start(port: number): Promise<Entry> {
    const proxy = new PreviewProxy({ target: port });
    const pp = await proxy.start();
    let tunnel: PreviewTunnel;
    try { tunnel = await this.o.tunnel(pp); } catch (err: any) { await proxy.stop(); throw new Error(`couldn't open the preview tunnel: ${err?.message ?? err}`); }
    proxy.on('net', (s: NetSummary) => this.emit('net', this.id(port), s));
    const e = { port, proxy, tunnel };
    this.byPort.set(port, e);
    return e;
  }

  private must(previewId: string): Entry {
    const e = [...this.byPort.values()].find((x) => this.id(x.port) === previewId);
    if (!e) throw new NotFound('that preview is closed');
    return e;
  }

  /** The viewer left; the preview keeps running so its address (and logins) stay stable. */
  close(previewId: string): void { this.must(previewId); }
  netDetail(previewId: string, requestId: string): NetRecord {
    const r = this.must(previewId).proxy.get(requestId);
    if (!r) throw new NotFound('that request is no longer in the list');
    return r;
  }
  replay(previewId: string, requestId: string): Promise<NetRecord> { return this.must(previewId).proxy.replay(requestId); }

  /** Stop previews whose dev server is gone. */
  async check(): Promise<void> {
    for (const e of [...this.byPort.values()]) if (!(await this.o.isListening(e.port))) await this.stopEntry(e);
  }

  private async stopEntry(e: Entry) { this.byPort.delete(e.port); e.tunnel.stop(); await e.proxy.stop(); this.emit('closed', this.id(e.port)); }
  async stopAll(): Promise<void> { for (const e of [...this.byPort.values()]) await this.stopEntry(e); }
}

/** Is anything accepting TCP connections on 127.0.0.1:[port]? */
export function tcpListening(port: number): Promise<boolean> {
  return new Promise((res) => {
    const s = connect(port, '127.0.0.1');
    const done = (v: boolean) => { s.destroy(); res(v); };
    s.setTimeout(500, () => done(false));
    s.on('connect', () => done(true));
    s.on('error', () => done(false));
  });
}
