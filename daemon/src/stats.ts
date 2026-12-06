// Computer health for the phone's dashboard: CPU %, memory %, battery, uptime. Cheap to call; battery is cached.
import { execFile } from 'node:child_process';
import { readFileSync, readdirSync } from 'node:fs';
import { cpus, freemem, totalmem, uptime } from 'node:os';
import type { OsKind } from './types/index.ts';

export type MachineStats = { cpu: number; mem: number; battery?: number; charging?: boolean; uptimeS: number };

/** `pmset -g batt` → percent and charging. */
export function parsePmsetBatt(out: string): { battery?: number; charging?: boolean } {
  const m = out.match(/(\d+)%;\s*([a-zA-Z ]+);/);
  if (!m) return {};
  return { battery: Number(m[1]), charging: /charging|charged|finishing/i.test(m[2]) && !/discharging/i.test(m[2]) };
}

function cpuTimes() {
  let idle = 0, total = 0;
  for (const c of cpus()) { const t = c.times; idle += t.idle; total += t.user + t.nice + t.sys + t.irq + t.idle; }
  return { idle, total };
}

export class StatsSampler {
  private last = cpuTimes();
  private cpu = 0;
  private batt: { battery?: number; charging?: boolean } = {};
  private battAt = 0;
  private readonly os: OsKind;

  constructor(os: OsKind) { this.os = os; }

  /** CPU since the previous call (first call: since start), memory now, battery refreshed at most every 60 s. */
  sample(): MachineStats {
    const now = cpuTimes();
    const dt = now.total - this.last.total;
    if (dt > 0) this.cpu = Math.round(100 * (1 - (now.idle - this.last.idle) / dt));
    this.last = now;
    if (Date.now() - this.battAt > 60_000) { this.battAt = Date.now(); void this.readBattery(); }
    return { cpu: this.cpu, mem: Math.round(100 * (1 - freemem() / totalmem())), uptimeS: Math.round(uptime()), ...this.batt };
  }

  private async readBattery(): Promise<void> {
    try {
      if (this.os === 'mac') {
        const out = await new Promise<string>((res) => execFile('pmset', ['-g', 'batt'], { timeout: 3_000 }, (_e, o) => res(String(o ?? ''))));
        this.batt = parsePmsetBatt(out);
      } else if (this.os === 'linux' || this.os === 'wsl') {
        const dir = '/sys/class/power_supply';
        const bat = readdirSync(dir).find((d) => d.startsWith('BAT'));
        if (bat) this.batt = { battery: Number(readFileSync(`${dir}/${bat}/capacity`, 'utf8').trim()), charging: readFileSync(`${dir}/${bat}/status`, 'utf8').trim() !== 'Discharging' };
      }
    } catch { /* no battery info */ }
  }
}
