import { WebSocket } from 'ws';
import { RELAY_OPEN_TIMEOUT_MS, RELAY_PING_MS, RELAY_POLL_TIMEOUT_MS } from './constants/index.ts';

/** Where the relay is, and the key that lets this computer and its phones use it. */
export type RelayConfig = { url: string; key: string };
export type RelayRole = 'computer' | 'phone';
export type LinkHandlers = { onFrame: (b: Buffer) => void; onClose: (code: number) => void };
/** One link to the relay. `via` says which of the two ways it uses. */
export type RelayLink = { via: 'websocket' | 'https'; send(b: Uint8Array): void; close(): void };

export const CLOSE_LOST = 1006;
const base = (c: RelayConfig, room: string, role: RelayRole) => `${c.url.replace(/\/$/, '')}/r/${room}/${role}`;
const auth = (c: RelayConfig) => ({ authorization: `Bearer ${c.key}` });

/** Why a link could not be opened. `status` is the relay's own HTTP answer, if it gave one; `code` its reason (4404: the computer is not there). */
export class RelayError extends Error {
  readonly status: number | null;
  readonly code: number | null;
  constructor(message: string, status: number | null = null, code: number | null = null) { super(message); this.status = status; this.code = code; }
}

/** The normal way: one WebSocket on port 443. */
export function openSocket(c: RelayConfig, room: string, role: RelayRole, h: LinkHandlers): Promise<RelayLink> {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`${base(c, room, role).replace(/^http/, 'ws')}/ws`, { headers: auth(c), handshakeTimeout: RELAY_OPEN_TIMEOUT_MS, perMessageDeflate: false });
    let open = false, alive = true, over = false;
    let pinger: NodeJS.Timeout | undefined;
    const end = (code: number) => { if (over) return; over = true; clearInterval(pinger); if (open) h.onClose(code); };
    ws.on('unexpected-response', (_req, res) => { res.resume(); reject(new RelayError(`the relay answered ${res.statusCode}`, res.statusCode ?? null, Number(res.headers['x-close']) || null)); ws.terminate(); });
    ws.on('open', () => {
      open = true;
      // After a network change the old connection can look open for many minutes: ask, and hang up when nobody answers.
      pinger = setInterval(() => { if (!alive) return ws.terminate(); alive = false; ws.ping(); }, RELAY_PING_MS);
      resolve({ via: 'websocket', send: (b) => { if (ws.readyState === WebSocket.OPEN) ws.send(b); }, close: () => { ws.close(1000); setTimeout(() => ws.terminate(), 1_000).unref(); } });
    });
    ws.on('pong', () => { alive = true; });
    ws.on('message', (d) => { alive = true; h.onFrame(d as Buffer); });
    ws.on('close', (code) => { reject(new RelayError('the relay hung up')); end(code); });
    ws.on('error', (e) => { reject(new RelayError(e.message)); end(CLOSE_LOST); });
  });
}

export function pack(frames: Uint8Array[]): Buffer {
  return Buffer.concat(frames.flatMap((f) => { const n = Buffer.alloc(4); n.writeUInt32BE(f.length); return [n, f]; }));
}
export function unpack(b: Buffer): Buffer[] {
  const out: Buffer[] = [];
  for (let at = 0; at + 4 <= b.length;) { const n = b.readUInt32BE(at); out.push(b.subarray(at + 4, at + 4 + n)); at += 4 + n; }
  return out;
}

/** The slower way, for networks that let websites through but no WebSockets: a request that waits for news, and one per send. */
export async function openPoll(c: RelayConfig, room: string, role: RelayRole, h: LinkHandlers, fetchFn: typeof fetch = fetch): Promise<RelayLink> {
  const root = base(c, room, role);
  const call = (path: string, o: RequestInit = {}) => fetchFn(`${root}/${path}`, { ...o, headers: auth(c), signal: AbortSignal.timeout(RELAY_POLL_TIMEOUT_MS) });
  const first = await call('open', { method: 'POST' }).catch((e) => { throw new RelayError(String(e?.cause?.message ?? e?.message ?? e)); });
  if (!first.ok) throw new RelayError(`the relay answered ${first.status}`, first.status, Number(first.headers.get('x-close')) || null);
  const { sid } = (await first.json()) as { sid: string };

  let over = false, n = 0, sending = false;
  let queue: Uint8Array[] = [];
  const end = (code: number) => { if (!over) { over = true; h.onClose(code); } };
  /** Numbered on both ways, so a request can be repeated after a hiccup without losing or doubling a frame. */
  const again = async (f: () => Promise<Response>): Promise<Response | null> => {
    for (let i = 0; i < 4 && !over; i++) {
      try { const r = await f(); if (r.status < 500) return r; } catch { /* try again */ }
      await new Promise((r) => setTimeout(r, 250 * 2 ** i));
    }
    return null;
  };
  const flush = async () => {
    if (sending) return;
    sending = true;
    while (queue.length && !over) {
      const batch = pack(queue); queue = []; n++;
      const r = await again(() => call(`send?sid=${sid}&n=${n}`, { method: 'POST', body: new Uint8Array(batch) }));
      if (!r?.ok) { end(Number(r?.headers.get('x-close')) || CLOSE_LOST); break; }
    }
    sending = false;
  };
  void (async () => {
    let ack = 0;
    while (!over) {
      const r = await again(() => call(`recv?sid=${sid}&ack=${ack}`));
      if (over) return;
      if (!r || r.status !== 200) return end(Number(r?.headers.get('x-close')) || CLOSE_LOST);
      let body: Buffer;
      try { body = Buffer.from(await r.arrayBuffer()); } catch { continue; } // cut off: ask for the same frames again
      ack = Number(r.headers.get('x-last')) || ack;
      for (const f of unpack(body)) if (!over) h.onFrame(f);
    }
  })();
  return {
    via: 'https',
    send: (b) => { if (!over) { queue.push(b); void flush(); } },
    close: () => { if (!over) { over = true; void call(`close?sid=${sid}`, { method: 'POST' }).catch(() => {}); } },
  };
}
