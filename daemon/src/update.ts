// `rc update`: fast-forward the daemon's own git checkout, prove the new code starts, roll back if it does not.
// Steps: fetch → pull (--ff-only) → install (only if the lockfile changed) → typecheck → health → restart.
import { execFile, execFileSync, spawn } from 'node:child_process';
import { copyFileSync, existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { git } from './git.ts';
import { rcHome } from './config.ts';
import { RcError } from './errors.ts';
import { CONFIG_FILE, RUNS_FILE, SCHEDULES_FILE, LAUNCHD_LABEL, LOCALHOST, UPDATE_CMD_TIMEOUT_MS, UPDATE_COMMITS_MAX, UPDATE_HEALTH_TIMEOUT_MS } from './constants/index.ts';

export type UpdateStep = 'fetch' | 'pull' | 'install' | 'typecheck' | 'health' | 'rollback' | 'restart' | 'done';
export type UpdateProgress = { step: UpdateStep; ok?: boolean; message?: string; to?: string };
export type UpdateInfo = {
  current: string; latest?: string; branch?: string; behind: number; ahead: number;
  commits: { sha: string; subject: string }[]; dirty: boolean; busy: boolean; restartable: boolean;
};

export type UpdateDeps = {
  /** The repository root (the folder that holds `daemon/`). */
  root: string;
  /** True while an agent is working: updating would restart under it. */
  busy: () => boolean;
  /** True when a service manager will start the daemon again after it exits. */
  restartable: () => boolean;
  /** Runs a command in `<root>/daemon`; rejects with the command's error output. */
  run: (cmd: string, args: string[]) => Promise<void>;
  /** Starts the new code on a spare port and reports whether `/healthz` answered. */
  health: () => Promise<boolean>;
  /** Stops this daemon so its service starts the new code. */
  restart: () => void;
  progress: (p: UpdateProgress) => void;
};

const LOCKFILE = 'daemon/package-lock.json';

export class Updater {
  private running = false;
  private lastNotified: string | undefined;
  private readonly d: UpdateDeps;
  constructor(d: UpdateDeps) {
    this.d = d;
  }

  /** Fetches, then compares HEAD with its tracked branch. */
  async check(): Promise<UpdateInfo> {
    const upstream = await this.upstream();
    await this.fetch();
    return this.info(upstream);
  }

  /** Starts an update. Resolves with `{from, to}` once it is accepted; the rest arrives through `progress`. */
  async apply(o: { force?: boolean } = {}): Promise<{ from: string; to: string }> {
    if (this.running) throw new RcError('conflict', 'an update is already running');
    this.running = true;
    try {
      const upstream = await this.upstream();
      this.d.progress({ step: 'fetch' });
      await this.fetch();
      const info = await this.info(upstream);
      if (info.dirty) throw new RcError('conflict', 'the rc folder has local changes — commit or undo them first', { dirty: true });
      if (info.ahead > 0) throw new RcError('conflict', `the rc folder has ${info.ahead} commit(s) that are not on ${upstream} — it can't be updated with a fast-forward`, { ahead: info.ahead });
      if (info.behind === 0) throw new RcError('conflict', 'rc is already up to date');
      if (info.busy && !o.force) throw new RcError('conflict', 'an agent is working — wait for it, or update anyway', { busy: true });
      const prev = (await git(this.d.root, ['rev-parse', 'HEAD'])).trim();
      void this.steps(prev, upstream).finally(() => { this.running = false; });
      return { from: info.current, to: info.latest! };
    } catch (e) {
      this.running = false;
      throw e;
    }
  }

  /** For the periodic check: calls `notify` once per new latest commit. Never throws. */
  async checkAndNotify(notify: (latest: string, info: UpdateInfo) => void): Promise<void> {
    if (this.running) return; // never fetch while an update moves the checkout
    try {
      const info = await this.check();
      if (info.behind > 0 && info.latest && info.latest !== this.lastNotified) {
        this.lastNotified = info.latest;
        notify(info.latest, info);
      }
    } catch { /* offline, not a checkout, …: try again next time */ }
  }

  private async steps(prev: string, upstream: string): Promise<void> {
    const p = this.d.progress;
    let installed = false;
    let step: UpdateStep = 'pull';
    try {
      p({ step: 'pull' });
      await git(this.d.root, ['merge', '--ff-only', '--quiet', upstream]);
      const changed = (await git(this.d.root, ['diff', '--name-only', prev, 'HEAD'])).split('\n');
      if (changed.includes(LOCKFILE)) {
        step = 'install';
        p({ step });
        installed = true;
        await this.d.run('npm', ['ci']);
      }
      step = 'typecheck';
      p({ step });
      await this.d.run('npm', ['run', 'typecheck']);
      step = 'health';
      p({ step });
      if (!(await this.d.health())) throw new Error('the new version did not start (no answer on /healthz)');
    } catch (e) {
      const reason = `${step} failed: ${firstLines((e as Error).message)}`;
      p({ step: 'rollback' });
      try {
        await git(this.d.root, ['reset', '--hard', '--quiet', prev]); // safe: a dirty tree was refused above
        if (installed) {
          try { await this.d.run('npm', ['ci']); } catch (ie) { throw new Error(`the old packages could not be reinstalled (run npm ci in the daemon folder): ${firstLines((ie as Error).message)}`); }
        }
        p({ step: 'rollback', ok: true });
      } catch (re) {
        p({ step: 'rollback', ok: false, message: firstLines((re as Error).message) });
      }
      p({ step: 'done', ok: false, message: reason });
      return;
    }
    try {
      const to = await short(this.d.root, 'HEAD');
      if (!this.d.restartable()) {
        p({ step: 'done', ok: true, to, message: 'Updated — restart rc to finish (it was started by hand).' });
        return;
      }
      p({ step: 'restart', ok: true, to });
      this.d.restart();
    } catch (e) {
      p({ step: 'done', ok: false, message: `updated, but could not restart: ${firstLines((e as Error).message)}` });
    }
  }

  private async upstream(): Promise<string> {
    try {
      await git(this.d.root, ['rev-parse', '--is-inside-work-tree']);
    } catch {
      throw new RcError('unsupported', 'rc is not running from a git checkout, so it cannot update itself');
    }
    try {
      return (await git(this.d.root, ['rev-parse', '--abbrev-ref', '--symbolic-full-name', '@{u}'])).trim();
    } catch {
      throw new RcError('unsupported', 'the rc checkout has no tracked branch (git branch --set-upstream-to …)');
    }
  }

  private async fetch(): Promise<void> {
    const remote = (await git(this.d.root, ['rev-parse', '--abbrev-ref', '@{u}'])).trim().split('/')[0]!;
    try {
      await withTimeout(git(this.d.root, ['fetch', '--quiet', remote]), UPDATE_CMD_TIMEOUT_MS, 'git fetch');
    } catch (e) {
      throw new RcError('internal', `couldn't reach the git remote: ${firstLines((e as Error).message)}`);
    }
  }

  private async info(upstream: string): Promise<UpdateInfo> {
    const root = this.d.root;
    const [current, latest, counts, log, status] = await Promise.all([
      short(root, 'HEAD'),
      short(root, upstream),
      git(root, ['rev-list', '--left-right', '--count', `HEAD...${upstream}`]),
      git(root, ['log', `--max-count=${UPDATE_COMMITS_MAX}`, '--format=%h%x09%s', `HEAD..${upstream}`]),
      git(root, ['status', '--porcelain', '--untracked-files=no']),
    ]);
    const [ahead, behind] = counts.trim().split(/\s+/).map(Number);
    const commits = log.split('\n').filter(Boolean).map((l) => { const [sha, ...s] = l.split('\t'); return { sha: sha!, subject: s.join('\t') }; });
    return {
      current, latest, branch: upstream.split('/').slice(1).join('/'), behind: behind ?? 0, ahead: ahead ?? 0,
      commits, dirty: status.trim().length > 0, busy: this.d.busy(), restartable: this.d.restartable(),
    };
  }
}

async function short(root: string, ref: string): Promise<string> {
  return (await git(root, ['rev-parse', '--short', ref])).trim();
}

function firstLines(s: string, n = 6): string {
  return s.split('\n').filter((l) => l.trim()).slice(0, n).join('\n').slice(0, 600);
}

function withTimeout<T>(p: Promise<T>, ms: number, what: string): Promise<T> {
  return Promise.race([p, new Promise<T>((_, reject) => { const t = setTimeout(() => reject(new Error(`${what} timed out`)), ms); t.unref(); })]);
}

// ---- real-world pieces (used by the daemon; tests pass fakes) ----

/** Runs `cmd args` in [dir]; rejects with its output on failure. */
export function runIn(dir: string) {
  return (cmd: string, args: string[]): Promise<void> => new Promise((resolve, reject) => {
    const bin = process.platform === 'win32' && cmd === 'npm' ? 'npm.cmd' : cmd;
    execFile(bin, args, { cwd: dir, timeout: UPDATE_CMD_TIMEOUT_MS, maxBuffer: 16 * 1024 * 1024, shell: process.platform === 'win32' }, (err, stdout, stderr) => {
      if (err) reject(new Error(`${String(stdout)}\n${String(stderr)}`.trim() || err.message));
      else resolve();
    });
  });
}

/** A free localhost port. */
export function freePort(): Promise<number> {
  return new Promise((resolve, reject) => {
    const s = createServer();
    s.once('error', reject);
    s.listen(0, LOCALHOST, () => { const port = (s.address() as { port: number }).port; s.close(() => resolve(port)); });
  });
}

/** Removes `rc-update-*` health-check folders older than maxAgeMs (left behind if the daemon died mid-check). Never throws. */
export function sweepStaleUpdateDirs(dir = tmpdir(), now = Date.now(), maxAgeMs = 60 * 60_000): number {
  let removed = 0;
  try {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      if (!e.isDirectory() || !e.name.startsWith('rc-update-')) continue;
      try {
        const p = join(dir, e.name);
        if (now - statSync(p).mtimeMs <= maxAgeMs) continue;
        rmSync(p, { recursive: true, force: true });
        removed++;
      } catch (err) { console.warn(`[rc] could not remove stale ${e.name}: ${(err as Error).message}`); }
    }
  } catch (err) { console.warn(`[rc] could not sweep ${dir}: ${(err as Error).message}`); }
  return removed;
}

/** Starts `node <daemonDir>/bin/rc.ts start` with a throwaway home on a spare port and waits for `/healthz`. */
export function healthCheck(daemonDir: string, timeoutMs = UPDATE_HEALTH_TIMEOUT_MS) {
  return async (): Promise<boolean> => {
    const home = mkdtempSync(join(tmpdir(), 'rc-update-'));
    // the new code starts on copies of the real stores, so a version that cannot read them fails here
    for (const f of storeCopies(rcHome())) copyFileSync(join(rcHome(), f), join(home, f));
    const port = await freePort();
    writeFileSync(join(home, CONFIG_FILE), JSON.stringify({ port, recentProjects: [] }), { mode: 0o600 });
    const child = spawn(process.execPath, [join(daemonDir, 'bin', 'rc.ts'), 'start'], { env: { ...process.env, RC_HOME: home, RC_HEALTH_CHECK: '1' }, stdio: 'ignore' });
    try {
      const until = Date.now() + timeoutMs;
      while (Date.now() < until && child.exitCode === null) {
        try {
          const r = await fetch(`http://${LOCALHOST}:${port}/healthz`, { signal: AbortSignal.timeout(1_000) });
          if (r.ok && (await r.text()) === 'ok') return true;
        } catch { /* not up yet */ }
        await new Promise((r) => setTimeout(r, 300));
      }
      return false;
    } finally {
      child.kill();
      rmSync(home, { recursive: true, force: true });
    }
  };
}

/** Store files the health check copies (never config.json: it holds the pairing token). */
export function storeCopies(home: string): string[] {
  return [SCHEDULES_FILE, RUNS_FILE].filter((f) => existsSync(join(home, f)));
}

/**
 * True when something will start the daemon again after it exits: systemd (INVOCATION_ID),
 * launchd (XPC_SERVICE_NAME = our label) or `rc supervise` as the parent process.
 */
export function restartable(env = process.env, parentCmd = parentCommand): boolean {
  if (env.RC_SERVICE === '1') return true;
  // INVOCATION_ID is also inherited by terminals that systemd started; only trust it when systemd is our parent
  if (env.INVOCATION_ID && /(^|\/)systemd(\s|$)/.test(parentCmd())) return true;
  if (env.XPC_SERVICE_NAME === LAUNCHD_LABEL) return true;
  return / supervise\b/.test(parentCmd());
}

function parentCommand(): string {
  try {
    if (process.platform === 'linux') return readFileSync(`/proc/${process.ppid}/cmdline`, 'utf8').replace(/\0/g, ' ');
    if (process.platform === 'darwin') {
      return String(execFileSync('ps', ['-o', 'command=', '-p', String(process.ppid)], { encoding: 'utf8' }));
    }
    if (process.platform === 'win32') {
      return String(execFileSync('powershell', ['-NoProfile', '-Command', `(Get-CimInstance Win32_Process -Filter "ProcessId=${process.ppid}").CommandLine`], { encoding: 'utf8', timeout: 5_000 }));
    }
  } catch { /* unknown parent */ }
  return '';
}

