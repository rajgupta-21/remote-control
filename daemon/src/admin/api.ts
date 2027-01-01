import type { IncomingMessage, ServerResponse } from 'node:http';

import { ADMIN_BODY_MAX, ADMIN_REQ_PER_SEC, ADMIN_SECURITY_HEADERS, ADMIN_SESSION_HEADER, PAIR_REVEAL_MS } from '../constants/index.ts';
import { pairPayload } from '../pair.ts';
import { originOk } from './guard.ts';
import { diagnose } from './diagnose.ts';
import { asciiJson, qrMatrix } from './qr.ts';
import { buildSnapshot, maskIp } from './snapshot.ts';
import { tailLog } from './logs.ts';
import { redactText, safeConfig } from './bundle.ts';
import type { AdminSessions } from './session.ts';
import type { AdminDeps } from './types.ts';

export const CONFIRM_ACTIONS = ['rotate', 'lid-off'] as const;

export function sendJson(res: ServerResponse, status: number, body: unknown, extra: Record<string, string> = {}): void {
  res.writeHead(status, { ...ADMIN_SECURITY_HEADERS, 'content-type': 'application/json; charset=utf-8', ...extra }).end(JSON.stringify(body));
}

class BodyError extends Error {
  readonly status: number;
  readonly code: string;
  constructor(status: number, code: string) { super(code); this.status = status; this.code = code; }
}

function readJson(req: IncomingMessage): Promise<any> {
  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = [];
    let size = 0;
    req.on('data', (c: Buffer) => {
      size += c.length;
      if (size > ADMIN_BODY_MAX) { reject(new BodyError(413, 'too_large')); req.destroy(); } else chunks.push(c);
    });
    req.on('end', () => {
      const text = Buffer.concat(chunks).toString('utf8').trim();
      if (!text) return resolve({});
      try { const v = JSON.parse(text); resolve(v && typeof v === 'object' && !Array.isArray(v) ? v : {}); } catch { reject(new BodyError(400, 'bad_json')); }
    });
    req.on('error', () => reject(new BodyError(400, 'bad_request')));
  });
}

/** A one-line reason for a pause, from the Windows sleep history, when we have it. */
function pauseWhy(d: AdminDeps, from: number): string | undefined {
  const r = d.powerLog.peek();
  if (!r || !r.ok) return undefined;
  const e = r.events.find((x) => Math.abs(Date.parse(x.at) - from) <= 5 * 60_000);
  if (!e) return undefined;
  const why: Record<string, string> = { battery: 'The battery reached the critical level.', application: 'A program asked Windows to sleep.', idle: 'Windows slept because nothing was using the computer.', hibernate_timeout: 'Windows moved from sleep to hibernate.', lid: 'The lid was closed.', other: '' };
  return why[e.reason] || undefined;
}

/** Every /api route. Returns an async handler: (req, res, path) → true if it answered. */
export function createApi(d: AdminDeps, sessions: AdminSessions, onSignOut: () => void, port: () => number) {
  const now = d.now ?? Date.now;
  const rate = new Map<string, { t: number; n: number }>();

  async function route(req: IncomingMessage, res: ServerResponse, path: string): Promise<boolean> {
    const method = req.method ?? 'GET';
    const secret = req.headers[ADMIN_SESSION_HEADER];
    const write = method !== 'GET' && method !== 'HEAD';

    if (write) {
      const ct = String(req.headers['content-type'] ?? '');
      if (!ct.toLowerCase().startsWith('application/json')) { sendJson(res, 415, { error: 'unsupported_type' }); return true; }
      const site = req.headers['sec-fetch-site'];
      if (!originOk(req.headers.origin, port()) || (site !== undefined && site !== 'same-origin')) { sendJson(res, 403, { error: 'forbidden' }); return true; }
    }

    if (method === 'POST' && path === '/api/session') {
      const body = await readJson(req).catch((e: BodyError) => { sendJson(res, e.status, { error: e.code }); return null; });
      if (!body) return true;
      const r = sessions.exchange(body.code);
      if (!r.ok) sendJson(res, r.status, { error: r.status === 429 ? 'too_many_tries' : 'bad_code' });
      else sendJson(res, 200, { session: r.session, expiresAt: r.expiresAt });
      return true;
    }

    if (!sessions.verify(secret)) { sendJson(res, 401, { error: 'session_expired' }); return true; }
    const key = String(secret);
    const t = now(), rl = rate.get(key);
    if (!rl || t - rl.t >= 1000) rate.set(key, { t, n: 1 });
    else if (++rl.n > ADMIN_REQ_PER_SEC) { sendJson(res, 429, { error: 'slow_down' }); return true; }

    const known = ['/api/overview', '/api/clients', '/api/security', '/api/tunnel', '/api/diagnose', '/api/power-history', '/api/timeline', '/api/usage', '/api/logs', '/api/update', '/api/sessions', '/api/battery-policy'];
    const posts = ['/api/diagnostics/bundle', '/api/probe', '/api/pairing', '/api/confirm', '/api/pairing/rotate', '/api/awake/lid', '/api/signout'];
    if (method === 'GET' && known.includes(path)) return get(path, res, req);
    if (method === 'POST' && posts.includes(path)) return post(path, req, res);
    if (known.includes(path) || posts.includes(path)) { sendJson(res, 405, { error: 'method_not_allowed' }, { allow: known.includes(path) ? 'GET' : 'POST' }); return true; }
    return false;
  }

  async function runDiagnose() {
    const rel = d.relay?.() ?? null;
    const tun = d.tunnel(), host = (() => { try { return tun.url ? new URL(tun.url).hostname : null; } catch { return null; } })();
    const dns = !host ? 'skipped' : (await Promise.race([d.dns(host), new Promise<boolean>((r) => setTimeout(() => r(false), 5000).unref?.())]).catch(() => false)) ? 'ok' : 'fail';
    const st = d.stats.sample(), g = d.guard.snapshot(), pause = d.timeline.pauses()[0] ?? null;
    const out = diagnose({
      version: d.version.package, startedAt: d.startedAt, now: now(), tunnel: tun, dns, lastPhoneHost: d.history.lastPhoneHost(), failsLastHour: g.failsLastHour, blocked: g.blocked.length,
      rotatedSinceStart: d.rotatedSinceStart(), relay: rel ? { host: new URL(rel.config.url).hostname, connected: rel.connected } : null, awake: d.awake.status(), battery: st.battery, charging: st.charging, pause, pauseReason: pause ? pauseWhy(d, pause.from) : undefined,
    });
    return { ...out, ranAt: now() };
  }

  let usageCache: { at: number; days: unknown } | null = null;

  async function get(path: string, res: ServerResponse, req: IncomingMessage): Promise<boolean> {
    switch (path) {
      case '/api/overview': sendJson(res, 200, buildSnapshot(d, sessions.idleLeftS())); return true;
      case '/api/clients': sendJson(res, 200, { phones: d.registry.list().map((c) => ({ ip: maskIp(c.ip), host: c.host, since: c.since, lastSeen: c.lastSeen })) }); return true;
      case '/api/security': {
        const g = d.guard.snapshot();
        sendJson(res, 200, { alarm: g.alarm, failsLastHour: g.failsLastHour, blocked: g.blocked.map((b) => ({ ip: maskIp(b.ip), secondsLeft: b.secondsLeft })), recent: g.recent.map((r) => ({ ip: maskIp(r.ip), count: r.count })), rules: { failLimit: 5, blockMinutes: 60, alarmLimit: 50 } });
        return true;
      }
      case '/api/tunnel': {
        const tun = d.tunnel(), h = d.history.snapshot();
        sendJson(res, 200, { url: tun.url, healthy: tun.healthy, addresses: h.addresses, lastPhone: h.lastPhone ? { host: h.lastPhone.host, at: h.lastPhone.at } : null, corrupt: h.corrupt, since: h.since });
        return true;
      }
      case '/api/diagnose': sendJson(res, 200, await runDiagnose()); return true;
      case '/api/power-history': {
        const r = await d.powerLog.get();
        sendJson(res, 200, r.ok ? { ok: true, events: r.events, at: r.at } : { ok: false, error: r.error, at: r.at });
        return true;
      }
      case '/api/timeline': sendJson(res, 200, { cells: d.timeline.cells(), cpu: d.timeline.series('cpu'), mem: d.timeline.series('mem'), batt: d.timeline.series('batt'), phones: d.timeline.series('ph'), pauses: d.timeline.pauses().slice(0, 10) }); return true;
      case '/api/usage': {
        // usageDays reads every session file, so it is cached for 30 s and only runs when the screen asks
        if (!usageCache || now() - usageCache.at > 30_000) usageCache = { at: now(), days: d.usage() };
        sendJson(res, 200, { days: usageCache.days, at: usageCache.at });
        return true;
      }
      case '/api/logs': {
        if (!d.logFile) { sendJson(res, 200, { lines: [], truncated: false, missing: true }); return true; }
        const q = new URL(req.url ?? '/', 'http://x').searchParams;
        sendJson(res, 200, tailLog(d.logFile, { lines: Number(q.get('lines')), q: q.get('q') ?? '' }));
        return true;
      }
      case '/api/update': {
        if (!d.update) { sendJson(res, 200, { available: false, supported: false }); return true; }
        try {
          const u = await d.update();
          sendJson(res, 200, { supported: true, available: u.behind > 0, behind: u.behind, current: u.current, latest: u.latest ?? null, commits: u.commits.slice(0, 5).map((c) => ({ sha: c.sha, subject: String(c.subject).slice(0, 120) })), dirty: u.dirty });
        } catch { sendJson(res, 200, { supported: true, available: false, error: 'check_failed' }); }
        return true;
      }
      case '/api/sessions': {
        const list = d.sessionList().slice().sort((a, b) => String(b.updatedAt).localeCompare(String(a.updatedAt))).slice(0, 100);
        sendJson(res, 200, { sessions: list.map((s) => ({ id: s.id, title: String(s.title ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ').slice(0, 80), project: String(s.project ?? '').slice(0, 60), cli: String(s.cli ?? '').slice(0, 24), state: s.state, branch: s.branch ? String(s.branch).slice(0, 60) : null, added: s.added, removed: s.removed, updatedAt: s.updatedAt, waiting: (s.pending ?? []).length })) });
        return true;
      }
      case '/api/battery-policy': {
        const r = d.batteryPolicy ? await d.batteryPolicy.get() : { ok: false as const, error: 'unsupported', at: now() };
        sendJson(res, 200, r);
        return true;
      }
    }
    return false;
  }

  async function post(path: string, req: IncomingMessage, res: ServerResponse): Promise<boolean> {
    const body = await readJson(req).catch((e: BodyError) => { sendJson(res, e.status, { error: e.code }); return null; });
    if (!body) return true;
    switch (path) {
      case '/api/diagnostics/bundle': {
        const secrets = [d.config.token, d.config.machineId, ...(d.relay ? [d.relay().config.key] : [])];
        const snap = buildSnapshot(d, sessions.idleLeftS());
        const power = d.powerLog.peek();
        const log = d.logFile ? tailLog(d.logFile, { lines: 300 }).lines.map((l) => redactText(l.text, secrets)) : [];
        const bundle = {
          kind: 'rc-diagnostics', madeAt: new Date(now()).toISOString(),
          note: 'Secrets were removed by comparing with the real values. Phone IP addresses are shortened. Read it before you share it.',
          rc: snap.rc, computer: snap.computer, config: safeConfig(d.config),
          overview: { tunnel: snap.tunnel, awake: snap.awake, battery: snap.battery, stats: snap.stats, phones: snap.phones, guard: snap.guard, sessionCount: snap.sessionCount },
          diagnose: await runDiagnose(), addresses: d.history.snapshot().addresses, pauses: d.timeline.pauses().slice(0, 10),
          power: power ? (power.ok ? { events: power.events.slice(0, 20) } : { error: power.error }) : null, log,
        };
        d.log('[rc] admin: diagnostics bundle made');
        sendJson(res, 200, JSON.parse(redactText(JSON.stringify(bundle), secrets)));
        return true;
      }
      case '/api/signout': sessions.end(); onSignOut(); sendJson(res, 200, { ok: true }); return true;
      case '/api/confirm': {
        if (!(CONFIRM_ACTIONS as readonly string[]).includes(body.action)) { sendJson(res, 400, { error: 'bad_action' }); return true; }
        sendJson(res, 200, { confirmId: sessions.confirm(body.action), phones: d.registry.size });
        return true;
      }
      case '/api/probe': {
        const url = d.tunnel().url;
        if (!url) { sendJson(res, 200, { ok: false, reason: 'no_tunnel' }); return true; }
        const t0 = Date.now();
        try {
          const r = await (d.fetchFn ?? fetch)(`${url}/healthz`, { signal: AbortSignal.timeout(5000) });
          sendJson(res, 200, { ok: r.ok && (await r.text()) === 'ok', ms: Date.now() - t0, status: r.status });
        } catch { sendJson(res, 200, { ok: false, reason: 'no_answer', ms: Date.now() - t0 }); }
        return true;
      }
      case '/api/pairing': {
        const url = d.tunnel().url, relay = d.relay?.() ?? null;
        if (!url && !relay?.connected) { sendJson(res, 200, { down: true, why: 'The tunnel is not set up yet. Run rc status to see why.' }); return true; }
        const payload = asciiJson(pairPayload(d.config, url, relay?.config, d.pairing?.()));
        sendJson(res, 200, { matrix: qrMatrix(payload), payload, address: new URL(url ?? relay!.config.url).hostname, name: d.config.name, tunnelHealthy: d.tunnel().healthy || !!relay?.connected, revealMs: PAIR_REVEAL_MS }, { pragma: 'no-cache' });
        return true;
      }
      case '/api/pairing/rotate': {
        if (!sessions.consume(body.confirmId, 'rotate')) { sendJson(res, 403, { error: 'confirm_needed' }); return true; }
        try {
          const n = await d.rotateToken();
          d.log(`[rc] admin: token rotated (${n} phone${n === 1 ? '' : 's'} disconnected)`);
          d.bus.changed();
          sendJson(res, 200, { disconnected: n });
        } catch (e: any) {
          sendJson(res, 500, { error: 'rotate_failed', message: 'The new token could not be saved, so the old one still works.' });
        }
        return true;
      }
      case '/api/awake/lid': {
        if (typeof body.on !== 'boolean') { sendJson(res, 400, { error: 'bad_request' }); return true; }
        if (!body.on && !sessions.consume(body.confirmId, 'lid-off')) { sendJson(res, 403, { error: 'confirm_needed' }); return true; }
        await d.applyLid(body.on);
        d.log(`[rc] admin: close-lid protection turned ${body.on ? 'on' : 'off'}`);
        sendJson(res, 200, d.awake.status());
        return true;
      }
    }
    return false;
  }

  return route;
}
