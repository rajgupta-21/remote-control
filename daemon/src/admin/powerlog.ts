import { execFile } from 'node:child_process';

import { POWERLOG_CACHE_MS, POWERLOG_DAYS, POWERLOG_FAIL_CACHE_MS, POWERLOG_MAX_BYTES, POWERLOG_MAX_EVENTS, POWERLOG_TIMEOUT_MS } from '../constants/index.ts';
import type { OsKind } from '../types/index.ts';

export type SleepReason = 'battery' | 'application' | 'idle' | 'hibernate_timeout' | 'lid' | 'other';
export type PowerEvent = { at: string; reason: SleepReason; /** critical-battery event seen just before the sleep */ criticalBattery?: boolean; wokeAt?: string; durationMin?: number };
export type PowerError = 'unavailable' | 'timeout' | 'too-large' | 'failed' | 'no-permission' | 'parse' | 'unsupported';
export type PowerResult = { ok: true; events: PowerEvent[]; at: number } | { ok: false; error: PowerError; at: number };
export type RunResult = { kind: 'ok'; stdout: string } | { kind: Exclude<PowerError, 'parse' | 'unsupported'> };
export type Runner = (cmd: string, args: string[]) => Promise<RunResult>;

const WSL_PS = '/mnt/c/Windows/System32/WindowsPowerShell/v1.0/powershell.exe';
export const WSL_POWERCFG = '/mnt/c/Windows/System32/powercfg.exe';

/** Fixed script: no value from a request ever goes into it. Reads the System log for the last POWERLOG_DAYS days. */
export function windowsScript(days = POWERLOG_DAYS, max = POWERLOG_MAX_EVENTS): string {
  return [
    `$s=(Get-Date).AddDays(-${Math.floor(days)}).ToUniversalTime()`,
    "$f=@(@{LogName='System';ProviderName='Microsoft-Windows-Kernel-Power';Id=42,524;StartTime=$s},@{LogName='System';ProviderName='Microsoft-Windows-Power-Troubleshooter';Id=1;StartTime=$s})",
    `$e=Get-WinEvent -FilterHashtable $f -MaxEvents ${Math.floor(max)} -ErrorAction SilentlyContinue`,
    "if(-not $e){'[]'}else{$e|ForEach-Object{[pscustomobject]@{t=$_.TimeCreated.ToUniversalTime().ToString('o');id=$_.Id;p=$_.ProviderName;m=$_.Message}}|ConvertTo-Json -Compress}",
  ].join(';');
}

const REASONS: [RegExp, SleepReason][] = [
  [/battery/i, 'battery'], [/application api/i, 'application'], [/system idle/i, 'idle'], [/hibernate from sleep/i, 'hibernate_timeout'], [/\blid\b|button/i, 'lid'],
];

/** "Sleep Reason: Battery" in the English message. Other languages give `other` (the numeric code is not verified, so it is not used). */
export function sleepReason(msg: string): SleepReason {
  const m = /Sleep Reason:\s*(.+)/i.exec(msg);
  if (!m) return 'other';
  for (const [re, r] of REASONS) if (re.test(m[1]!)) return r;
  return 'other';
}

/** The two times in a wake event's text ("Sleep Time: ?2026?-?12?-?27T14:58:57Z Wake Time: ..."). The text has odd marks between digits, so only digits are read. */
export function wakeTimes(msg: string): { sleep: number; wake: number } | null {
  const pick = (label: string) => {
    const i = msg.indexOf(label);
    if (i < 0) return NaN;
    const m = /(\d{4})\D+(\d{2})\D+(\d{2})T(\d{2}):(\d{2}):(\d{2})/.exec(msg.slice(i, i + 80));
    return m ? Date.UTC(+m[1]!, +m[2]! - 1, +m[3]!, +m[4]!, +m[5]!, +m[6]!) : NaN;
  };
  const sleep = pick('Sleep Time'), wake = pick('Wake Time');
  return Number.isFinite(sleep) && Number.isFinite(wake) ? { sleep, wake } : null;
}

type Raw = { t?: unknown; id?: unknown; p?: unknown; m?: unknown };

/** The powershell JSON → sleep events, newest first. Returns null if the text is not what we expect. */
export function parseWindowsEvents(stdout: string): PowerEvent[] | null {
  let data: unknown;
  try { data = JSON.parse(stdout.replace(/^\uFEFF/, '').trim() || '[]'); } catch { return null; }
  const list: Raw[] = Array.isArray(data) ? data : data && typeof data === 'object' ? [data as Raw] : [];
  const sleeps: { at: number; reason: SleepReason }[] = [];
  const crit: number[] = [];
  const wakes: { sleep: number; wake: number }[] = [];
  for (const e of list) {
    const at = Date.parse(String(e.t ?? ''));
    if (!Number.isFinite(at) || typeof e.id !== 'number') continue;
    const msg = String(e.m ?? '');
    if (e.id === 42 && e.p === 'Microsoft-Windows-Kernel-Power') sleeps.push({ at, reason: sleepReason(msg) });
    else if (e.id === 524 && e.p === 'Microsoft-Windows-Kernel-Power') crit.push(at);
    else if (e.id === 1 && e.p === 'Microsoft-Windows-Power-Troubleshooter') { const w = wakeTimes(msg); if (w) wakes.push(w); }
  }
  const out = sleeps.map((s): PowerEvent => {
    const ev: PowerEvent = { at: new Date(s.at).toISOString(), reason: s.reason };
    if (crit.some((c) => s.at - c >= 0 && s.at - c <= 15_000)) ev.criticalBattery = true;
    const w = wakes.find((x) => Math.abs(x.sleep - s.at) <= 15_000);
    if (w) { ev.wokeAt = new Date(w.wake).toISOString(); ev.durationMin = Math.max(0, Math.round((w.wake - s.at) / 60_000)); }
    return ev;
  });
  return out.sort((a, b) => b.at.localeCompare(a.at)).slice(0, POWERLOG_MAX_EVENTS);
}

/** Real command runner: timeout, output cap, and a typed reason instead of a stack trace. */
export const realRunner: Runner = (cmd, args) =>
  new Promise((resolve) => {
    execFile(cmd, args, { timeout: POWERLOG_TIMEOUT_MS, maxBuffer: POWERLOG_MAX_BYTES, windowsHide: true, encoding: 'utf8' }, (err, stdout, stderr) => {
      if (!err) return resolve({ kind: 'ok', stdout: String(stdout) });
      const e = err as NodeJS.ErrnoException & { killed?: boolean; signal?: string };
      if (e.code === 'ENOENT') return resolve({ kind: 'unavailable' });
      if (e.code === 'ERR_CHILD_PROCESS_STDIO_MAXBUFFER') return resolve({ kind: 'too-large' });
      if (e.killed || e.signal) return resolve({ kind: 'timeout' });
      resolve({ kind: /Access is denied|UnauthorizedAccess|not authorized/i.test(String(stderr)) ? 'no-permission' : 'failed' });
    });
  });

/** Sleep and wake history. One command at a time, cached, and only started when asked. */
export class PowerLog {
  private cache: PowerResult | null = null;
  private inflight: Promise<PowerResult> | null = null;
  private readonly os: OsKind;
  private readonly run: Runner;
  private readonly now: () => number;

  constructor(os: OsKind, run: Runner = realRunner, now: () => number = Date.now) {
    this.os = os;
    this.run = run;
    this.now = now;
  }

  /** The last answer, if any, without starting a command. */
  peek(): PowerResult | null { return this.cache; }

  get(): Promise<PowerResult> {
    const c = this.cache;
    if (c && this.now() - c.at < (c.ok ? POWERLOG_CACHE_MS : POWERLOG_FAIL_CACHE_MS)) return Promise.resolve(c);
    if (this.inflight) return this.inflight;
    this.inflight = this.load().then((r) => { this.cache = r; return r; }).finally(() => { this.inflight = null; });
    return this.inflight;
  }

  private async load(): Promise<PowerResult> {
    const at = this.now();
    if (this.os !== 'wsl' && this.os !== 'windows') return { ok: false, error: 'unsupported', at };
    const ps = this.os === 'wsl' ? WSL_PS : 'powershell.exe';
    const r = await this.run(ps, ['-NoProfile', '-NonInteractive', '-Command', windowsScript()]);
    if (r.kind !== 'ok') return { ok: false, error: r.kind, at };
    const events = parseWindowsEvents(r.stdout);
    return events ? { ok: true, events, at } : { ok: false, error: 'parse', at };
  }
}
