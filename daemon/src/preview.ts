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
    const rec: NetRecord = { id: String(++this.seq), method: req.method ?? 'GET', url: req.url ?? '/', status: 0, type: '', reqHeaders: flat(headers), resHeaders: {}, reqSize: 0, resSize: 0, truncated: false, start: Date.now(), ttfb: 0, end: 0 };
    const up = request({ host: '127.0.0.1', port: this.target, method: req.method, path: req.url, headers }, (ur) => {
      rec.ttfb = Date.now(); rec.status = ur.statusCode ?? 0;
      const rh = this.rewriteResponse(ur.headers);
      rec.resHeaders = flat(rh); rec.type = String(ur.headers['content-type'] ?? '').split(';')[0];
      const resTap = new Tap(TEXT.test(rec.type));
      res.writeHead(rec.status, rh);
      ur.on('data', (c: Buffer) => { resTap.push(c); res.write(c); });
      ur.on('end', () => {
        res.end();
        Object.assign(rec, { end: Date.now(), resSize: resTap.size, resBody: resTap.body(), reqBody: reqTap.body(), reqSize: reqTap.size, truncated: reqTap.truncated || resTap.truncated });
        this.record(rec);
      });
      ur.on('error', () => res.destroy());
    });
    up.on('error', (e) => {
      if (!res.headersSent) { res.writeHead(502, { 'content-type': 'text/plain' }); res.end(`The dev server on port ${this.target} isn't answering.`); }
      Object.assign(rec, { status: 502, end: Date.now(), error: e.message, reqBody: reqTap.body(), reqSize: reqTap.size });
      this.record(rec);
    });
    req.on('data', (c: Buffer) => { reqTap.push(c); up.write(c); });
    req.on('end', () => up.end());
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
      up.pipe(sock); sock.pipe(up);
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
      const rec: NetRecord = { ...orig, id: String(++this.seq), status: 0, resHeaders: {}, resBody: undefined, resSize: 0, start: Date.now(), ttfb: 0, end: 0, error: undefined };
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
