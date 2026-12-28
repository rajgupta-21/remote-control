import { chmodSync, existsSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

import { CONNECTION_HISTORY_FILE, CONNECTION_HISTORY_MAX } from './constants/index.ts';
import type { TunnelStatus } from './types/index.ts';

export type AddressRecord = { host: string; firstSeen: number; lastSeen: number; everHealthy: boolean };
export type LastPhone = { host: string; ip: string; at: number };
export type HistorySnapshot = { addresses: AddressRecord[]; lastPhone: LastPhone | null; corrupt: boolean; since: number };

const hostOf = (u: string | null) => { try { return u ? new URL(u).hostname : null; } catch { return null; } };

/**
 * Every tunnel address rc has used (newest first, hostname only) and the address a phone last connected through.
 * Kept on disk so it survives a restart. It never holds a token.
 */
export class ConnectionHistory {
  private readonly file: string;
  private readonly now: () => number;
  private addresses: AddressRecord[] = [];
  private lastPhone: LastPhone | null = null;
  private corrupt = false;
  private since: number;

  constructor(home: string, now: () => number = Date.now) {
    this.file = join(home, CONNECTION_HISTORY_FILE);
    this.now = now;
    this.since = now();
    this.load();
  }

  private load(): void {
    if (!existsSync(this.file)) return;
    try {
      const d = JSON.parse(readFileSync(this.file, 'utf8')) as { addresses?: AddressRecord[]; lastPhone?: LastPhone | null; since?: number };
      this.addresses = (Array.isArray(d.addresses) ? d.addresses : []).filter((a) => a && typeof a.host === 'string' && Number.isFinite(a.firstSeen)).slice(0, CONNECTION_HISTORY_MAX);
      const p = d.lastPhone;
      this.lastPhone = p && typeof p.host === 'string' && typeof p.ip === 'string' && Number.isFinite(p.at) ? p : null;
      if (typeof d.since === 'number') this.since = d.since;
    } catch {
      this.corrupt = true;
    }
  }

  private save(): void {
    try {
      const tmp = `${this.file}.tmp`;
      writeFileSync(tmp, JSON.stringify({ since: this.since, addresses: this.addresses, lastPhone: this.lastPhone }), { mode: 0o600 });
      chmodSync(tmp, 0o600);
      renameSync(tmp, this.file);
      this.corrupt = false;
    } catch { /* history is a convenience: never break the daemon over it */ }
  }

  /** Called whenever the tunnel status changes. A new hostname starts a new record; the same one only moves its last-seen time. */
  recordTunnel(s: TunnelStatus): void {
    const host = hostOf(s.url);
    if (!host) return;
    const t = this.now();
    const head = this.addresses[0];
    if (head && head.host === host) {
      head.lastSeen = t;
      if (s.healthy && !head.everHealthy) { head.everHealthy = true; this.save(); }
      return;
    }
    this.addresses.unshift({ host, firstSeen: t, lastSeen: t, everHealthy: s.healthy });
    this.addresses.length = Math.min(this.addresses.length, CONNECTION_HISTORY_MAX);
    this.save();
  }

  /** A phone said hello through the tunnel (an upgrade that carried CF-Connecting-IP). Local connections are not recorded. */
  recordPhone(host: string | null | undefined, ip: string): void {
    const h = (host ?? '').toLowerCase().replace(/:\d+$/, '');
    if (!h || h === 'localhost' || h === '127.0.0.1') return;
    const same = this.lastPhone && this.lastPhone.host === h;
    this.lastPhone = { host: h, ip, at: this.now() };
    if (!same) this.save();
  }

  lastPhoneHost(): string | null { return this.lastPhone?.host ?? null; }

  snapshot(): HistorySnapshot {
    return { addresses: this.addresses.map((a) => ({ ...a })), lastPhone: this.lastPhone ? { ...this.lastPhone } : null, corrupt: this.corrupt, since: this.since };
  }

  flush(): void { this.save(); }
}
