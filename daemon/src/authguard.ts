import type { IncomingMessage } from 'node:http';
import { AUTH_ALARM_LIMIT, AUTH_ALARM_WINDOW_MS, AUTH_BLOCK_MS, AUTH_FAIL_LIMIT, AUTH_FAIL_WINDOW_MS } from './constants/index.ts';

export type AuthGuardOptions = {
  failLimit?: number;
  windowMs?: number;
  blockMs?: number;
  alarmLimit?: number;
  alarmWindowMs?: number;
  /** Called after the counters changed (a failure or a new block), so a live view can refresh. */
  onChange?: () => void;
};

/** What a screen may show about the guard. A copy: the maps stay private. */
export type AuthGuardSnapshot = {
  alarm: boolean;
  failsLastHour: number;
  blocked: { ip: string; secondsLeft: number }[];
  recent: { ip: string; count: number }[];
};

/** Rate-limits wrong tokens per client IP; the tunnel URL is public, so guessing must be expensive. */
export class AuthGuard {
  private readonly now: () => number;
  private readonly failLimit: number;
  private readonly windowMs: number;
  private readonly blockMs: number;
  private readonly alarmLimit: number;
  private readonly alarmWindowMs: number;
  /** Set after construction when the object that wants to hear about changes is built later. */
  onChange?: () => void;
  private readonly fails = new Map<string, number[]>();
  private readonly blockedUntil = new Map<string, number>();
  private all: number[] = [];

  constructor(now: () => number = Date.now, o: AuthGuardOptions = {}) {
    this.now = now;
    this.failLimit = o.failLimit ?? AUTH_FAIL_LIMIT;
    this.windowMs = o.windowMs ?? AUTH_FAIL_WINDOW_MS;
    this.blockMs = o.blockMs ?? AUTH_BLOCK_MS;
    this.alarmLimit = o.alarmLimit ?? AUTH_ALARM_LIMIT;
    this.alarmWindowMs = o.alarmWindowMs ?? AUTH_ALARM_WINDOW_MS;
    this.onChange = o.onChange;
  }

  blocked(ip: string): boolean {
    const until = this.blockedUntil.get(ip);
    if (until === undefined) return false;
    if (this.now() < until) return true;
    this.blockedUntil.delete(ip);
    return false;
  }

  fail(ip: string): void {
    const t = this.now();
    const recent = (this.fails.get(ip) ?? []).filter((x) => t - x < this.windowMs);
    recent.push(t);
    this.fails.set(ip, recent);
    if (recent.length >= this.failLimit) {
      this.blockedUntil.set(ip, t + this.blockMs);
      this.fails.delete(ip);
    }
    this.all = this.all.filter((x) => t - x < this.alarmWindowMs);
    this.all.push(t);
    this.prune(t);
    this.onChange?.();
  }

  /** True while someone is guessing tokens at scale. */
  alarm(): boolean {
    const t = this.now();
    this.all = this.all.filter((x) => t - x < this.alarmWindowMs);
    return this.all.length >= this.alarmLimit;
  }

  /** Read-only copy of the counters, for the admin portal. */
  snapshot(): AuthGuardSnapshot {
    const t = this.now();
    this.prune(t);
    const blocked = [...this.blockedUntil].filter(([, until]) => until > t).map(([ip, until]) => ({ ip, secondsLeft: Math.ceil((until - t) / 1000) }));
    const recent = [...this.fails].map(([ip, ts]) => ({ ip, count: ts.filter((x) => t - x < this.windowMs).length })).filter((r) => r.count > 0);
    return { alarm: this.alarm(), failsLastHour: this.all.filter((x) => t - x < this.alarmWindowMs).length, blocked, recent };
  }

  /** Forget addresses with no live failures and expired blocks, so the maps cannot grow for ever. */
  private prune(t: number): void {
    for (const [ip, ts] of this.fails) if (!ts.some((x) => t - x < this.windowMs)) this.fails.delete(ip);
    for (const [ip, until] of this.blockedUntil) if (until <= t) this.blockedUntil.delete(ip);
  }
}

/** Real client address: cloudflared sets CF-Connecting-IP; direct local connections use the socket address. */
export function clientIp(req: IncomingMessage): string {
  const h = req.headers['cf-connecting-ip'];
  const v = Array.isArray(h) ? h[0] : h;
  return (v && v.trim()) || req.socket.remoteAddress || 'unknown';
}
