import { WebSocket } from 'ws';
import { CLOSE_UNAUTHORIZED, LOCALHOST, RELAY_BACKOFF_MS, RELAY_PHONE_SILENT_MS, RELAY_REKEY_MS, WS_MAX_PAYLOAD, WS_PATH } from './constants/index.ts';
import { RelaySeal, relayRoom } from './relaycrypto.ts';
import { openPoll, openSocket, type LinkHandlers, type RelayConfig, type RelayLink } from './relaylink.ts';
import type { Config } from './types/index.ts';

const OPEN = 1, DATA = 2, CLOSE = 3;

export type RelayStatus = { connected: boolean; via: RelayLink['via'] | null; since: number | null };
type Phone = { local: WebSocket; greeting: Buffer; seal: RelaySeal | null; ready: boolean; waiting: string[]; heard: number };
type Opts = {
  /** only the token is used; it is read again on every connect, because it can be rotated */
  config: Pick<Config, 'token'>;
  relay: RelayConfig;
  /** rc's own server on 127.0.0.1 */
  port: number;
  /** A phone on the relay used a key that is not ours: count it like a wrong token. */
  onBadKey?: (ip: string) => void;
  onChange?: () => void;
  log?: (line: string) => void;
  openers?: ((c: RelayConfig, room: string, role: 'computer', h: LinkHandlers) => Promise<RelayLink>)[];
  backoff?: number[];
};

/**
 * Keeps this computer in its room on the relay. For every phone that arrives there it opens a normal connection to rc's own
 * server on 127.0.0.1 and carries the messages across, so login, lock-out, replay and every feature are the server's, unchanged.
 */
export class RelayHost {
  private readonly o: Opts;
  private link: RelayLink | null = null;
  private room = '';
  private phones = new Map<number, Phone>();
  private stopped = true;
  private round = 0;
  private fails = 0;
  private timer: NodeJS.Timeout | undefined;
  private sweeper: NodeJS.Timeout | undefined;
  private state: RelayStatus = { connected: false, via: null, since: null };

  constructor(o: Opts) { this.o = o; }

  status(): RelayStatus { return { ...this.state }; }

  start(): void {
    if (!this.stopped) return;
    this.stopped = false;
    this.sweeper = setInterval(() => this.dropSilent(), RELAY_PHONE_SILENT_MS / 3);
    this.sweeper.unref();
    void this.connect();
  }

  stop(): void {
    this.stopped = true;
    clearTimeout(this.timer); clearInterval(this.sweeper);
    this.drop();
  }

  /** The pairing token changed, and with it the room and every key. The wait lets the server's "not paired" reach the phones first. */
  rekey(): void {
    if (this.stopped) return;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => { this.drop(); this.fails = 0; void this.connect(); }, RELAY_REKEY_MS);
  }

  private drop(): void {
    this.round++; // whatever the old link still reports is stale
    this.link?.close();
    this.link = null;
    for (const p of this.phones.values()) p.local.terminate();
    this.phones.clear();
    this.set({ connected: false, via: null, since: null });
  }

  private set(s: RelayStatus): void {
    const changed = s.connected !== this.state.connected || s.via !== this.state.via;
    this.state = s;
    if (changed) this.o.onChange?.();
  }

  private async connect(): Promise<void> {
    const round = ++this.round;
    const c = this.o.relay;
    if (this.stopped) return;
    this.room = relayRoom(this.o.config.token);
    let why = '';
    // The WebSocket first; plain HTTPS when the network does not let it through.
    for (const open of this.o.openers ?? [openSocket, openPoll]) {
      const early: Buffer[] = [];
      let ready = false;
      try {
        const link = await open(c, this.room, 'computer', {
          onFrame: (b) => { if (round === this.round) { if (ready) this.frame(b); else early.push(b); } },
          onClose: () => { if (round === this.round) this.lost(); },
        });
        if (round !== this.round || this.stopped) return link.close();
        this.link = link;
        this.fails = 0;
        this.set({ connected: true, via: link.via, since: Date.now() });
        this.o.log?.(`[rc] relay: connected over ${link.via === 'websocket' ? 'WebSocket' : 'plain HTTPS'}`);
        ready = true;
        early.forEach((b) => this.frame(b));
        return;
      } catch (e) {
        why = (e as Error).message;
        if (round !== this.round) return;
      }
    }
    if (this.fails === 0) this.o.log?.(`[rc] relay: not reachable (${why}); trying again`);
    this.retry();
  }

  private lost(): void {
    this.o.log?.('[rc] relay: connection lost; connecting again');
    this.drop();
    this.retry();
  }

  private retry(): void {
    if (this.stopped) return;
    const steps = this.o.backoff ?? RELAY_BACKOFF_MS;
    const wait = steps[Math.min(this.fails++, steps.length - 1)];
    this.timer = setTimeout(() => void this.connect(), wait * (0.8 + Math.random() * 0.4));
    this.timer.unref();
  }

  // ---- phones ----
  private out(type: number, id: number, body: Uint8Array = Buffer.alloc(0)): void {
    const head = Buffer.alloc(5);
    head[0] = type; head.writeUInt32BE(id, 1);
    this.link?.send(Buffer.concat([head, body]));
  }

  private hangUp(id: number, code: number): void {
    const p = this.phones.get(id);
    if (!p) return;
    this.phones.delete(id);
    p.local.terminate();
    const b = Buffer.alloc(2);
    b.writeUInt16BE(code);
    this.out(CLOSE, id, b);
  }

  private frame(b: Buffer): void {
    if (b.length < 5) return;
    const type = b[0], id = b.readUInt32BE(1), body = b.subarray(5);
    if (type === OPEN) return this.arrive(id, body.toString('utf8').replace(/[^0-9a-fA-F.:]/g, '').slice(0, 45) || 'unknown');
    const p = this.phones.get(id);
    if (type === CLOSE) { this.phones.delete(id); p?.local.close(); return; }
    if (type !== DATA || !p) return;
    p.heard = Date.now();
    if (!p.seal) {
      p.seal = RelaySeal.make('computer', this.o.config.token, body, p.greeting, WS_MAX_PAYLOAD);
      if (!p.seal) return this.hangUp(id, 4400);
      return this.out(DATA, id, p.greeting);
    }
    try {
      const m = p.seal.open(body);
      if (m.kind === 'ping') this.out(DATA, id, p.seal.pong());
      else if (m.kind === 'text') { if (p.ready) p.local.send(m.text); else p.waiting.push(m.text); }
    } catch {
      this.badKey(id);
    }
  }

  private ips = new Map<number, string>();
  private badKey(id: number): void {
    this.o.onBadKey?.(this.ips.get(id) ?? 'unknown');
    this.hangUp(id, CLOSE_UNAUTHORIZED);
  }

  private arrive(id: number, ip: string): void {
    // The phone's own address, set the way cloudflared sets it, so the lock-out counts per phone and not for the whole relay.
    const local = new WebSocket(`ws://${LOCALHOST}:${this.o.port}${WS_PATH}`, { headers: { 'cf-connecting-ip': ip, host: new URL(this.o.relay.url).host }, perMessageDeflate: false });
    const p: Phone = { local, greeting: RelaySeal.greeting(), seal: null, ready: false, waiting: [], heard: Date.now() };
    this.phones.set(id, p);
    this.ips.set(id, ip);
    const mine = () => this.phones.get(id) === p;
    local.on('open', () => { p.ready = true; p.waiting.forEach((t) => local.send(t)); p.waiting = []; });
    local.on('message', (d, binary) => { if (!binary && mine() && p.seal) for (const r of p.seal.text(String(d))) this.out(DATA, id, r); });
    local.on('close', (code) => { this.ips.delete(id); if (mine()) this.hangUp(id, code >= 3000 && code <= 4999 ? code : 1001); });
    local.on('error', () => { if (mine()) this.hangUp(id, 1001); }); // blocked address (429), or rc is stopping
  }

  /** A phone pings every 20 s or so. One that went silent lost its network without a goodbye. */
  private dropSilent(): void {
    for (const [id, p] of this.phones) if (Date.now() - p.heard > RELAY_PHONE_SILENT_MS) this.hangUp(id, 1001);
  }
}
