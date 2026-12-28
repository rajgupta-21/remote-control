import type { IncomingMessage, ServerResponse } from 'node:http';

import { ADMIN_SECURITY_HEADERS, ADMIN_SSE_BUFFER_MAX, ADMIN_SSE_HEARTBEAT_MS, ADMIN_SSE_MAX, ADMIN_SSE_MAX_AGE_MS, ADMIN_SSE_MIN_GAP_MS, ADMIN_AWAKE_POLL_MS } from '../constants/index.ts';
import type { AdminBus } from './bus.ts';

type Stream = { res: ServerResponse; secret: string; opened: number };

/**
 * The live stream: the first message is a full snapshot, then one more whenever something changed (at most one a second),
 * a heartbeat every 15 s, and a poll every 5 s for things that have no change event. With no stream open there are no timers.
 * At most 4 streams. A reader that falls behind, a session that ended and a stream older than an hour are all closed.
 */
export class Streams {
  private readonly streams = new Set<Stream>();
  private timer: ReturnType<typeof setInterval> | null = null;
  private pending: ReturnType<typeof setTimeout> | null = null;
  private lastSent = 0;
  private lastJson = '';
  private ticks = 0;
  private readonly o: { snapshot: () => object; peek: (secret: string) => boolean; bus: AdminBus; pollMs?: number; heartbeatMs?: number; minGapMs?: number };
  private readonly onChanged = () => this.queue();

  constructor(o: Streams['o']) {
    this.o = o;
  }

  get count(): number { return this.streams.size; }

  /** Returns false (and answers 429) if the cap is reached. */
  open(req: IncomingMessage, res: ServerResponse, secret: string): boolean {
    if (this.streams.size >= ADMIN_SSE_MAX || [...this.streams].some((s) => s.secret === secret)) {
      res.writeHead(429, { ...ADMIN_SECURITY_HEADERS, 'content-type': 'application/json' }).end(JSON.stringify({ error: 'too_many_streams', message: 'Too many portal tabs are open. Close one and try again.' }));
      return false;
    }
    res.writeHead(200, { ...ADMIN_SECURITY_HEADERS, 'content-type': 'text/event-stream; charset=utf-8', connection: 'keep-alive', 'x-accel-buffering': 'no' });
    const s: Stream = { res, secret, opened: Date.now() };
    this.streams.add(s);
    const drop = () => { this.streams.delete(s); this.maybeStop(); };
    req.on('close', drop);
    res.on('close', drop);
    res.on('error', drop);
    if (this.streams.size === 1) this.startTimers();
    this.write(s, `data: ${this.json()}\n\n`);
    return true;
  }

  private json(): string { return JSON.stringify(this.o.snapshot()); }

  private write(s: Stream, chunk: string): void {
    if (s.res.writableLength > ADMIN_SSE_BUFFER_MAX) return this.end(s);
    try { s.res.write(chunk); } catch { this.end(s); }
  }

  private end(s: Stream): void {
    this.streams.delete(s);
    try { s.res.end(); } catch { /* gone */ }
    this.maybeStop();
  }

  private startTimers(): void {
    this.o.bus.on('changed', this.onChanged);
    const poll = this.o.pollMs ?? ADMIN_AWAKE_POLL_MS;
    const every = Math.max(1, Math.round((this.o.heartbeatMs ?? ADMIN_SSE_HEARTBEAT_MS) / poll));
    this.timer = setInterval(() => {
      this.ticks++;
      for (const s of [...this.streams]) {
        if (!this.o.peek(s.secret) || Date.now() - s.opened > ADMIN_SSE_MAX_AGE_MS) this.end(s);
        else if (this.ticks % every === 0) this.write(s, ': keep-alive\n\n');
      }
      this.broadcast(false);
    }, poll);
    this.timer.unref?.();
  }

  private maybeStop(): void {
    if (this.streams.size > 0) return;
    if (this.timer) clearInterval(this.timer);
    if (this.pending) clearTimeout(this.pending);
    this.timer = this.pending = null;
    this.o.bus.off('changed', this.onChanged);
  }

  /** Coalesce: at most one snapshot per second however many changes arrive. */
  private queue(): void {
    if (this.pending || this.streams.size === 0) return;
    const wait = Math.max(0, (this.o.minGapMs ?? ADMIN_SSE_MIN_GAP_MS) - (Date.now() - this.lastSent));
    this.pending = setTimeout(() => { this.pending = null; this.broadcast(true); }, wait);
    this.pending.unref?.();
  }

  /** Builds the snapshot once and writes the same text to every stream. Without [force], nothing is sent if only the clock moved. */
  private broadcast(force: boolean): void {
    if (this.streams.size === 0) return;
    const j = this.json();
    const stable = (x: string) => x.replace(/"now":\d+,/, '').replace(/"uptimeS":\d+/, '');
    if (!force && stable(j) === stable(this.lastJson)) return;
    this.lastJson = j;
    this.lastSent = Date.now();
    for (const s of [...this.streams]) this.write(s, `data: ${j}\n\n`);
  }

  /** Ends every stream (session ended, token rotated, shutdown). */
  closeAll(): void {
    for (const s of [...this.streams]) this.end(s);
  }
}
