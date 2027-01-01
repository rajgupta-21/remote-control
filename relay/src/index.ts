import { DurableObject } from 'cloudflare:workers';

/*
 * rc relay: a meeting point on port 443. The computer and the phone both connect OUT to it, so it works where a firewall
 * blocks the Cloudflare tunnel's port 7844. It passes bytes along and can read none of them: phone and computer encrypt
 * everything with a key made from the pairing token, which never comes here (docs/protocol.md, "Relay").
 *
 *   /r/<room>/<computer|phone>/ws                      one WebSocket
 *   /r/<room>/<computer|phone>/open | send | recv | close   the same link over plain HTTPS, for networks that block WebSockets
 *   /r/<room>/status                                   is the computer here, how many phones
 *
 * One room per computer. The room's name comes from the pairing token too, so nobody else can find it.
 */

interface Env { ROOMS: DurableObjectNamespace<Room>; RELAY_KEY?: string }
type Role = 'computer' | 'phone';

/** Frames on the computer's link: [type][phone id, 4 bytes][payload]. A phone's link carries bare payloads. */
const OPEN = 1, DATA = 2, CLOSE = 3;
const CLOSE_NO_COMPUTER = 4404, CLOSE_REPLACED = 4409, CLOSE_GONE = 1001, CLOSE_TOO_BIG = 1009, CLOSE_FULL = 1013;
const MAX_PHONES = 16;
const MAX_FRAME = 1024 * 1024; // both ends cut their messages into 256 KB pieces
const POLL_HOLD_MS = 20_000; // how long an empty `recv` waits before it answers
const POLL_IDLE_MS = 60_000; // a poller that is silent this long is gone
const POLL_QUEUE_MAX = 32 * 1024 * 1024;
const POLL_REPLY_MAX = 4 * 1024 * 1024;

const PATH = /^\/r\/([0-9a-f]{32})\/(?:(computer|phone)\/(ws|open|send|recv|close)|(status))$/;

export default {
  async fetch(req: Request, env: Env): Promise<Response> {
    const url = new URL(req.url);
    if (url.pathname === '/health') return new Response('rc-relay 1');
    const m = PATH.exec(url.pathname);
    // A wrong key and a wrong path look the same, so a stranger learns nothing.
    if (!m || !(await keyOk(req, env))) return new Response('Not found', { status: 404 });
    return env.ROOMS.get(env.ROOMS.idFromName(m[1])).fetch(req);
  },
} satisfies ExportedHandler<Env>;

/** Only your own computers and phones may use the relay (and your free Cloudflare quota). */
async function keyOk(req: Request, env: Env): Promise<boolean> {
  if (!env.RELAY_KEY || env.RELAY_KEY.length < 32) return false;
  const hash = (s: string) => crypto.subtle.digest('SHA-256', new TextEncoder().encode(s));
  const [a, b] = await Promise.all([hash(req.headers.get('authorization') ?? ''), hash(`Bearer ${env.RELAY_KEY}`)]);
  return crypto.subtle.timingSafeEqual(a, b);
}

/** "This link is over", with the same code a WebSocket would close with. */
const gone = (code: number) => new Response(null, { status: 410, headers: { 'x-close': String(code) } });

type Attachment = { role: Role; id: number };
/** A link is a WebSocket or a poller; the room does not care which. */
interface Link { send(b: Uint8Array): void; close(code: number): void }

class SocketLink implements Link {
  constructor(readonly ws: WebSocket) {}
  send(b: Uint8Array) { try { this.ws.send(b); } catch { /* closing: its close event follows */ } }
  close(code: number) { try { this.ws.close(code); } catch { /* already closed */ } }
}

/** A link over plain HTTPS. Frames stay queued until the other side has confirmed them, so a lost reply loses nothing. */
class PollLink implements Link {
  readonly sid = crypto.randomUUID();
  private queue: { n: number; b: Uint8Array }[] = [];
  private bytes = 0;
  private next = 1;
  private wake: (() => void) | null = null;
  received = 0; // number of the last `send` request taken in, so a repeated one is ignored
  seen = Date.now();
  closed: number | null = null;
  constructor(readonly role: Role, readonly id: number) {}

  send(b: Uint8Array) {
    if (this.closed !== null) return;
    this.queue.push({ n: this.next++, b });
    this.bytes += b.length;
    if (this.bytes > POLL_QUEUE_MAX) this.close(CLOSE_TOO_BIG);
    this.wake?.();
  }
  close(code: number) { this.closed ??= code; this.wake?.(); }

  async recv(ack: number): Promise<Response> {
    while (this.queue.length && this.queue[0].n <= ack) this.bytes -= this.queue.shift()!.b.length;
    if (!this.queue.length && this.closed === null) {
      this.wake?.(); // a repeated request replaces the one that is waiting
      await new Promise<void>((done) => {
        const mine = () => { clearTimeout(t); if (this.wake === mine) this.wake = null; done(); };
        const t = setTimeout(mine, POLL_HOLD_MS);
        this.wake = mine;
      });
    }
    this.seen = Date.now();
    if (!this.queue.length && this.closed !== null) return gone(this.closed);
    const out: Uint8Array[] = [];
    let size = 0, last = ack;
    for (const { n, b } of this.queue) {
      if (out.length && size + b.length > POLL_REPLY_MAX) break;
      out.push(b); size += b.length + 4; last = n;
    }
    return new Response(pack(out), { headers: { 'content-type': 'application/octet-stream', 'cache-control': 'no-store', 'x-last': String(last) } });
  }
}

/** Several frames in one HTTP body: [length, 4 bytes][frame] … */
function pack(frames: Uint8Array[]): Uint8Array {
  const out = new Uint8Array(frames.reduce((n, f) => n + 4 + f.length, 0));
  const view = new DataView(out.buffer);
  let at = 0;
  for (const f of frames) { view.setUint32(at, f.length); out.set(f, at + 4); at += 4 + f.length; }
  return out;
}
function unpack(b: Uint8Array): Uint8Array[] | null {
  const view = new DataView(b.buffer, b.byteOffset, b.byteLength);
  const out: Uint8Array[] = [];
  for (let at = 0; at < b.length;) {
    if (at + 4 > b.length) return null;
    const n = view.getUint32(at);
    if (n > MAX_FRAME || at + 4 + n > b.length) return null;
    out.push(b.subarray(at + 4, at + 4 + n));
    at += 4 + n;
  }
  return out;
}

export class Room extends DurableObject<Env> {
  private readonly polls = new Map<string, PollLink>();

  async fetch(req: Request): Promise<Response> {
    const url = new URL(req.url);
    const m = PATH.exec(url.pathname)!;
    if (m[4]) return Response.json({ computer: this.computer() !== null, phones: this.phoneCount() });
    const role = m[2] as Role, op = m[3];
    const ip = req.headers.get('cf-connecting-ip') ?? 'unknown';

    if (op === 'ws') {
      if (req.headers.get('upgrade')?.toLowerCase() !== 'websocket') return new Response('Expected a WebSocket', { status: 426 });
      // Said before the upgrade: closing a WebSocket that was just opened can take ten seconds to arrive.
      const refused = this.refusal(role);
      if (refused !== null) return gone(refused);
      const [client, server] = Object.values(new WebSocketPair());
      const id = role === 'phone' ? this.newId() : 0;
      if (role === 'computer') this.replaceComputer();
      this.ctx.acceptWebSocket(server, [role, `${role}:${id}`]); // hibernatable: an idle room costs nothing
      server.serializeAttachment({ role, id } satisfies Attachment);
      if (role === 'phone') this.toComputer(OPEN, id, new TextEncoder().encode(ip));
      return new Response(null, { status: 101, webSocket: client });
    }

    this.sweep();
    if (op === 'open') {
      if (req.method !== 'POST') return new Response(null, { status: 405 });
      const refused = this.refusal(role);
      if (refused !== null) return gone(refused);
      if (role === 'computer') this.replaceComputer();
      const link = new PollLink(role, role === 'phone' ? this.newId() : 0);
      this.polls.set(link.sid, link);
      if (role === 'phone') this.toComputer(OPEN, link.id, new TextEncoder().encode(ip));
      return Response.json({ sid: link.sid });
    }
    const link = this.polls.get(url.searchParams.get('sid') ?? '');
    if (!link || link.role !== role) return gone(CLOSE_GONE);
    link.seen = Date.now();
    if (op === 'recv') {
      const res = await link.recv(Number(url.searchParams.get('ack')) || 0);
      if (res.status === 410) this.polls.delete(link.sid);
      return res;
    }
    if (req.method !== 'POST') return new Response(null, { status: 405 });
    if (op === 'close') { this.polls.delete(link.sid); link.close(CLOSE_GONE); this.left(link.role, link.id, CLOSE_GONE); return new Response(null, { status: 204 }); }
    const n = Number(url.searchParams.get('n'));
    const frames = unpack(new Uint8Array(await req.arrayBuffer()));
    if (!frames || !Number.isInteger(n)) return new Response(null, { status: 400 });
    if (n === link.received + 1) { link.received = n; for (const f of frames) this.incoming(link.role, link.id, f); }
    else if (n > link.received) return new Response(null, { status: 409 });
    return new Response(null, { status: 204 });
  }

  // ---- WebSocket events (the room may have slept in between: everything it needs is on the socket) ----
  webSocketMessage(ws: WebSocket, msg: string | ArrayBuffer) {
    const a = ws.deserializeAttachment() as Attachment | null;
    if (!a) return;
    if (typeof msg === 'string' || msg.byteLength > MAX_FRAME) return ws.close(CLOSE_TOO_BIG);
    this.incoming(a.role, a.id, new Uint8Array(msg));
  }
  webSocketClose(ws: WebSocket, code: number) {
    const a = ws.deserializeAttachment() as Attachment | null;
    ws.serializeAttachment(null);
    try { ws.close(code === 1005 || code === 1006 || code === 1015 ? 1000 : code); } catch { /* already closed */ }
    if (a) this.left(a.role, a.id, CLOSE_GONE);
  }
  webSocketError(ws: WebSocket) { this.webSocketClose(ws, CLOSE_GONE); }

  // ---- the room ----
  private incoming(role: Role, id: number, b: Uint8Array) {
    if (role === 'phone') return this.toComputer(DATA, id, b);
    if (b.length < 5) return;
    const type = b[0], to = new DataView(b.buffer, b.byteOffset).getUint32(1), body = b.subarray(5);
    const link = this.link('phone', to);
    if (type === DATA) { if (link) link.send(body); else this.toComputer(CLOSE, to, new Uint8Array()); }
    else if (type === CLOSE && link) {
      const code = body.length >= 2 ? (body[0] << 8) | body[1] : CLOSE_GONE;
      this.forget('phone', to);
      link.close(code >= 3000 && code <= 4999 ? code : CLOSE_GONE);
    }
  }

  /** Someone hung up: tell the other side. */
  private left(role: Role, id: number, code: number) {
    if (role === 'phone') return this.toComputer(CLOSE, id, new Uint8Array());
    if (this.computer()) return; // an old computer link closed after a new one took over
    for (const [pid, l] of this.phones()) { this.forget('phone', pid); l.close(code); }
  }

  private toComputer(type: number, id: number, body: Uint8Array) {
    const c = this.computer();
    if (!c) return;
    const b = new Uint8Array(5 + body.length);
    b[0] = type;
    new DataView(b.buffer).setUint32(1, id);
    b.set(body, 5);
    c.send(b);
  }

  private refusal(role: Role): number | null {
    if (role === 'computer') return null;
    if (!this.computer()) return CLOSE_NO_COMPUTER;
    return this.phoneCount() >= MAX_PHONES ? CLOSE_FULL : null;
  }

  /** A computer arrives. Its newest link wins, and phones that talked to an older one start again. */
  private replaceComputer() {
    const old = this.computer();
    this.forget('computer', 0);
    old?.close(CLOSE_REPLACED);
    for (const [pid, l] of this.phones()) { this.forget('phone', pid); l.close(CLOSE_GONE); }
  }

  private sockets(tag: string): WebSocket[] {
    return this.ctx.getWebSockets(tag).filter((ws) => ws.readyState === WebSocket.READY_STATE_OPEN && ws.deserializeAttachment() !== null);
  }
  private link(role: Role, id: number): Link | null {
    const ws = this.sockets(`${role}:${id}`)[0];
    if (ws) return new SocketLink(ws);
    for (const p of this.polls.values()) if (p.role === role && p.id === id && p.closed === null) return p;
    return null;
  }
  private computer(): Link | null { return this.link('computer', 0); }
  private phones(): [number, Link][] {
    const out: [number, Link][] = this.sockets('phone').map((ws) => [(ws.deserializeAttachment() as Attachment).id, new SocketLink(ws)]);
    for (const p of this.polls.values()) if (p.role === 'phone' && p.closed === null) out.push([p.id, p]);
    return out;
  }
  private phoneCount(): number { return this.phones().length; }
  /** Stop routing to a link before closing it, so its own close event is not reported as news. */
  private forget(role: Role, id: number) { for (const ws of this.sockets(`${role}:${id}`)) ws.serializeAttachment(null); }
  private newId(): number {
    const [n] = crypto.getRandomValues(new Uint32Array(1));
    return n === 0 || this.link('phone', n) ? this.newId() : n;
  }

  /** Pollers that stopped asking are gone. Checked on every request, and by a timer while there are any. */
  private timer: ReturnType<typeof setTimeout> | null = null;
  private sweep() {
    for (const p of this.polls.values()) if (Date.now() - p.seen > POLL_IDLE_MS) {
      this.polls.delete(p.sid);
      const known = p.closed === null;
      p.close(CLOSE_GONE);
      if (known) this.left(p.role, p.id, CLOSE_GONE);
    }
    if (this.timer) return;
    this.timer = setTimeout(() => { this.timer = null; if (this.polls.size) this.sweep(); }, POLL_IDLE_MS / 2);
  }
}
