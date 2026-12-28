import { WSL_POWERCFG } from './powerlog.ts';
import type { OsKind } from '../types/index.ts';
import type { Runner } from './powerlog.ts';
import { realRunner } from './powerlog.ts';

/** What Windows does at low and critical battery, read from `powercfg /query` (read-only). Levels are percentages. */
export type BatteryPolicy = { criticalLevel: number | null; criticalAction: 'nothing' | 'sleep' | 'hibernate' | 'shutdown' | null; onBattery: true };
export type BatteryPolicyResult = { ok: true; policy: BatteryPolicy; at: number } | { ok: false; error: string; at: number };

const LEVEL_GUID = '9a66d8d7-4ff7-4ef9-b5a2-5a326ca2a469';
const ACTION_GUID = '637ea02f-bbcb-4015-8e2c-a1c7b9c0b546';
const ACTIONS = ['nothing', 'sleep', 'hibernate', 'shutdown'] as const;

/** The "on battery" (DC) value of one setting. Settings are found by GUID, never by their (translated) names. */
function dcValue(text: string, guid: string): number | null {
  const i = text.toLowerCase().indexOf(`power setting guid: ${guid}`);
  if (i < 0) return null;
  const rest = text.slice(i + 10);
  const end = rest.toLowerCase().indexOf('power setting guid:');
  const block = end >= 0 ? rest.slice(0, end) : rest;
  const hex = [...block.matchAll(/0x([0-9a-f]{8})/gi)].map((m) => parseInt(m[1]!, 16));
  // a setting ends with its AC value and then its DC (battery) value
  return hex.length >= 2 ? hex[hex.length - 1]! : null;
}

export function parsePowercfg(stdout: string): BatteryPolicy | null {
  const level = dcValue(stdout, LEVEL_GUID);
  const action = dcValue(stdout, ACTION_GUID);
  if (level === null && action === null) return null;
  return { criticalLevel: level !== null && level <= 100 ? level : null, criticalAction: action !== null && action < ACTIONS.length ? ACTIONS[action]! : null, onBattery: true };
}

export class CriticalBattery {
  private cache: BatteryPolicyResult | null = null;
  private inflight: Promise<BatteryPolicyResult> | null = null;
  private readonly os: OsKind;
  private readonly run: Runner;
  private readonly now: () => number;

  constructor(os: OsKind, run: Runner = realRunner, now: () => number = Date.now) { this.os = os; this.run = run; this.now = now; }

  get(): Promise<BatteryPolicyResult> {
    const c = this.cache;
    if (c && this.now() - c.at < (c.ok ? 60_000 : 10_000)) return Promise.resolve(c);
    return (this.inflight ??= this.load().then((r) => { this.cache = r; return r; }).finally(() => { this.inflight = null; }));
  }

  private async load(): Promise<BatteryPolicyResult> {
    const at = this.now();
    if (this.os !== 'wsl' && this.os !== 'windows') return { ok: false, error: 'unsupported', at };
    const r = await this.run(this.os === 'wsl' ? WSL_POWERCFG : 'powercfg.exe', ['/query', 'SCHEME_CURRENT', 'SUB_BATTERY']);
    if (r.kind !== 'ok') return { ok: false, error: r.kind, at };
    const policy = parsePowercfg(r.stdout);
    return policy ? { ok: true, policy, at } : { ok: false, error: 'parse', at };
  }
}
