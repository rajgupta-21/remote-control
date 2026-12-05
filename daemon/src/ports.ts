// Dev servers running on the laptop: listening TCP ports → process → folder → framework.
import { execFile } from 'node:child_process';
import { EventEmitter } from 'node:events';
import { readFileSync, readlinkSync } from 'node:fs';
import { request } from 'node:http';
import { join, sep } from 'node:path';
import type { OsKind } from './types/index.ts';

export type Listener = { port: number; pid: number; process: string };
export type DevServer = { port: number; pid?: number; process: string; cwd?: string; project?: string; framework?: string; fromTerminal: boolean; termId?: string };

const uniq = (l: Listener[]) => [...new Map(l.map((x) => [x.port, x])).values()];

export function parseLsof(text: string): Listener[] {
  const out: Listener[] = [];
  for (const line of text.split('\n').slice(1)) {
    const f = line.trim().split(/\s+/);
    const m = line.match(/:(\d+) \(LISTEN\)/);
    if (f.length < 9 || !m) continue;
    out.push({ port: Number(m[1]), pid: Number(f[1]), process: f[0] });
  }
  return uniq(out);
}

export function parseSs(text: string): Listener[] {
  const out: Listener[] = [];
  for (const line of text.split('\n')) {
    const f = line.trim().split(/\s+/);
    if (f.length < 4) continue;
    const port = Number(f[3].slice(f[3].lastIndexOf(':') + 1));
    if (!port) continue;
    const u = line.match(/users:\(\("(.*?)",pid=(\d+)/);
    out.push({ port, pid: u ? Number(u[2]) : 0, process: u ? u[1] : '' });
  }
  return uniq(out);
}

export function parseWinNet(json: string): Listener[] {
  if (!json.trim()) return [];
  const v = JSON.parse(json);
  return uniq((Array.isArray(v) ? v : [v]).map((r: any) => ({ port: Number(r.LocalPort), pid: Number(r.OwningProcess), process: String(r.ProcessName ?? '') })));
}

const FRAMEWORKS: [string, string][] = [
  ['next', 'next'], ['nuxt', 'nuxt'], ['astro', 'astro'], ['@remix-run/dev', 'remix'], ['@sveltejs/kit', 'sveltekit'],
  ['@angular/core', 'angular'], ['vite', 'vite'], ['svelte', 'svelte'], ['express', 'express'],
];

export function guessFramework(dir: string): string | undefined {
  try {
    const pkg = JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8'));
    const deps = { ...pkg.dependencies, ...pkg.devDependencies };
    return FRAMEWORKS.find(([d]) => d in deps)?.[1];
  } catch {
    return undefined;
  }
}

function run(cmd: string, args: string[]): Promise<string> {
  return new Promise((res, rej) => execFile(cmd, args, { timeout: 5000, maxBuffer: 4 * 1024 * 1024 }, (e, out) => (e && !String(out) ? rej(e) : res(String(out)))));
}

export async function listListeners(os: OsKind): Promise<Listener[]> {
  if (os === 'mac') return parseLsof(await run('lsof', ['-nP', '-iTCP', '-sTCP:LISTEN']));
  if (os === 'windows') {
    return parseWinNet(await run('powershell.exe', ['-NoProfile', '-Command',
      'Get-NetTCPConnection -State Listen | ForEach-Object { [pscustomobject]@{LocalPort=$_.LocalPort;OwningProcess=$_.OwningProcess;ProcessName=(Get-Process -Id $_.OwningProcess -ErrorAction SilentlyContinue).ProcessName} } | ConvertTo-Json -Compress']));
  }
  return parseSs(await run('ss', ['-ltnpH']));
}

export async function parentOf(pid: number, os: OsKind): Promise<number | undefined> {
  if (os === 'windows' || !pid) return undefined;
  try { return Number((await run('ps', ['-o', 'ppid=', '-p', String(pid)])).trim()) || undefined; } catch { return undefined; }
}

export async function cwdOf(pid: number, os: OsKind): Promise<string | undefined> {
  if (!pid) return undefined;
  try {
    if (os === 'mac') return (await run('lsof', ['-a', '-p', String(pid), '-d', 'cwd', '-Fn'])).split('\n').find((l) => l.startsWith('n'))?.slice(1);
    if (os === 'windows') return undefined;
    return readlinkSync(`/proc/${pid}/cwd`);
  } catch {
    return undefined;
  }
}

/** Any HTTP answer on 127.0.0.1 within 500 ms. */
export function answersHttp(port: number): Promise<boolean> {
  return new Promise((res) => {
    const r = request({ host: '127.0.0.1', port, path: '/', method: 'HEAD', timeout: 500 }, (resp) => { resp.resume(); res(true); });
    r.on('timeout', () => { r.destroy(); res(false); });
    r.on('error', () => res(false));
    r.end();
  });
}

const DEV_RUNTIME = /^(node|bun|deno|python\d*(\.\d+)?|ruby|php|java|go|dotnet|next-server|vite|esbuild|uvicorn|gunicorn|rails)\b/i;
const inside = (dir: string, roots: string[]) => roots.find((r) => dir === r || dir.startsWith(r.endsWith(sep) ? r : r + sep));

type PollerDeps = {
  list: () => Promise<Listener[]>;
  cwdOf: (pid: number) => Promise<string | undefined>;
  projects: () => string[];
  /** Processes we started in our terminals (shell pids); a listener descending from one is "from terminal". */
  terminalPids: () => number[];
  parentOf: (pid: number) => Promise<number | undefined>;
  termIdOf?: (shellPid: number) => string | undefined;
  probe?: (port: number) => Promise<boolean>;
  log?: (m: string) => void;
};

export class DevServerPoller extends EventEmitter {
  current: DevServer[] = [];
  private logged = false;
  private timer?: NodeJS.Timeout;
  private readonly o: PollerDeps;

  constructor(o: PollerDeps) {
    super();
    this.o = o;
  }

  async poll(): Promise<void> {
    let ls: Listener[];
    try {
      ls = await this.o.list();
    } catch (e: any) {
      if (!this.logged) { this.logged = true; this.o.log?.(`dev-server detection unavailable: ${e?.message ?? e}`); }
      ls = [];
    }
    const probe = this.o.probe ?? answersHttp;
    const out: DevServer[] = [];
    for (const l of ls.filter((x) => x.pid !== process.pid).sort((a, b) => a.port - b.port)) {
      const cwd = await this.o.cwdOf(l.pid);
      const project = cwd ? inside(cwd, this.o.projects()) : undefined;
      const root = await this.descendsFrom(l.pid, new Set(this.o.terminalPids()));
      const fromTerminal = root !== undefined;
      // A project folder alone isn't enough (adb, debuggers, databases live there too): it must also answer HTTP.
      if (!fromTerminal && !((project || DEV_RUNTIME.test(l.process)) && (await probe(l.port)))) continue;
      out.push({ port: l.port, pid: l.pid || undefined, process: l.process, cwd, project, framework: cwd ? guessFramework(cwd) : undefined, fromTerminal, ...(root !== undefined && this.o.termIdOf?.(root) ? { termId: this.o.termIdOf(root) } : {}) });
    }
    const changed = JSON.stringify(out) !== JSON.stringify(this.current);
    this.current = out;
    if (changed) this.emit('change', out);
  }

  /** The terminal shell pid this process descends from, if any. */
  private async descendsFrom(pid: number, roots: Set<number>): Promise<number | undefined> {
    if (!roots.size || !pid) return undefined;
    let p: number | undefined = pid;
    for (let i = 0; i < 12 && p && p > 1; i++) {
      if (roots.has(p)) return p;
      p = await this.o.parentOf(p);
    }
    return undefined;
  }

  /** Poll every [ms] while [active] says a phone is connected. */
  start(ms: number, active: () => boolean): void {
    this.timer = setInterval(() => { if (active()) this.poll().catch(() => {}); }, ms);
    this.timer.unref();
  }

  stop(): void {
    if (this.timer) clearInterval(this.timer);
  }
}
