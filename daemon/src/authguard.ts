import type { IncomingMessage } from 'node:http';
import { AUTH_ALARM_LIMIT, AUTH_ALARM_WINDOW_MS, AUTH_BLOCK_MS, AUTH_FAIL_LIMIT, AUTH_FAIL_WINDOW_MS } from './constants/index.ts';

/** Rate-limits wrong tokens per client IP; the tunnel URL is public, so guessing must be expensive. */
export class AuthGuard {
  private readonly now: () => number;
  private readonly fails = new Map<string, number[]>();
  private readonly blockedUntil = new Map<string, number>();
  private all: number[] = [];

  constructor(now: () => number = Date.now) {
    this.now = now;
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
    const recent = (this.fails.get(ip) ?? []).filter((x) => t - x < AUTH_FAIL_WINDOW_MS);
    recent.push(t);
    this.fails.set(ip, recent);
    if (recent.length >= AUTH_FAIL_LIMIT) {
      this.blockedUntil.set(ip, t + AUTH_BLOCK_MS);
      this.fails.delete(ip);
    }
    this.all = this.all.filter((x) => t - x < AUTH_ALARM_WINDOW_MS);
    this.all.push(t);
  }

  /** True while someone is guessing tokens at scale. */
  alarm(): boolean {
    const t = this.now();
    this.all = this.all.filter((x) => t - x < AUTH_ALARM_WINDOW_MS);
    return this.all.length >= AUTH_ALARM_LIMIT;
  }
}

/** Real client address: cloudflared sets CF-Connecting-IP; direct local connections use the socket address. */
export function clientIp(req: IncomingMessage): string {
  const h = req.headers['cf-connecting-ip'];
  const v = Array.isArray(h) ? h[0] : h;
  return (v && v.trim()) || req.socket.remoteAddress || 'unknown';
}
