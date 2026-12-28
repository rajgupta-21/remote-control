import type { AdminDeps } from './types.ts';

const clip = (s: unknown, n: number) => String(s ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ').slice(0, n);
const hostOf = (u: string | null) => { try { return u ? new URL(u).hostname : null; } catch { return null; } };

/**
 * What the Dashboard and the live stream show. It never holds the token, the pairing code or the QR.
 * Text that an agent or a repository wrote (titles, commands) is clipped and has control characters removed; the page also shows it as text only.
 */
export function buildSnapshot(d: AdminDeps, sessionIdleLeftS: number | null) {
  const now = (d.now ?? Date.now)();
  const tunnel = d.tunnel();
  const stats = d.stats.sample();
  const g = d.guard.snapshot();
  const sessions = d.sessionList();
  const hist = d.history.snapshot();
  const approvals = sessions.flatMap((s) => (s.pending ?? []).map((p) => ({ session: clip(s.title, 80), kind: clip(p.kind, 24), title: clip(p.title, 120), detail: clip(p.detail, 300) })));
  return {
    now,
    computer: { name: clip(d.config.name, 80), os: d.os },
    rc: { version: d.version.package, commit: d.version.commit ?? null, startedAt: d.startedAt, uptimeS: Math.round((now - d.startedAt) / 1000) },
    tunnel: { url: tunnel.url, host: hostOf(tunnel.url), healthy: tunnel.healthy, changedAt: hist.addresses[0]?.firstSeen ?? null },
    awake: d.awake.status(),
    battery: stats.battery === undefined ? null : { percent: stats.battery, charging: !!stats.charging },
    stats: { cpu: stats.cpu, mem: stats.mem },
    phones: d.registry.list().map((c) => ({ ip: maskIp(c.ip), host: c.host, since: c.since, lastSeen: c.lastSeen })),
    lastPhoneHost: hist.lastPhone?.host ?? null,
    guard: { alarm: g.alarm, failsLastHour: g.failsLastHour, blocked: g.blocked.length },
    sessions: sessions.slice().sort((a, b) => String(b.updatedAt).localeCompare(String(a.updatedAt))).slice(0, 8).map((s) => ({
      id: s.id, title: clip(s.title, 80), cli: clip(s.cli, 24), state: s.state, ctx: s.context?.pct ?? null, added: s.added, removed: s.removed, updatedAt: s.updatedAt,
    })),
    sessionCount: sessions.length,
    approvals,
    login: { idleLeftS: sessionIdleLeftS },
  };
}

/** 49.36.12.7 → 49.36.12.x ; IPv6 keeps the first three groups. Anything else is shown as "unknown". */
export function maskIp(ip: string): string {
  if (/^\d{1,3}(\.\d{1,3}){3}$/.test(ip)) return ip.replace(/\.\d+$/, '.x');
  if (ip.includes(':')) return ip.split(':').slice(0, 3).join(':') + ':x';
  return 'unknown';
}
