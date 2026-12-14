// Docker containers and compose projects, driven through the `docker` CLI with JSON output (no Engine socket, no npm deps).
// docker is a real executable on every OS, so it is spawned without a shell: an argument is never re-parsed. Every value
// from the phone is still checked against a strict pattern before it reaches an argv.
import { spawn } from 'node:child_process';
import { EventEmitter } from 'node:events';
import { randomBytes, randomUUID } from 'node:crypto';
import { existsSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { basename, dirname, join, relative, sep } from 'node:path';
import { BadRequest, ConflictError, NotFound, RcError } from './errors.ts';
import { safeResolve } from './files.ts';
import {
  DOCKER_ACTION_TIMEOUT_MS, DOCKER_DF_CACHE_MS, DOCKER_JOB_KEEP_MS, DOCKER_JOB_TIMEOUT_MS, DOCKER_LOGS_FLUSH_MS, DOCKER_LOGS_IDLE_MS,
  DOCKER_LOGS_MAX, DOCKER_QUERY_TIMEOUT_MS, DOCKER_STATE_CACHE_MS,
} from './constants/index.ts';
import type { OsKind } from './types/index.ts';

export type RunResult = { code: number; stdout: string; stderr: string; timedOut?: boolean };
/** Runs `docker <args>` once. Rejects only when docker can't be started (ENOENT); a failing command resolves with its code. */
export type DockerRun = (args: string[], o?: { cwd?: string; timeoutMs?: number; onLine?: (line: string) => void }) => Promise<RunResult>;
/** Runs `docker <args>` and hands over output lines until it exits or is stopped (log streams). */
export type DockerStream = (args: string[], o: { onLine: (line: string, err: boolean) => void; onExit: (code: number | null, error?: string) => void }) => { stop(): void };

export type DockerState = { state: 'ok' | 'not_running' | 'not_installed'; version?: string; message?: string; compose: boolean };
export type Port = { ip: string; hostPort: number; containerPort: number; proto: string };
export type Kind = 'postgres' | 'redis' | 'mysql' | 'mongo';
export type Container = {
  id: string; name: string; image: string; state: string; status: string; health?: string; exitCode?: number; restarts: number;
  ports: Port[]; createdAt: string; startedAt?: string; finishedAt?: string;
  project?: string; service?: string; rcProject?: string; rcMade: boolean; kind?: Kind;
};
export type ComposeProject = { name: string; status: string; configFiles: string[]; workingDir?: string; running: number; total: number };
export type ListResult = { docker: DockerState; containers: Container[]; projects: ComposeProject[] };
export type Mount = { type: string; name?: string; source?: string; destination: string; sizeBytes?: number };
export type ContainerInfo = Container & { cmd?: string; restartPolicy: string; mounts: Mount[]; env: { name: string; value?: string; masked: boolean }[] };
export type Stats = { cpu: number; memBytes: number; memLimitBytes: number; netInBytes: number; netOutBytes: number; volumeBytes?: number };
export type ContainerJob = {
  jobId: string; kind: 'create' | 'pull' | 'compose'; title: string; state: 'running' | 'done' | 'failed';
  line?: string; message?: string; containerId?: string; project?: string; startedAt: string; endedAt?: string;
};
export type LogLine = { t?: string; src?: string; text: string; err?: true };
export type CreateInput = {
  template: string; name?: string; hostPort?: number; project?: string; cwd?: string; keepData?: boolean; reachable?: boolean;
  image?: string; containerPort?: number; dataPath?: string; env?: { name: string; value: string }[]; composeFile?: string;
};

// ---- validation ----

const NAME = /^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$/;
// [registry[:port]/]path[/path...][:tag][@sha256:digest] — lowercase path components, as docker itself requires
const IMAGE = /^(?:[a-zA-Z0-9][a-zA-Z0-9.-]*(?::[0-9]{1,5})?\/)?[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*(?:\/[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*)*(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?(?:@sha256:[a-f0-9]{64})?$/;
const ENV_NAME = /^[A-Za-z_][A-Za-z0-9_]*$/;
const PROJECT = /^[a-z0-9][a-z0-9_-]{0,62}$/;
const DATA_PATH = /^\/[A-Za-z0-9._/-]{0,255}$/;
const COMPOSE_FILE = /^(?:docker-)?compose(?:[.-][A-Za-z0-9_.-]*)?\.ya?ml$/;
const SECRET = /PASSWORD|SECRET|TOKEN|KEY/i;
const ACTIONS = ['start', 'stop', 'restart'] as const;
const COMPOSE_ACTIONS = ['up', 'down', 'restart', 'pull'] as const;
const MASK = '••••••';

export const validName = (s: unknown): s is string => typeof s === 'string' && NAME.test(s);
export const validImage = (s: unknown): s is string => typeof s === 'string' && s.length <= 255 && IMAGE.test(s);
const validPort = (n: unknown): n is number => Number.isInteger(n) && (n as number) >= 1 && (n as number) <= 65535;
const idOf = (s: unknown): string => { if (!validName(s)) throw new BadRequest('not a container name or id'); return s; };
const projectOf = (s: unknown): string => { if (typeof s !== 'string' || !PROJECT.test(s)) throw new BadRequest('not a compose project name'); return s; };
const firstLine = (s: string) => s.trim().split('\n')[0]!.trim();
const zeroTime = (t: unknown) => (typeof t === 'string' && t && !t.startsWith('0001-') ? t : undefined);

// ---- templates ----

type Template = { label: string; image: string; port: number; dataPath: string; env?: (pw: string) => [string, string][]; kind: Kind };
const TEMPLATES: Record<string, Template> = {
  postgres: { label: 'Postgres', image: 'postgres:17', port: 5432, dataPath: '/var/lib/postgresql/data', kind: 'postgres', env: (pw) => [['POSTGRES_USER', 'app'], ['POSTGRES_PASSWORD', pw], ['POSTGRES_DB', 'app']] },
  redis: { label: 'Redis', image: 'redis:7', port: 6379, dataPath: '/data', kind: 'redis' },
  mysql: { label: 'MySQL', image: 'mysql:8', port: 3306, dataPath: '/var/lib/mysql', kind: 'mysql', env: (pw) => [['MYSQL_ROOT_PASSWORD', pw], ['MYSQL_DATABASE', 'app']] },
  mongo: { label: 'MongoDB', image: 'mongo:8', port: 27017, dataPath: '/data/db', kind: 'mongo', env: (pw) => [['MONGO_INITDB_ROOT_USERNAME', 'app'], ['MONGO_INITDB_ROOT_PASSWORD', pw]] },
};
const DEFAULT_PORT: Record<Kind, number> = { postgres: 5432, redis: 6379, mysql: 3306, mongo: 27017 };

/** The database an image runs, from the last part of its repository name. */
export function kindOf(image: string): Kind | undefined {
  const repo = image.split('@')[0]!.split('/').pop()!.split(':')[0]!;
  if (/^(postgres|postgis|timescaledb)/.test(repo)) return 'postgres';
  if (/^redis/.test(repo)) return 'redis';
  if (/^(mysql|mariadb)/.test(repo)) return 'mysql';
  if (/^mongo/.test(repo)) return 'mongo';
  return undefined;
}

// ---- parsing docker's text ----

/** JSON array, or one JSON object per line (older docker versions print lines). */
function jsonRows(s: string): any[] {
  const t = s.trim();
  if (!t) return [];
  if (t.startsWith('[')) { try { return JSON.parse(t); } catch { return []; } }
  return t.split('\n').flatMap((l) => { try { return [JSON.parse(l)]; } catch { return []; } });
}

const UNITS: Record<string, number> = { b: 1, kb: 1e3, mb: 1e6, gb: 1e9, tb: 1e12, kib: 1024, mib: 1024 ** 2, gib: 1024 ** 3, tib: 1024 ** 4 };
/** "37.5MiB", "1.7kB", "126B" → bytes; anything else → undefined. */
export function parseSize(s: string): number | undefined {
  const m = /^([\d.]+)\s*([a-zA-Z]+)$/.exec(s.trim());
  const u = m ? UNITS[m[2]!.toLowerCase()] : undefined;
  return m && u ? Math.round(Number(m[1]) * u) : undefined;
}
const pair = (s: unknown) => String(s ?? '').split('/').map((x) => parseSize(x) ?? 0);
export function parseStats(r: any): Stats {
  const [mem, limit] = pair(r.MemUsage);
  const [netIn, netOut] = pair(r.NetIO);
  return { cpu: Number.parseFloat(String(r.CPUPerc ?? '0')) || 0, memBytes: mem ?? 0, memLimitBytes: limit ?? 0, netInBytes: netIn ?? 0, netOutBytes: netOut ?? 0 };
}

const ANSI = /\u001b\[[0-9;?]*[A-Za-z]/g;
const STAMP = /^(\d{4}-\d\d-\d\dT[0-9:.]+(?:Z|[+-]\d\d:\d\d)?) (.*)$/;
/** One output line of `docker logs -t` (or `docker compose logs -t`, which prefixes `service-1  | `). */
export function parseLogLine(raw: string, compose: boolean): LogLine {
  let s = raw.replace(ANSI, '').replace(/\r$/, '');
  const out: LogLine = { text: '' };
  if (compose) {
    const m = /^(\S+?)\s+\|\s?(.*)$/.exec(s);
    if (m) { out.src = m[1]!.replace(/-\d+$/, ''); s = m[2]!; }
  }
  const t = STAMP.exec(s);
  if (t) { out.t = t[1]!; s = t[2]!; }
  out.text = s;
  return out;
}

/** Ports from inspect: live bindings while running, else the configured ones. IPv6 twins of an IPv4 binding are dropped. */
function portsOf(x: any): Port[] {
  const live = x?.NetworkSettings?.Ports;
  const map = live && Object.values(live).some((v) => Array.isArray(v) && v.length) ? live : x?.HostConfig?.PortBindings ?? {};
  const out: Port[] = [];
  for (const [key, binds] of Object.entries(map ?? {})) {
    const [cport, proto] = key.split('/');
    for (const b of (Array.isArray(binds) ? binds : []) as any[]) {
      const hostPort = Number(b?.HostPort);
      if (!validPort(hostPort)) continue;
      const p = { ip: String(b?.HostIp || '0.0.0.0'), hostPort, containerPort: Number(cport), proto: proto ?? 'tcp' };
      if (!out.some((o) => o.hostPort === p.hostPort && o.containerPort === p.containerPort && o.proto === p.proto)) out.push(p);
    }
  }
  return out.sort((a, b) => a.containerPort - b.containerPort);
}

function stateFromStatus(s: string): string {
  if (/\(Paused\)/.test(s)) return 'paused';
  if (/^Up/.test(s)) return 'running';
  if (/^Restarting/.test(s)) return 'restarting';
  if (/^Created/.test(s)) return 'created';
  if (/^Removal/.test(s)) return 'removing';
  if (/^Dead/.test(s)) return 'dead';
  return 'exited';
}

function toContainer(row: any, x: any): Container {
  const labels: Record<string, string> = x?.Config?.Labels ?? {};
  const image = String(x?.Config?.Image ?? row?.Image ?? '');
  const status = String(row?.Status ?? x?.State?.Status ?? '');
  const state = String(x?.State?.Status ?? row?.State ?? stateFromStatus(status));
  const exit = x?.State?.ExitCode;
  const kind = kindOf(image);
  return {
    id: String(x?.Id ?? row?.ID ?? '').slice(0, 12), name: String(x?.Name ?? row?.Names ?? '').replace(/^\//, ''), image, state, status,
    ...(x?.State?.Health?.Status ? { health: String(x.State.Health.Status) } : {}),
    ...(typeof exit === 'number' && state !== 'running' && state !== 'created' ? { exitCode: exit } : {}),
    restarts: Number(x?.RestartCount ?? 0), ports: portsOf(x),
    createdAt: String(x?.Created ?? row?.CreatedAt ?? ''),
    ...(zeroTime(x?.State?.StartedAt) ? { startedAt: zeroTime(x?.State?.StartedAt) } : {}),
    ...(zeroTime(x?.State?.FinishedAt) ? { finishedAt: zeroTime(x?.State?.FinishedAt) } : {}),
    ...(labels['com.docker.compose.project'] ? { project: labels['com.docker.compose.project'] } : {}),
    ...(labels['com.docker.compose.service'] ? { service: labels['com.docker.compose.service'] } : {}),
    ...(labels['rc.project'] ? { rcProject: labels['rc.project'] } : {}),
    rcMade: labels['rc.made'] === '1',
    ...(kind ? { kind } : {}),
  };
}

// running first, then restarting (up but broken), then stopped; newest use first within each
const rank = (c: Container) => (c.state === 'running' || c.state === 'paused' ? 2 : c.state === 'restarting' ? 1 : 0);
const lastUsed = (c: Container) => [c.startedAt ?? '', c.finishedAt ?? '', c.createdAt].sort().pop()!;
const byUse = (a: Container, b: Container) => rank(b) - rank(a) || lastUsed(b).localeCompare(lastUsed(a));

// ---- real docker ----

const OUT_CAP = 8 * 1024 * 1024;
function lineSplitter(cb: (l: string) => void) {
  let rest = '';
  return { feed: (d: string) => { const parts = (rest + d).split(/\r?\n|\r/); rest = parts.pop()!; parts.forEach((l) => l && cb(l)); }, end: () => { if (rest) cb(rest); rest = ''; } };
}

export const realRun: DockerRun = (args, o = {}) => new Promise((resolve, reject) => {
  const c = spawn('docker', args, { cwd: o.cwd, stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
  let stdout = '';
  let stderr = '';
  let timedOut = false;
  const lines = lineSplitter((l) => o.onLine?.(l));
  const timer = o.timeoutMs ? setTimeout(() => { timedOut = true; c.kill(); }, o.timeoutMs) : undefined;
  c.stdout.setEncoding('utf8');
  c.stderr.setEncoding('utf8');
  c.stdout.on('data', (d: string) => { if (stdout.length < OUT_CAP) stdout += d; if (o.onLine) lines.feed(d); });
  c.stderr.on('data', (d: string) => { if (stderr.length < OUT_CAP) stderr += d; if (o.onLine) lines.feed(d); });
  c.on('error', (e) => { clearTimeout(timer); reject(e); });
  c.on('close', (code) => { clearTimeout(timer); lines.end(); resolve({ code: timedOut ? 124 : code ?? 1, stdout, stderr, timedOut }); });
});

export const realStream: DockerStream = (args, o) => {
  const c = spawn('docker', args, { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
  const out = lineSplitter((l) => o.onLine(l, false));
  const err = lineSplitter((l) => o.onLine(l, true));
  c.stdout.setEncoding('utf8');
  c.stderr.setEncoding('utf8');
  c.stdout.on('data', (d: string) => out.feed(d));
  c.stderr.on('data', (d: string) => err.feed(d));
  let done = false;
  c.on('error', (e) => { if (!done) { done = true; o.onExit(null, e.message); } });
  c.on('close', (code) => { out.end(); err.end(); if (!done) { done = true; o.onExit(code); } });
  return { stop: () => { done = true; c.kill(); } };
};

/** True when nothing listens on the port (all interfaces). */
export const realPortFree = (port: number): Promise<boolean> => new Promise((resolve) => {
  const s = createServer();
  s.once('error', () => resolve(false));
  s.listen({ port, host: '0.0.0.0', exclusive: true }, () => s.close(() => resolve(true)));
});

// ---- the manager ----

export type ContainersDeps = {
  run: DockerRun; stream: DockerStream;
  /** Folder for temporary env files (the rc home). */
  home: () => string;
  portFree?: (port: number) => Promise<boolean>;
  now?: () => number; jobTimeoutMs?: number; flushMs?: number; idleMs?: number;
};
type Stream = { id: string; owner: unknown; handle: { stop(): void }; send: (e: object) => void; buf: LogLine[]; timer?: NodeJS.Timeout; lastOutput: number; ended: boolean };

export class Containers extends EventEmitter {
  private readonly d: Required<Omit<ContainersDeps, 'portFree'>> & { portFree: (port: number) => Promise<boolean> };
  private cached?: { at: number; state: DockerState };
  private df?: { at: number; sizes: Map<string, number> };
  private readonly jobs = new Map<string, ContainerJob>();
  private readonly streams = new Map<string, Stream>();
  private readonly sweeper: NodeJS.Timeout;

  constructor(d: ContainersDeps) {
    super();
    this.d = { portFree: realPortFree, now: Date.now, jobTimeoutMs: DOCKER_JOB_TIMEOUT_MS, flushMs: DOCKER_LOGS_FLUSH_MS, idleMs: DOCKER_LOGS_IDLE_MS, ...d };
    this.sweeper = setInterval(() => this.sweepLogs(), 60_000);
    this.sweeper.unref();
  }

  // ---- state ----

  async state(): Promise<DockerState> {
    let r: RunResult;
    try {
      r = await this.d.run(['version', '--format', '{{json .}}'], { timeoutMs: DOCKER_QUERY_TIMEOUT_MS });
    } catch (e: any) {
      const s: DockerState = e?.code === 'ENOENT' ? { state: 'not_installed', compose: false } : { state: 'not_running', message: String(e?.message ?? e), compose: false };
      this.cached = { at: this.d.now(), state: s };
      return s;
    }
    let server: any;
    try { server = JSON.parse(r.stdout.trim().split('\n')[0] || '{}').Server; } catch { /* no JSON: the server didn't answer */ }
    let s: DockerState;
    if (r.code === 0 && server?.Version) {
      const compose = (await this.d.run(['compose', 'version', '--short'], { timeoutMs: DOCKER_QUERY_TIMEOUT_MS }).catch(() => ({ code: 1 }))).code === 0;
      s = { state: 'ok', version: String(server.Version), compose };
    } else {
      s = { state: 'not_running', message: firstLine(r.stderr) || "Docker's engine isn't answering", compose: false };
    }
    this.cached = { at: this.d.now(), state: s };
    return s;
  }

  /** Docker must be usable: the state is re-checked at most every few seconds. */
  private async ensure(): Promise<DockerState> {
    const s = this.cached && this.d.now() - this.cached.at < DOCKER_STATE_CACHE_MS ? this.cached.state : await this.state();
    if (s.state === 'not_installed') throw new RcError('unsupported', "Docker isn't installed on this computer");
    if (s.state === 'not_running') throw new RcError('unsupported', "Docker isn't running on this computer — start it first");
    return s;
  }

  /** Runs docker and maps a failure to a protocol error (not_found, conflict or cli_error with docker's first line). */
  private async must(args: string[], o: Parameters<DockerRun>[1] = {}): Promise<string> {
    let r: RunResult;
    try { r = await this.d.run(args, { timeoutMs: DOCKER_ACTION_TIMEOUT_MS, ...o }); } catch (e: any) {
      if (e?.code === 'ENOENT') throw new RcError('unsupported', "Docker isn't installed on this computer");
      throw new RcError('cli_error', String(e?.message ?? e));
    }
    if (r.timedOut) throw new RcError('cli_error', 'docker took too long to answer');
    if (r.code !== 0) {
      const msg = firstLine(r.stderr) || `docker ${args[0]} failed`;
      if (/No such (container|object|image)/i.test(msg)) throw new NotFound(msg);
      if (/is already in use|Conflict\./i.test(msg)) throw new ConflictError(msg);
      throw new RcError('cli_error', msg);
    }
    return r.stdout;
  }

  // ---- list ----

  async list(): Promise<ListResult> {
    const docker = await this.state();
    if (docker.state !== 'ok') return { docker, containers: [], projects: [] };
    const rows = jsonRows(await this.must(['ps', '-a', '--no-trunc', '--format', '{{json .}}'], { timeoutMs: DOCKER_QUERY_TIMEOUT_MS }));
    let details: any[] = [];
    if (rows.length) {
      // one call for all; a container removed in between makes docker exit 1 but still print the others
      const r = await this.d.run(['inspect', ...rows.map((x) => String(x.ID))], { timeoutMs: DOCKER_QUERY_TIMEOUT_MS });
      details = jsonRows(r.stdout);
    }
    const containers = rows.map((row) => toContainer(row, details.find((x) => x?.Id === row.ID || String(x?.Id ?? '').startsWith(String(row.ID))))).sort(byUse);
    let projects: ComposeProject[] = [];
    if (docker.compose) {
      const r = await this.d.run(['compose', 'ls', '-a', '--format', 'json'], { timeoutMs: DOCKER_QUERY_TIMEOUT_MS });
      projects = (r.code === 0 ? jsonRows(r.stdout) : []).map((p) => {
        const name = String(p.Name ?? '');
        const mine = containers.filter((c) => c.project === name);
        const wd = details.find((x) => x?.Config?.Labels?.['com.docker.compose.project'] === name)?.Config?.Labels?.['com.docker.compose.project.working_dir'];
        return {
          name, status: String(p.Status ?? ''), configFiles: String(p.ConfigFiles ?? '').split(',').map((f) => f.trim()).filter(Boolean),
          ...(wd ? { workingDir: String(wd) } : {}), running: mine.filter((c) => c.state === 'running').length, total: mine.length,
        };
      });
    }
    return { docker, containers, projects };
  }

  async action(id: string, action: string): Promise<ListResult> {
    idOf(id);
    if (!(ACTIONS as readonly string[]).includes(action)) throw new BadRequest('action must be start, stop or restart');
    await this.ensure();
    await this.must([action, id]);
    return this.list();
  }

  // ---- one container ----

  private async raw(id: string): Promise<any> {
    idOf(id);
    await this.ensure();
    const x = jsonRows(await this.must(['container', 'inspect', id], { timeoutMs: DOCKER_QUERY_TIMEOUT_MS }))[0];
    if (!x) throw new NotFound(`no container ${id}`);
    return x;
  }

  private envOf(x: any): [string, string][] {
    return ((x?.Config?.Env ?? []) as string[]).map((e) => { const i = e.indexOf('='); return i < 0 ? [e, ''] : [e.slice(0, i), e.slice(i + 1)]; });
  }

  async inspect(id: string): Promise<ContainerInfo> {
    const x = await this.raw(id);
    const c = toContainer({}, x);
    const cmd = Array.isArray(x?.Config?.Cmd) ? x.Config.Cmd.join(' ') : undefined;
    return {
      ...c, ...(cmd ? { cmd } : {}), restartPolicy: String(x?.HostConfig?.RestartPolicy?.Name || 'no'),
      mounts: ((x?.Mounts ?? []) as any[]).map((m) => ({
        type: String(m.Type), ...(m.Name ? { name: String(m.Name) } : {}), ...(m.Type !== 'volume' && m.Source ? { source: String(m.Source) } : {}), destination: String(m.Destination),
      })),
      env: this.envOf(x).map(([name, value]) => (SECRET.test(name) ? { name, masked: true } : { name, value, masked: false })),
    };
  }

  async reveal(id: string, name: string): Promise<string> {
    if (typeof name !== 'string' || !ENV_NAME.test(name)) throw new BadRequest('not an environment variable name');
    const hit = this.envOf(await this.raw(id)).find(([n]) => n === name);
    if (!hit) throw new NotFound(`${name} isn't set in this container`);
    return hit[1];
  }

  /** A connection URL for a recognised database, through the port it publishes on this computer. */
  async connection(id: string): Promise<string> {
    const x = await this.raw(id);
    const c = toContainer({}, x);
    if (!c.kind) throw new BadRequest("rc doesn't know how to connect to this image");
    const port = c.ports.find((p) => p.containerPort === DEFAULT_PORT[c.kind!]) ?? c.ports[0];
    if (!port) throw new BadRequest("this container doesn't publish a port on this computer");
    const env = new Map(this.envOf(x));
    const host = `127.0.0.1:${port.hostPort}`;
    const e = encodeURIComponent;
    switch (c.kind) {
      case 'postgres': {
        const user = env.get('POSTGRES_USER') || 'postgres';
        const pw = env.get('POSTGRES_PASSWORD');
        return `postgresql://${e(user)}${pw ? `:${e(pw)}` : ''}@${host}/${e(env.get('POSTGRES_DB') || user)}`;
      }
      case 'redis': return `redis://${host}`;
      case 'mysql': {
        const pw = env.get('MYSQL_ROOT_PASSWORD') || env.get('MARIADB_ROOT_PASSWORD');
        const [user, upw] = pw ? ['root', pw] : [env.get('MYSQL_USER') || 'root', env.get('MYSQL_PASSWORD')];
        return `mysql://${e(user)}${upw ? `:${e(upw)}` : ''}@${host}/${e(env.get('MYSQL_DATABASE') || '')}`;
      }
      case 'mongo': {
        const user = env.get('MONGO_INITDB_ROOT_USERNAME');
        return `mongodb://${user ? `${e(user)}:${e(env.get('MONGO_INITDB_ROOT_PASSWORD') ?? '')}@` : ''}${host}/`;
      }
    }
  }

  private async volumeSizes(): Promise<Map<string, number>> {
    if (this.df && this.d.now() - this.df.at < DOCKER_DF_CACHE_MS) return this.df.sizes;
    const r = await this.d.run(['system', 'df', '-v', '--format', '{{json .}}'], { timeoutMs: DOCKER_QUERY_TIMEOUT_MS });
    const sizes = new Map<string, number>();
    for (const v of (jsonRows(r.stdout)[0]?.Volumes ?? []) as any[]) { const n = parseSize(String(v.Size ?? '')); if (n !== undefined) sizes.set(String(v.Name), n); }
    this.df = { at: this.d.now(), sizes };
    return sizes;
  }

  /** Volume sizes for an inspect result (best effort: df can be slow or fail). */
  async withSizes(info: ContainerInfo): Promise<ContainerInfo> {
    if (!info.mounts.some((m) => m.name && m.type === 'volume')) return info;
    const sizes = await this.volumeSizes().catch(() => new Map<string, number>());
    return { ...info, mounts: info.mounts.map((m) => (m.name && sizes.has(m.name) ? { ...m, sizeBytes: sizes.get(m.name) } : m)) };
  }

  async stats(id: string): Promise<Stats> {
    const x = await this.raw(id);
    const short = String(x.Id).slice(0, 12);
    const row = jsonRows(await this.must(['stats', '--no-stream', '--format', '{{json .}}', short], { timeoutMs: DOCKER_QUERY_TIMEOUT_MS }))[0] ?? {};
    const s = parseStats(row);
    const vols = ((x?.Mounts ?? []) as any[]).filter((m) => m.Type === 'volume' && m.Name).map((m) => String(m.Name));
    if (vols.length) {
      const sizes = await this.volumeSizes().catch(() => new Map<string, number>());
      const known = vols.filter((v) => sizes.has(v));
      if (known.length) s.volumeBytes = known.reduce((a, v) => a + sizes.get(v)!, 0);
    }
    return s;
  }

  /** The command an rc terminal runs for Shell (or Connect: the database client, credentials read inside the container). */
  async shellCommand(id: string, connect: boolean): Promise<string> {
    const x = await this.raw(id);
    const short = String(x.Id).slice(0, 12);
    if (!/^[a-f0-9]{12}$/.test(short)) throw new RcError('internal', 'docker returned an odd container id');
    const kind = kindOf(String(x?.Config?.Image ?? ''));
    const exec = `docker exec -it ${short}`;
    if (!connect) return `${exec} sh -c 'command -v bash >/dev/null && exec bash || exec sh'`;
    switch (kind) {
      case 'postgres': return `${exec} sh -c 'exec psql -U "\${POSTGRES_USER:-postgres}" "\${POSTGRES_DB:-\${POSTGRES_USER:-postgres}}"'`;
      case 'redis': return `${exec} redis-cli`;
      case 'mysql': return `${exec} sh -c 'exec mysql -uroot -p"\${MYSQL_ROOT_PASSWORD:-\$MARIADB_ROOT_PASSWORD}"'`;
      case 'mongo': return `${exec} sh -c 'if [ -n "\$MONGO_INITDB_ROOT_USERNAME" ]; then exec mongosh -u "\$MONGO_INITDB_ROOT_USERNAME" -p "\$MONGO_INITDB_ROOT_PASSWORD"; else exec mongosh; fi'`;
      default: throw new BadRequest("rc doesn't know a client for this image — use Shell");
    }
  }

  async remove(id: string, confirm: string, deleteData: boolean): Promise<ListResult & { volumesRemoved: string[]; volumesKept: { name: string; reason: string }[] }> {
    const x = await this.raw(id);
    const name = String(x.Name ?? '').replace(/^\//, '');
    if (confirm !== name) throw new BadRequest(`type ${name} to confirm`);
    await this.must(['rm', '-f', String(x.Id).slice(0, 12)]);
    const volumesRemoved: string[] = [];
    const volumesKept: { name: string; reason: string }[] = [];
    if (deleteData) {
      for (const v of ((x?.Mounts ?? []) as any[]).filter((m) => m.Type === 'volume' && m.Name).map((m) => String(m.Name))) {
        const r = await this.d.run(['volume', 'rm', v], { timeoutMs: DOCKER_ACTION_TIMEOUT_MS }).catch((e) => ({ code: 1, stdout: '', stderr: String(e?.message ?? e) }));
        if (r.code === 0) volumesRemoved.push(v); else volumesKept.push({ name: v, reason: firstLine(r.stderr) || 'docker refused' });
      }
      this.df = undefined;
    }
    return { volumesRemoved, volumesKept, ...(await this.list()) };
  }

  async pull(id: string): Promise<{ jobId: string }> {
    const x = await this.raw(id);
    const image = String(x?.Config?.Image ?? '');
    if (!validImage(image)) throw new BadRequest("this container's image can't be pulled by name");
    return this.startJob('pull', `Pull ${image}`, async (job, timeoutMs) => {
      const r = await this.runJob(['pull', image], job, timeoutMs);
      job.message = /Downloaded newer image/.test(r.stdout) ? `A newer ${image} was downloaded. Re-create the container to use it.` : `${image} is already the newest.`;
    }, { containerId: String(x.Id).slice(0, 12) });
  }

  // ---- create ----

  templates() {
    return [
      ...Object.entries(TEMPLATES).map(([id, t]) => ({ id, label: t.label, image: t.image, port: t.port, dataPath: t.dataPath, password: !!t.env })),
      { id: 'custom', label: 'Custom', password: false },
      { id: 'compose', label: 'Compose file', password: false },
    ];
  }

  /** Free = nothing listens on it here and no container (running or stopped) publishes it. */
  async portFree(port: number): Promise<{ free: boolean; suggestion?: number }> {
    if (!validPort(port)) throw new BadRequest('port must be 1–65535');
    const published = new Set<number>();
    const l = await this.list().catch(() => null);
    l?.containers.forEach((c) => c.ports.forEach((p) => published.add(p.hostPort)));
    const free = async (p: number) => !published.has(p) && (await this.d.portFree(p));
    if (await free(port)) return { free: true };
    for (let p = port + 1; p <= Math.min(65535, port + 50); p++) if (await free(p)) return { free: false, suggestion: p };
    return { free: false };
  }

  /** Compose files in a project folder, up to two folders deep, as paths relative to it. */
  composeFiles(cwd: string): string[] {
    const out: string[] = [];
    const walk = (dir: string, depth: number) => {
      let entries;
      try { entries = readdirSync(dir, { withFileTypes: true }); } catch { return; }
      for (const e of entries) {
        if (e.isFile() && COMPOSE_FILE.test(e.name)) out.push(relative(cwd, join(dir, e.name)).split(sep).join('/'));
        else if (e.isDirectory() && depth < 2 && !e.name.startsWith('.') && e.name !== 'node_modules') walk(join(dir, e.name), depth + 1);
      }
    };
    walk(cwd, 0);
    return out.sort();
  }

  /** Checks a create request and builds the docker run argv (env kept apart: it goes through an env file). */
  private plan(i: CreateInput): { name: string; image: string; hostPort: number; args: string[]; env: [string, string][]; secret: Set<string> } {
    const t = TEMPLATES[i.template];
    if (!t && i.template !== 'custom') throw new BadRequest('unknown template');
    if (!validName(i.name)) throw new BadRequest('names use letters, digits, dot, dash and underscore, starting with a letter or digit');
    if (!validPort(i.hostPort)) throw new BadRequest('port must be 1–65535');
    if (i.project !== undefined && (typeof i.project !== 'string' || /[\u0000-\u001f]/.test(i.project) || i.project.length > 255)) throw new BadRequest('bad project name');
    let image: string, cport: number, dataPath: string | undefined;
    let env: [string, string][] = [];
    if (t) {
      image = t.image; cport = t.port; dataPath = t.dataPath;
      env = t.env ? t.env(randomBytes(18).toString('base64url')) : [];
    } else {
      if (!validImage(i.image)) throw new BadRequest('not a valid image name (e.g. nginx:1.27 or ghcr.io/org/app:tag)');
      if (!validPort(i.containerPort)) throw new BadRequest('container port must be 1–65535');
      image = i.image; cport = i.containerPort;
      if (i.keepData) {
        if (typeof i.dataPath !== 'string' || !DATA_PATH.test(i.dataPath) || i.dataPath.split('/').includes('..')) throw new BadRequest('give the folder inside the container to keep, e.g. /data');
        dataPath = i.dataPath;
      }
      const list = Array.isArray(i.env) ? i.env : [];
      if (list.length > 50) throw new BadRequest('at most 50 environment variables');
      for (const e of list) {
        if (!ENV_NAME.test(String(e?.name ?? ''))) throw new BadRequest(`bad variable name ${String(e?.name ?? '')}`);
        const v = String(e?.value ?? '');
        if (/[\r\n\u0000]/.test(v) || v.length > 4096) throw new BadRequest(`${e.name}: one line, at most 4096 characters`);
        env.push([e.name, v]);
      }
    }
    const args = [
      'run', '-d', '--name', i.name, '--label', 'rc.made=1', ...(i.project ? ['--label', `rc.project=${i.project}`] : []), '--restart', 'unless-stopped',
      '-p', i.reachable ? `${i.hostPort}:${cport}` : `127.0.0.1:${i.hostPort}:${cport}`,
      ...(i.keepData && dataPath ? ['-v', `${i.name}-data:${dataPath}`] : []),
    ];
    return { name: i.name, image, hostPort: i.hostPort, args, env, secret: new Set(env.filter(([n]) => SECRET.test(n)).map(([n]) => n)) };
  }

  async create(i: CreateInput, dryRun: boolean): Promise<{ command: string } | { jobId: string }> {
    if (i?.template === 'compose') return this.createCompose(i, dryRun);
    const p = this.plan(i);
    if (dryRun) {
      const env = p.env.flatMap(([n, v]) => ['-e', `${n}=${p.secret.has(n) ? MASK : v}`]);
      return { command: ['docker', ...p.args, ...env, p.image].join(' ') };
    }
    await this.ensure();
    const taken = await this.d.run(['container', 'inspect', p.name], { timeoutMs: DOCKER_QUERY_TIMEOUT_MS });
    if (taken.code === 0) throw new ConflictError(`a container named ${p.name} already exists`);
    if (!(await this.portFree(p.hostPort)).free) throw new ConflictError(`port ${p.hostPort} is in use on this computer — pick another`);
    return this.startJob('create', `Start ${p.name}`, async (job, timeoutMs) => {
      const deadline = this.d.now() + timeoutMs;
      const have = await this.d.run(['image', 'inspect', p.image], { timeoutMs: DOCKER_QUERY_TIMEOUT_MS });
      if (have.code !== 0) {
        this.progress(job, `Pulling ${p.image}`, true);
        await this.runJob(['pull', p.image], job, timeoutMs);
      }
      this.progress(job, `Starting ${p.name}`, true);
      // env values never go on the command line: a 0600 file in the rc folder, removed as soon as docker has read it
      const file = join(this.d.home(), `docker-env-${randomUUID()}.env`);
      try {
        writeFileSync(file, p.env.map(([n, v]) => `${n}=${v}\n`).join(''), { mode: 0o600, flag: 'wx' });
        const out = await this.runJob([...p.args, '--env-file', file, p.image], job, Math.max(1_000, deadline - this.d.now()));
        job.containerId = out.stdout.trim().slice(0, 12);
        job.message = `${p.name} is running on port ${p.hostPort}`;
      } finally {
        rmSync(file, { force: true });
      }
    });
  }

  private async createCompose(i: CreateInput, dryRun: boolean): Promise<{ command: string } | { jobId: string }> {
    if (typeof i.cwd !== 'string' || !i.cwd) throw new BadRequest('pick a project');
    if (typeof i.composeFile !== 'string' || !COMPOSE_FILE.test(basename(i.composeFile))) throw new BadRequest('pick a compose file (compose.yml or docker-compose.yml)');
    const file = safeResolve(i.cwd, i.composeFile);
    try { if (!statSync(file).isFile()) throw 0; } catch { throw new BadRequest('compose file not found'); }
    const args = ['compose', '-f', file, 'up', '-d'];
    if (dryRun) return { command: ['docker', ...args].join(' ') };
    await this.ensure();
    return this.startJob('compose', `Up ${i.composeFile}`, async (job, timeoutMs) => {
      await this.runJob(args, job, timeoutMs, dirname(file));
      job.message = `${i.composeFile} is up`;
    });
  }

  // ---- compose projects ----

  private async project(name: string): Promise<ComposeProject> {
    projectOf(name);
    const l = await this.list();
    if (l.docker.state !== 'ok') await this.ensure();
    const p = l.projects.find((x) => x.name === name);
    if (!p) throw new NotFound(`no compose project ${name}`);
    return p;
  }

  async compose(name: string, action: string): Promise<{ jobId: string }> {
    if (!(COMPOSE_ACTIONS as readonly string[]).includes(action)) throw new BadRequest('action must be up, down, restart or pull');
    const p = await this.project(name);
    // down works from the labels alone (and must work after the file is gone); never -v, volumes stay
    const args = action === 'down' ? ['compose', '-p', name, 'down']
      : ['compose', '-p', name, ...p.configFiles.flatMap((f) => ['-f', f]), ...(action === 'up' ? ['up', '-d'] : [action])];
    const cwd = p.workingDir && existsSync(p.workingDir) ? p.workingDir : undefined;
    return this.startJob('compose', `${action[0]!.toUpperCase()}${action.slice(1)} ${name}`, async (job, timeoutMs) => {
      await this.runJob(args, job, timeoutMs, cwd);
      job.message = { up: `${name} is up`, down: `${name} is down (data kept)`, restart: `${name} restarted`, pull: `Pulled ${name}'s images — Up uses them` }[action as 'up'];
    }, { project: name });
  }

  async composeInfo(name: string) {
    const p = await this.project(name);
    const mine = (await this.list()).containers.filter((c) => c.project === name);
    const problems: { service: string; containerId: string; state: string; restarts: number; exitCode?: number; lines: string[] }[] = [];
    for (const c of mine) {
      if (!(c.state === 'restarting' || c.health === 'unhealthy' || (c.state === 'exited' && c.exitCode))) continue;
      const r = await this.d.run(['logs', '--tail', '20', c.id], { timeoutMs: DOCKER_QUERY_TIMEOUT_MS }).catch(() => ({ stdout: '', stderr: '' }));
      const lines = `${r.stdout}\n${r.stderr}`.split('\n').map((l) => l.replace(ANSI, '').trim()).filter(Boolean);
      const bad = lines.filter((l) => /error|fatal|panic|exception|failed|denied|not found|no such/i.test(l));
      problems.push({ service: c.service ?? c.name, containerId: c.id, state: c.state, restarts: c.restarts, ...(c.exitCode !== undefined ? { exitCode: c.exitCode } : {}), lines: (bad.length ? bad : lines).slice(-3) });
    }
    return { project: p, problems };
  }

  // ---- jobs ----

  job(jobId: string): ContainerJob {
    const j = this.jobs.get(String(jobId));
    if (!j) throw new NotFound('job not found');
    return { ...j };
  }

  private lastEmit = new Map<string, number>();
  private progress(job: ContainerJob, line: string, force = false) {
    job.line = line.length > 200 ? `${line.slice(0, 199)}…` : line;
    const now = this.d.now();
    if (!force && now - (this.lastEmit.get(job.jobId) ?? 0) < 500) return;
    this.lastEmit.set(job.jobId, now);
    this.emit('job', { ...job });
  }

  private async runJob(args: string[], job: ContainerJob, timeoutMs: number, cwd?: string): Promise<RunResult> {
    const r = await this.d.run(args, { timeoutMs, cwd, onLine: (l) => this.progress(job, l.replace(ANSI, '').trim()) });
    if (r.timedOut) throw new Error('docker took too long (over 10 minutes) — check the network and try again');
    if (r.code !== 0) throw new Error(firstLine(r.stderr) || firstLine(r.stdout) || `docker ${args[0]} failed`);
    return r;
  }

  private startJob(kind: ContainerJob['kind'], title: string, work: (job: ContainerJob, timeoutMs: number) => Promise<void>, extra: Partial<ContainerJob> = {}): { jobId: string } {
    this.pruneJobs();
    const job: ContainerJob = { jobId: randomUUID().slice(0, 8), kind, title, state: 'running', startedAt: new Date(this.d.now()).toISOString(), ...extra };
    this.jobs.set(job.jobId, job);
    this.emit('job', { ...job });
    void (async () => {
      try {
        await work(job, this.d.jobTimeoutMs);
        job.state = 'done';
      } catch (e: any) {
        job.state = 'failed';
        job.message = String(e?.message ?? e);
      }
      job.endedAt = new Date(this.d.now()).toISOString();
      this.lastEmit.delete(job.jobId);
      this.df = undefined;
      this.emit('job', { ...job });
    })();
    return { jobId: job.jobId };
  }

  private pruneJobs() {
    const now = this.d.now();
    for (const [id, j] of this.jobs) if (j.endedAt && now - Date.parse(j.endedAt) > DOCKER_JOB_KEEP_MS) this.jobs.delete(id);
  }

  // ---- log streams ----

  /** Starts a log stream for one phone ([owner]); its events go through [send]. */
  async logs(owner: unknown, o: { containerId?: string; project?: string; tail?: number }, send: (e: object) => void): Promise<string> {
    const tail = (def: number) => String(Math.min(Math.max(Number(o.tail) || def, 1), 1000));
    let args: string[];
    let compose = false;
    const services = new Map<string, string>(); // compose prefixes lines with the container name when container_name is set
    if (o.containerId) {
      const x = await this.raw(o.containerId);
      args = ['logs', '-f', '--tail', tail(200), '-t', String(x.Id).slice(0, 12)];
    } else if (o.project) {
      await this.project(o.project);
      for (const c of (await this.list()).containers) if (c.project === o.project && c.service) services.set(c.name.replace(/-\d+$/, ''), c.service);
      args = ['compose', '-p', o.project, 'logs', '-f', '--tail', tail(100), '--no-color', '-t'];
      compose = true;
    } else throw new BadRequest('give containerId or project');
    if ([...this.streams.values()].length >= DOCKER_LOGS_MAX) throw new ConflictError(`at most ${DOCKER_LOGS_MAX} log streams at once — close one first`);
    const s: Stream = { id: randomUUID().slice(0, 8), owner, handle: { stop: () => {} }, send, buf: [], lastOutput: this.d.now(), ended: false };
    this.streams.set(s.id, s);
    s.handle = this.d.stream(args, {
      onLine: (line, err) => {
        if (s.ended) return;
        s.lastOutput = this.d.now();
        const l = parseLogLine(line, compose);
        if (l.src && services.has(l.src)) l.src = services.get(l.src);
        s.buf.push(err ? { ...l, err: true } : l);
        if (s.buf.length >= 200) this.flush(s);
        else s.timer ??= setTimeout(() => this.flush(s), this.d.flushMs);
      },
      onExit: (code, error) => this.end(s, error || (code !== 0 && code !== null) ? 'error' : 'exited', error),
    });
    return s.id;
  }

  private flush(s: Stream) {
    clearTimeout(s.timer);
    s.timer = undefined;
    if (!s.buf.length) return;
    const lines = s.buf;
    s.buf = [];
    s.send({ kind: 'container_logs', streamId: s.id, lines });
  }

  private end(s: Stream, reason: 'stopped' | 'exited' | 'idle' | 'error', message?: string) {
    if (s.ended) return;
    this.flush(s);
    s.ended = true;
    this.streams.delete(s.id);
    if (reason !== 'exited' && reason !== 'error') s.handle.stop();
    s.send({ kind: 'container_logs_end', streamId: s.id, reason, ...(message ? { message } : {}) });
  }

  stopLogs(streamId: string): void {
    const s = this.streams.get(String(streamId));
    if (s) this.end(s, 'stopped');
  }

  /** The phone that opened these streams went away. */
  stopOwner(owner: unknown): void {
    for (const s of [...this.streams.values()]) if (s.owner === owner) this.end(s, 'stopped');
  }

  /** Streams with no output for 10 minutes stop (checked every minute). */
  sweepLogs(): void {
    const now = this.d.now();
    for (const s of [...this.streams.values()]) if (now - s.lastOutput > this.d.idleMs) this.end(s, 'idle');
  }

  stopAll(): void {
    clearInterval(this.sweeper);
    for (const s of [...this.streams.values()]) this.end(s, 'stopped');
  }

  // ---- start docker ----

  /** How "Start Docker" works on this OS: a terminal command (sudo can ask for the password) or a program to launch. */
  startPlan(os: OsKind, exists: (p: string) => boolean = existsSync): { terminal?: string; exec?: [string, string[]] } {
    const linux = { terminal: 'sudo systemctl start docker' };
    switch (os) {
      case 'mac': return { exec: ['open', ['-a', 'Docker']] };
      case 'windows': return { exec: [join(process.env.ProgramFiles || 'C:\\Program Files', 'Docker', 'Docker', 'Docker Desktop.exe'), []] };
      case 'wsl': {
        // Docker Desktop on the Windows side serves WSL; WSL can launch Windows programs directly
        const desktop = '/mnt/c/Program Files/Docker/Docker/Docker Desktop.exe';
        return exists(desktop) ? { exec: [desktop, []] } : linux;
      }
      default: return linux;
    }
  }
}
