import { chmodSync, existsSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

export type Sample = { t: number; cpu: number; mem: number; batt?: number; chg?: boolean; up: 0 | 1; ph: number };
export type Pause = { from: number; to: number };

const FILE = 'timeline.json';
const KEEP_MS = 24 * 3600_000;
const GAP_MS = 150_000;
const BUCKET_MS = 30 * 60_000;
const SAVE_EVERY_MS = 55_000; // about once a minute, so after a crash the gap still starts within a minute of the real stop

/**
 * One small sample a minute (CPU, memory, battery, tunnel up, phones). The last 24 hours are kept in memory and saved to disk
 * now and then, so a gap between two samples means "rc did not run" (the computer slept or rc stopped).
 */
export class Timeline {
  private samples: Sample[] = [];
  private timer: ReturnType<typeof setInterval> | null = null;
  private lastSave = 0;
  private readonly file: string;
  private readonly now: () => number;

  constructor(home: string, now: () => number = Date.now) {
    this.file = join(home, FILE);
    this.now = now;
    try {
      if (existsSync(this.file)) {
        const d = JSON.parse(readFileSync(this.file, 'utf8')) as { samples?: Sample[] };
        this.samples = (Array.isArray(d.samples) ? d.samples : []).filter((s) => s && Number.isFinite(s.t)).sort((a, b) => a.t - b.t);
      }
    } catch { this.samples = []; }
    this.trim();
  }

  private trim(): void {
    const cut = this.now() - KEEP_MS;
    while (this.samples.length && this.samples[0]!.t < cut) this.samples.shift();
  }

  record(s: Omit<Sample, 't'>): void {
    this.samples.push({ t: this.now(), ...s });
    this.trim();
    if (this.now() - this.lastSave > SAVE_EVERY_MS) this.save();
  }

  /** Starts sampling every [everyMs] with [take]. The timer never keeps the process alive. */
  start(take: () => Omit<Sample, 't'>, everyMs = 60_000): void {
    if (this.timer) return;
    try { this.record(take()); } catch { /* skip one */ }
    this.timer = setInterval(() => { try { this.record(take()); } catch { /* skip one */ } }, everyMs);
    this.timer.unref?.();
  }

  stop(): void {
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
    this.save();
  }

  save(): void {
    this.lastSave = this.now();
    try {
      const tmp = `${this.file}.tmp`;
      writeFileSync(tmp, JSON.stringify({ samples: this.samples }), { mode: 0o600 });
      chmodSync(tmp, 0o600);
      renameSync(tmp, this.file);
    } catch { /* a missing history is not worth a crash */ }
  }

  /** 48 half-hour cells, oldest first: m = reachable, x = rc ran but the tunnel was down, z = no samples (rc did not run). */
  cells(): string {
    const end = Math.ceil(this.now() / BUCKET_MS) * BUCKET_MS;
    const out: string[] = [];
    for (let i = 47; i >= 0; i--) {
      const a = end - (i + 1) * BUCKET_MS, b = a + BUCKET_MS;
      const inB = this.samples.filter((s) => s.t >= a && s.t < b);
      out.push(inB.length === 0 ? 'z' : inB.some((s) => s.up === 1) ? 'm' : 'x');
    }
    return out.join('');
  }

  /** [n] averages of a numeric field over the last 24 hours (null where nothing was sampled). */
  series(key: 'cpu' | 'mem' | 'batt' | 'ph', n = 24): (number | null)[] {
    const span = KEEP_MS / n, end = this.now();
    const out: (number | null)[] = [];
    for (let i = n - 1; i >= 0; i--) {
      const a = end - (i + 1) * span, b = a + span;
      const v = this.samples.filter((s) => s.t >= a && s.t < b && typeof s[key] === 'number').map((s) => s[key] as number);
      out.push(v.length ? Math.round(v.reduce((x, y) => x + y, 0) / v.length) : null);
    }
    return out;
  }

  /** Gaps longer than 2.5 minutes between samples, newest first. */
  pauses(): Pause[] {
    const out: Pause[] = [];
    for (let i = 1; i < this.samples.length; i++) {
      const a = this.samples[i - 1]!.t, b = this.samples[i]!.t;
      if (b - a > GAP_MS) out.push({ from: a, to: b });
    }
    return out.reverse();
  }

  size(): number { return this.samples.length; }
}
