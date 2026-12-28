import { EventEmitter } from 'node:events';
import type { WebSocket } from 'ws';

export type ClientInfo = { ip: string; host: string | null; since: number; lastSeen: number };

/** The phones that have a live, signed-in link right now. Owns the socket set the server broadcasts to. A socket is listed only after a good hello. */
export class ClientRegistry extends EventEmitter {
  readonly sockets = new Set<WebSocket>();
  private readonly info = new Map<WebSocket, ClientInfo>();
  private readonly now: () => number;

  constructor(now: () => number = Date.now) {
    super();
    this.now = now;
  }

  /** [ip] comes from CF-Connecting-IP (or the socket address); [host] is the Host header of the upgrade, i.e. the tunnel address the phone used. */
  add(ws: WebSocket, o: { ip: string; host?: string | null }): void {
    const t = this.now();
    this.sockets.add(ws);
    this.info.set(ws, { ip: o.ip, host: o.host ?? null, since: t, lastSeen: t });
    this.emit('change');
  }

  touch(ws: WebSocket): void {
    const i = this.info.get(ws);
    if (i) i.lastSeen = this.now();
  }

  remove(ws: WebSocket): boolean {
    const was = this.sockets.delete(ws);
    this.info.delete(ws);
    if (was) this.emit('change');
    return was;
  }

  get size(): number { return this.sockets.size; }

  list(): ClientInfo[] {
    return [...this.info.values()].map((i) => ({ ...i })).sort((a, b) => b.since - a.since);
  }

  /** Closes every phone link; returns how many there were. Used when the token is rotated. */
  closeAll(code: number, reason: string): number {
    const all = [...this.sockets];
    for (const ws of all) { try { ws.close(code, reason); } catch { /* already closing */ } }
    return all.length;
  }
}
