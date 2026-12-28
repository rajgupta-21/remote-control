import { createHash, randomBytes, timingSafeEqual } from 'node:crypto';
import { existsSync, readFileSync, unlinkSync } from 'node:fs';
import { join } from 'node:path';

import { AuthGuard } from '../authguard.ts';
import {
  ADMIN_CODE_BLOCK_MS, ADMIN_CODE_FAIL_LIMIT, ADMIN_CODE_FAIL_WINDOW_MS, ADMIN_CONFIRM_TTL_MS, ADMIN_GUARD_KEY, ADMIN_LAUNCH_FILE,
  ADMIN_SESSION_IDLE_MS, ADMIN_SESSION_MAX_MS,
} from '../constants/index.ts';

export type ExchangeResult = { ok: true; session: string; expiresAt: number } | { ok: false; status: 401 | 429 };

export const sha256 = (s: string) => createHash('sha256').update(s).digest('hex');

function same(a: string, b: string): boolean {
  const x = Buffer.from(a), y = Buffer.from(b);
  return x.length === y.length && timingSafeEqual(x, y);
}

/**
 * The portal's login. `rc admin` writes a one-time code (as a hash) into the rc home folder; the page sends the code
 * back once and gets a session secret that lives only in memory. One session at a time. Wrong codes use the portal's
 * OWN guard so a hostile web page can never lock out the phone.
 */
export class AdminSessions {
  readonly guard: AuthGuard;
  private readonly home: string;
  private readonly now: () => number;
  private session: { secret: string; start: number; last: number } | null = null;
  private confirms = new Map<string, { action: string; until: number }>();

  constructor(o: { home: string; now?: () => number }) {
    this.home = o.home;
    this.now = o.now ?? Date.now;
    this.guard = new AuthGuard(this.now, { failLimit: ADMIN_CODE_FAIL_LIMIT, windowMs: ADMIN_CODE_FAIL_WINDOW_MS, blockMs: ADMIN_CODE_BLOCK_MS });
  }

  /** Trades the one-time code for a session. The launch file is deleted on the first read, whatever the answer. */
  exchange(code: unknown): ExchangeResult {
    if (this.guard.blocked(ADMIN_GUARD_KEY)) return { ok: false, status: 429 };
    const file = join(this.home, ADMIN_LAUNCH_FILE);
    let saved: { codeHash?: unknown; expiresAt?: unknown } | null = null;
    if (existsSync(file)) {
      try { saved = JSON.parse(readFileSync(file, 'utf8')); } catch { saved = null; }
      try { unlinkSync(file); } catch { /* already gone */ }
    }
    const ok = typeof code === 'string' && code.length > 0 && code.length <= 200 && !!saved
      && typeof saved.codeHash === 'string' && typeof saved.expiresAt === 'number'
      && this.now() <= saved.expiresAt && same(sha256(code), saved.codeHash);
    if (!ok) {
      this.guard.fail(ADMIN_GUARD_KEY);
      return { ok: false, status: 401 };
    }
    const t = this.now();
    this.session = { secret: randomBytes(32).toString('hex'), start: t, last: t };
    this.confirms.clear();
    return { ok: true, session: this.session.secret, expiresAt: t + ADMIN_SESSION_MAX_MS };
  }

  /** True if [secret] is the live session. A valid call keeps it alive; an expired one ends it. */
  verify(secret: unknown): boolean {
    const s = this.session;
    if (!s || typeof secret !== 'string') return false;
    const t = this.now();
    if (t - s.last > ADMIN_SESSION_IDLE_MS || t - s.start > ADMIN_SESSION_MAX_MS) { this.session = null; return false; }
    if (!same(secret, s.secret)) return false;
    s.last = t;
    return true;
  }

  /** Like verify, but does not count as use: the live stream's heartbeat must not keep a session alive. */
  peek(secret: unknown): boolean {
    const s = this.session;
    if (!s || typeof secret !== 'string') return false;
    const t = this.now();
    return t - s.last <= ADMIN_SESSION_IDLE_MS && t - s.start <= ADMIN_SESSION_MAX_MS && same(secret, s.secret);
  }

  active(): boolean { return this.session !== null; }

  /** Seconds before the idle limit ends the session (for the footer). */
  idleLeftS(): number | null {
    const s = this.session;
    return s ? Math.max(0, Math.round((ADMIN_SESSION_IDLE_MS - (this.now() - s.last)) / 1000)) : null;
  }

  end(): void { this.session = null; this.confirms.clear(); }

  /** A one-time id for a dangerous action. The page must send it back with the action itself. */
  confirm(action: string): string {
    const id = randomBytes(16).toString('hex');
    this.confirms.set(id, { action, until: this.now() + ADMIN_CONFIRM_TTL_MS });
    for (const [k, v] of this.confirms) if (v.until < this.now()) this.confirms.delete(k);
    return id;
  }

  /** Uses up a confirm id. False if it is unknown, expired, used already, or for another action. */
  consume(id: unknown, action: string): boolean {
    if (typeof id !== 'string') return false;
    const c = this.confirms.get(id);
    this.confirms.delete(id);
    return !!c && c.action === action && c.until >= this.now();
  }
}
