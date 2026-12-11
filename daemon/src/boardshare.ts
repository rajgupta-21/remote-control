// Client links for boards. Each link gets its own HTTP/WebSocket server on its own port and its own
// tunnel, never the control server: a leaked link reaches one board, nothing else. Roles are checked here,
// on the server, for every request. Links live in memory and stop on expiry, revoke or rc restart.
import { createHash, randomBytes, scryptSync, timingSafeEqual } from 'node:crypto';
import { EventEmitter } from 'node:events';
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import { WebSocketServer, WebSocket } from 'ws';

import { AuthGuard, clientIp } from './authguard.ts';
import { Boards, type Op } from './boards.ts';
import { readVersion } from './artifacts.ts';
import { vendorTailwind } from './vendor.ts';
import { BadRequest, RcError } from './errors.ts';
import { clip } from './text.ts';
import {
  BOARD_NAME_MAX, LOCALHOST, SHARE_COMMENTS_PER_MIN, SHARE_DEFAULT_HOURS, SHARE_MAX_HOURS, SHARE_MAX_PAYLOAD, SHARE_MAX_VISITORS,
  SHARE_CURSOR_MIN_MS, SHARE_TIMER_MAX_MS, HELLO_TIMEOUT_MS, WS_PING_MS,
} from './constants/index.ts';

export type ShareRole = 'viewer' | 'commenter' | 'editor';
export type ShareInfo = {
  shareId: string; boardId: string; role: ShareRole; expiresAt: string; passcode: boolean; suggest: boolean;
  /** dead: the link's tunnel stopped after it was handed out, so the URL no longer works (see [error]). */
  status: 'active' | 'dead'; error?: string;
  visitors: { name: string; since: string }[]; recent: { name: string; at: string }[];
};
/**
 * A public address for a local port. [ready] false: the address was not yet on public DNS when we stopped waiting (it
 * usually works within a minute). [onExit] reports a tunnel that stopped by itself later.
 */
export type ShareTunnel = { url: string; stop: () => void; ready?: boolean; onExit?: (cb: (code: number | null) => void) => void };
export type ShareCreated = { shareId: string; url: string; expiresAt: string; token: string; ready: boolean };
type Visitor = { ws: WebSocket; name: string; since: string; color: string; sent: number[]; lastCursor: number };
type Share = {
  shareId: string; cwd: string; boardId: string; role: ShareRole; suggest: boolean; expiresAt: number;
  tokenHash: Buffer; assetKey: string; pass?: { salt: Buffer; hash: Buffer }; server: Server; wss: WebSocketServer; stopTunnel: () => void;
  visitors: Set<Visitor>; recent: { name: string; at: string }[]; timer: NodeJS.Timeout; dead?: string;
};

/** Which visitor requests each role may make. */
export const ROLE_ALLOWS: Record<ShareRole, Set<string>> = {
  viewer: new Set(['boardGet', 'cursor']),
  commenter: new Set(['boardGet', 'cursor', 'commentAdd', 'commentReply', 'frameDecision']),
  editor: new Set(['boardGet', 'cursor', 'commentAdd', 'commentReply', 'frameDecision', 'boardApply']),
};

export const PAGE_CSP = "default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; frame-src 'self'; base-uri 'none'; form-action 'none'";
/** Design files run sandboxed: their own scripts (Tailwind) work, but they cannot reach the board page or the network. */
const ASSET_CSP = "sandbox allow-scripts; default-src 'self' 'unsafe-inline' data: blob:; connect-src 'none'";
const COLORS = ['#e8590c', '#1971c2', '#2f9e44', '#9c36b5', '#c2255c', '#0c8599', '#f08c00', '#5f3dc4'];
const TYPES: Record<string, string> = { html: 'text/html; charset=utf-8', css: 'text/css', js: 'text/javascript', json: 'application/json', svg: 'image/svg+xml', png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', webp: 'image/webp', gif: 'image/gif', woff2: 'font/woff2' };

const sha = (s: string) => createHash('sha256').update(s).digest();

export class BoardShares extends EventEmitter {
  private readonly shares = new Map<string, Share>();
  private readonly guard = new AuthGuard();
  /** Links being made, by what was asked: the same request twice at once (a double tap) shares one tunnel. */
  private readonly creating = new Map<string, Promise<ShareCreated>>();
  private readonly tunnel: (port: number) => Promise<ShareTunnel>;
  private readonly page: () => string;
  private readonly tailwind: () => Promise<string | null>;

  constructor(o: { tunnel: (port: number) => Promise<ShareTunnel>; page: () => string; tailwind?: () => Promise<string | null> }) {
    super();
    this.tunnel = o.tunnel;
    this.page = o.page;
    this.tailwind = o.tailwind ?? (async () => null);
  }

  create(o: { cwd: string; boardId: string; role: unknown; hours?: unknown; passcode?: unknown; suggest?: unknown }): Promise<ShareCreated> {
    const pass = o.passcode === undefined || o.passcode === null || o.passcode === '' ? '' : sha(String(o.passcode)).toString('hex');
    const key = JSON.stringify([o.cwd, o.boardId, String(o.role), Number(o.hours) || SHARE_DEFAULT_HOURS, pass, o.suggest !== false]);
    const busy = this.creating.get(key);
    if (busy) return busy;
    const p = this.open(o).finally(() => this.creating.delete(key));
    this.creating.set(key, p);
    return p;
  }

  private async open(o: { cwd: string; boardId: string; role: unknown; hours?: unknown; passcode?: unknown; suggest?: unknown }): Promise<ShareCreated> {
    const role = (['viewer', 'commenter', 'editor'].includes(o.role as string) ? o.role : null) as ShareRole | null;
    if (!role) throw new BadRequest('role must be viewer, commenter or editor');
    new Boards(o.cwd).get(o.boardId); // exists
    const hours = Math.min(Math.max(Number(o.hours) || SHARE_DEFAULT_HOURS, 1), SHARE_MAX_HOURS);
    let pass: Share['pass'];
    if (o.passcode !== undefined && o.passcode !== null && o.passcode !== '') {
      const p = String(o.passcode);
      if (p.length < 4 || p.length > 32) throw new BadRequest('the passcode must be 4 to 32 characters');
      const salt = randomBytes(16);
      pass = { salt, hash: scryptSync(p, salt, 32) };
    }
    const token = randomBytes(32).toString('hex');
    const shareId = randomBytes(6).toString('hex');
    const server = createServer((req, res) => { this.http(share, req, res).catch(() => { if (!res.headersSent) res.writeHead(500); res.end(); }); });
    const wss = new WebSocketServer({ noServer: true, maxPayload: SHARE_MAX_PAYLOAD });
    const share: Share = {
      shareId, cwd: o.cwd, boardId: o.boardId, role, suggest: role === 'editor' && o.suggest !== false, expiresAt: Date.now() + hours * 3_600_000,
      tokenHash: sha(token), assetKey: randomBytes(16).toString('hex'), pass, server, wss, stopTunnel: () => {}, visitors: new Set(), recent: [], timer: undefined as unknown as NodeJS.Timeout,
    };
    this.arm(share);
    server.on('upgrade', (req, socket, head) => {
      const ip = clientIp(req);
      if (this.guard.blocked(ip)) return void socket.end('HTTP/1.1 429 Too Many Requests\r\n\r\n');
      const m = /^\/b\/([0-9a-f]{64})\/ws$/.exec(new URL(req.url ?? '/', 'http://x').pathname);
      if (!m) return void socket.end('HTTP/1.1 404 Not Found\r\n\r\n');
      if (!this.tokenOk(share, m[1]!)) { this.guard.fail(ip); return void socket.end('HTTP/1.1 404 Not Found\r\n\r\n'); }
      if (share.visitors.size >= SHARE_MAX_VISITORS) return void socket.end('HTTP/1.1 503 Service Unavailable\r\n\r\n');
      wss.handleUpgrade(req, socket, head, (ws) => this.visitor(share, ws, ip));
    });
    await new Promise<void>((resolve, reject) => { server.once('error', reject); server.listen(0, LOCALHOST, () => resolve()); });
    const port = (server.address() as { port: number }).port;
    try {
      const t = await this.tunnel(port);
      share.stopTunnel = t.stop;
      this.shares.set(shareId, share);
      t.onExit?.((code) => this.died(share, `the tunnel stopped (cloudflared exited${code === null ? '' : ` with code ${code}`}) — make a new link`));
      return { shareId, url: `${t.url}/b/${token}/`, expiresAt: new Date(share.expiresAt).toISOString(), token, ready: t.ready !== false };
    } catch (e) {
      clearTimeout(share.timer);
      server.close();
      throw new RcError('internal', `couldn't create the link: ${(e as Error).message}`);
    }
  }

  /** Local address of a share's server (tests). */
  port(shareId: string): number { return (this.shares.get(shareId)!.server.address() as { port: number }).port; }

  /** Expiry with timers capped below setTimeout's limit (~24.8 days): re-armed until the link is due. */
  private arm(s: Share): void {
    const left = s.expiresAt - Date.now();
    s.timer = setTimeout(() => {
      if (!this.shares.has(s.shareId) && Date.now() < s.expiresAt) return this.arm(s); // still being created
      if (Date.now() >= s.expiresAt) { if (this.shares.has(s.shareId)) this.revoke(s.shareId); }
      else this.arm(s);
    }, Math.max(1_000, Math.min(left, SHARE_TIMER_MAX_MS)));
    s.timer.unref();
  }

  /** A handed-out link stopped working by itself: keep it listed as dead (so the owner sees it) until revoked or expired. */
  private died(s: Share, why: string): void {
    if (this.shares.get(s.shareId) !== s || s.dead) return;
    s.dead = why;
    for (const v of s.visitors) v.ws.close(4503, 'link stopped');
    this.emit('dead', { shareId: s.shareId, cwd: s.cwd, boardId: s.boardId, error: why });
  }

  revoke(shareId: string): void {
    const s = this.shares.get(shareId);
    if (!s) throw new RcError('not_found', 'link not found');
    this.shares.delete(shareId);
    clearTimeout(s.timer);
    for (const v of s.visitors) v.ws.close(4410, 'link closed');
    s.wss.clients.forEach((ws) => ws.terminate());
    s.server.closeAllConnections();
    s.server.close();
    s.stopTunnel();
  }

  stopAll(): void { for (const id of [...this.shares.keys()]) this.revoke(id); }

  list(o: { cwd?: string; boardId?: string } = {}): ShareInfo[] {
    return [...this.shares.values()].filter((s) => (!o.cwd || s.cwd === o.cwd) && (!o.boardId || s.boardId === o.boardId)).map((s) => ({
      shareId: s.shareId, boardId: s.boardId, role: s.role, expiresAt: new Date(s.expiresAt).toISOString(), passcode: !!s.pass, suggest: s.suggest,
      status: s.dead ? 'dead' as const : 'active' as const, ...(s.dead ? { error: s.dead } : {}),
      visitors: [...s.visitors].map((v) => ({ name: v.name, since: v.since })), recent: s.recent.slice(-20),
    }));
  }

  /** The owner changed a board: tell its visitors to reload. */
  changed(cwd: string, boardId: string, version?: number): void {
    for (const s of this.shares.values()) {
      if (s.cwd !== cwd || s.boardId !== boardId) continue;
      for (const v of s.visitors) send(v.ws, { type: 'event', event: { kind: 'board_changed', boardId, ...(version ? { version } : {}) } });
    }
  }

  private tokenOk(s: Share, token: string): boolean {
    const h = sha(token);
    return h.length === s.tokenHash.length && timingSafeEqual(h, s.tokenHash);
  }

  private async http(s: Share, req: IncomingMessage, res: ServerResponse): Promise<void> {
    const ip = clientIp(req);
    if (this.guard.blocked(ip)) return void res.writeHead(429).end();
    const path = new URL(req.url ?? '/', 'http://x').pathname;
    const base = { 'cache-control': 'no-store', 'x-content-type-options': 'nosniff', 'referrer-policy': 'no-referrer' };
    const m = /^\/b\/([0-9a-f]{64})\/(.*)$/.exec(path);
    if (!m) return void res.writeHead(404, base).end(); // favicon and the like: not a guess at a token
    if (req.method !== 'GET') return void res.writeHead(405, base).end();
    if (!this.tokenOk(s, m[1]!)) { this.guard.fail(ip); return void res.writeHead(404, base).end(); }
    const rest = m[2]!;
    if (rest === '') return void res.writeHead(200, { ...base, 'content-type': 'text/html; charset=utf-8', 'content-security-policy': PAGE_CSP, 'x-frame-options': 'DENY' }).end(this.page());
    // a/<asset key>/<design>/v<n>/<file>: the key is handed out only after a good hello (so a passcode also guards designs)
    const a = /^a\/([0-9a-f]{32})\/([a-z0-9][a-z0-9-]{0,80})\/v(\d{1,5})\/(.+)$/.exec(rest);
    if (!a) return void res.writeHead(404, base).end();
    const [, key, artifactId, vs, file] = a as unknown as [string, string, string, string, string];
    const kb = Buffer.from(key), want = Buffer.from(s.assetKey);
    if (kb.length !== want.length || !timingSafeEqual(kb, want)) return void res.writeHead(404, base).end();
    const version = Number(vs);
    let rel: string;
    try { rel = decodeURIComponent(file); } catch { return void res.writeHead(404, base).end(); }
    // only designs this board shows, at the version it shows
    let board;
    try { board = new Boards(s.cwd).get(s.boardId).board; } catch { return void res.writeHead(404, base).end(); }
    if (!board.frames.some((f) => f.source.kind === 'html' && f.source.artifactId === artifactId && f.source.version === version)) return void res.writeHead(404, base).end();
    let files: Record<string, string>;
    try {
      files = readVersion(s.cwd, artifactId, version).files;
      files = vendorTailwind(files, await this.tailwind());
    } catch { return void res.writeHead(404, base).end(); }
    if (!Object.hasOwn(files, rel)) return void res.writeHead(404, base).end();
    const ext = rel.split('.').pop()!.toLowerCase();
    res.writeHead(200, { ...base, 'content-type': TYPES[ext] ?? 'application/octet-stream', 'content-security-policy': ASSET_CSP }).end(Buffer.from(files[rel]!, 'base64'));
  }

  private visitor(s: Share, ws: WebSocket, ip: string): void {
    let v: Visitor | null = null;
    let alive = true;
    ws.on('pong', () => { alive = true; });
    const pinger = setInterval(() => { if (!alive) return ws.terminate(); alive = false; ws.ping(); }, WS_PING_MS);
    pinger.unref();
    const helloTimer = setTimeout(() => { if (!v) ws.close(4401, 'hello timeout'); }, HELLO_TIMEOUT_MS);
    helloTimer.unref();
    const boards = new Boards(s.cwd);
    ws.on('message', async (data) => {
      let msg: any;
      try { msg = JSON.parse(String(data)); } catch { return ws.close(4400, 'bad json'); }
      const id = msg?.id;
      const reply = (ok: boolean, body: object) => send(ws, { replyTo: id, ok, ...body });
      try {
        if (!v) {
          if (msg?.type !== 'hello') return ws.close(4401, 'hello first');
          if (s.pass) {
            if (!msg.passcode) { reply(false, { error: { code: 'passcode_required', message: 'This board needs a passcode.' } }); return ws.close(4401, 'passcode'); }
            const given = Buffer.from(String(msg.passcode ?? ''));
            const ok = timingSafeEqual(scryptSync(given, s.pass.salt, 32), s.pass.hash);
            if (!ok) { this.guard.fail(ip); reply(false, { error: { code: 'unauthorized', message: 'Wrong passcode.' } }); return ws.close(4401, 'passcode'); }
          }
          const name = clip(msg.name, BOARD_NAME_MAX) || 'Guest';
          v = { ws, name, since: new Date().toISOString(), color: COLORS[s.visitors.size % COLORS.length]!, sent: [], lastCursor: 0 };
          clearTimeout(helloTimer);
          s.visitors.add(v);
          s.recent.push({ name, at: v.since });
          if (s.recent.length > 100) s.recent.shift();
          this.presence(s);
          this.emit('visitor', { shareId: s.shareId, cwd: s.cwd, boardId: s.boardId, name, joined: true });
          return reply(true, { role: s.role, suggest: s.suggest, assetKey: s.assetKey, ...forClient(boards.get(s.boardId)), visitors: this.visitors(s) });
        }
        const type = String(msg?.type ?? '');
        if (!ROLE_ALLOWS[s.role].has(type)) return reply(false, { error: { code: 'unauthorized', message: 'This link does not allow that.' } });
        const limited = () => {
          const t = Date.now();
          v!.sent = v!.sent.filter((x) => t - x < 60_000);
          if (v!.sent.length >= SHARE_COMMENTS_PER_MIN) throw new RcError('conflict', 'Too many comments in a minute — wait a moment.');
          v!.sent.push(t);
        };
        const author = { name: v.name, role: s.role === 'editor' ? 'editor' : 'commenter' };
        switch (type) {
          case 'boardGet': return reply(true, forClient(boards.get(s.boardId)));
          case 'cursor': {
            const t = Date.now();
            if (t - v.lastCursor < SHARE_CURSOR_MIN_MS) return;
            v.lastCursor = t;
            const ev = { type: 'event', event: { kind: 'cursor', name: v.name, color: v.color, frameId: msg.frameId ? clip(msg.frameId, 40, false) : undefined, x: Number(msg.x) || 0, y: Number(msg.y) || 0 } };
            for (const o of s.visitors) if (o !== v) send(o.ws, ev);
            return;
          }
          case 'commentAdd': {
            limited();
            const comment = boards.addComment(s.boardId, { frameId: String(msg.frameId), anchor: msg.anchor, text: String(msg.text ?? ''), author, voice: false });
            this.after(s);
            this.emit('comment', { cwd: s.cwd, boardId: s.boardId, frameId: comment.frameId, commentId: comment.id, name: v.name, text: comment.text });
            return reply(true, { comment });
          }
          case 'commentReply': {
            limited();
            const comment = boards.reply(s.boardId, String(msg.commentId), String(msg.text ?? ''), author);
            this.after(s);
            this.emit('comment', { cwd: s.cwd, boardId: s.boardId, frameId: comment.frameId, commentId: comment.id, name: v.name, text: comment.replies.at(-1)!.text });
            return reply(true, { comment });
          }
          case 'frameDecision': {
            limited();
            const r = boards.decide(s.boardId, String(msg.frameId), msg.decision, v.name, msg.note ? String(msg.note) : undefined);
            this.after(s, r.board.version);
            this.emit('approval', { cwd: s.cwd, boardId: s.boardId, frameId: r.approval.frameId, decision: r.approval.decision, name: v.name });
            return reply(true, r);
          }
          case 'boardApply': {
            const ops = clientOps(msg.ops);
            if (s.suggest) {
              const suggestion = boards.suggest(s.boardId, ops, v.name);
              this.emit('suggestion', { cwd: s.cwd, boardId: s.boardId, suggestionId: suggestion.id, name: v.name });
              return reply(true, { suggestion });
            }
            const board = boards.apply(s.boardId, ops);
            this.after(s, board.version);
            return reply(true, { board: forClient({ board, comments: [], approvals: [] }).board });
          }
        }
      } catch (e: any) {
        reply(false, { error: { code: e instanceof RcError ? e.code : e?.name === 'BadRequest' ? 'bad_request' : 'internal', message: e?.message ?? String(e) } });
      }
    });
    const gone = () => {
      clearInterval(pinger); clearTimeout(helloTimer);
      if (v && s.visitors.delete(v)) {
        this.presence(s);
        this.emit('visitor', { shareId: s.shareId, cwd: s.cwd, boardId: s.boardId, name: v.name, joined: false });
      }
    };
    ws.on('close', gone);
    ws.on('error', gone);
  }

  /** A visitor changed the board: other visitors reload, and the owner hears about it. */
  private after(s: Share, version?: number): void {
    this.changed(s.cwd, s.boardId, version);
    this.emit('changed', { cwd: s.cwd, boardId: s.boardId, version });
  }

  private visitors(s: Share) { return [...s.visitors].map((v) => ({ name: v.name, color: v.color })); }

  private presence(s: Share): void {
    const ev = { type: 'event', event: { kind: 'presence', visitors: this.visitors(s) } };
    for (const v of s.visitors) send(v.ws, ev);
  }
}

/** What a client may see: no session ids, PR or issue links (internal). */
function forClient<T extends { board: any; comments: any[] }>(d: T): T {
  return {
    ...d,
    board: { ...d.board, frames: d.board.frames.map(({ task: _t, ...f }: any) => f) },
    comments: d.comments.map(({ task: _t, ...c }: any) => c),
  };
}

/** Client edits: status only changes through frameDecision (so it is recorded), tasks are internal, and designs come only from the owner. */
export function clientOps(raw: unknown): Op[] {
  if (!Array.isArray(raw)) throw new BadRequest('ops must be a list');
  return raw.map((o: any) => {
    const strip = (f: any) => {
      if (!f || typeof f !== 'object') return f;
      const { status: _s, task: _t, ...rest } = f;
      if (rest.source?.kind === 'html') throw new BadRequest('only the owner can add designs to the board');
      return rest;
    };
    if (o?.op === 'addFrame') return { ...o, frame: strip(o.frame) };
    if (o?.op === 'updateFrame') return { ...o, set: strip(o.set) };
    if (o?.op === 'setTokens' || o?.op === 'setComponents') throw new BadRequest('only the owner can change that');
    return o;
  });
}

function send(ws: WebSocket, obj: object): void {
  if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(obj));
}
