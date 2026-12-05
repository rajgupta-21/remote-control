import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, unlinkSync, writeFileSync } from 'node:fs';
import type { ChildProcess, spawn as nodeSpawn } from 'node:child_process';
import { SUPERVISE_BACKOFF_MS, SUPERVISE_STABLE_MS } from './constants/index.ts';

type Child = { name: string; args: string[] };
type Opts = { backoff?: number[]; stableMs?: number; node?: string; rc?: string };

/**
 * `rc supervise`: keeps `rc start` and `rc tunnel` running where no service manager does it for us
 * (WSL, native Windows, Linux without systemd). Restarts with backoff; a child that ran a while resets it.
 */
export function supervise(children: Child[], spawn: typeof nodeSpawn, o: Opts = {}): { stop(): void } {
  const backoff = o.backoff ?? SUPERVISE_BACKOFF_MS;
  const stableMs = o.stableMs ?? SUPERVISE_STABLE_MS;
  const node = o.node ?? process.execPath;
  const rc = o.rc ?? process.argv[1];
  let stopped = false;
  const live = new Set<ChildProcess>();
  const timers = new Set<NodeJS.Timeout>();

  const run = (c: Child, step: number) => {
    if (stopped) return;
    const started = Date.now();
    const p = spawn(node, [rc, ...c.args], { stdio: 'inherit' });
    live.add(p);
    p.on('exit', (code) => {
      live.delete(p);
      if (stopped) return;
      const next = Date.now() - started >= stableMs ? 0 : Math.min(step + 1, backoff.length - 1);
      const wait = backoff[Date.now() - started >= stableMs ? 0 : step];
      console.error(`[rc] ${c.name} exited (${code}); restarting in ${wait} ms`);
      const t = setTimeout(() => { timers.delete(t); run(c, next); }, wait);
      timers.add(t);
    });
  };
  children.forEach((c) => run(c, 0));

  return {
    stop() {
      stopped = true;
      timers.forEach(clearTimeout);
      live.forEach((p) => p.kill());
    },
  };
}

/** True if `pid` is a running process. */
export function pidAlive(pid: number): boolean {
  try {
    process.kill(pid, 0);
    return true;
  } catch (e: any) {
    return e?.code === 'EPERM';
  }
}

/** Kills a supervisor and its children: TERM on POSIX (it stops its children), a tree kill on Windows. */
export function killTree(pid: number): void {
  if (process.platform === 'win32') execFileSync('taskkill', ['/PID', String(pid), '/T', '/F'], { stdio: 'ignore' });
  else process.kill(pid, 'SIGTERM');
}

/** Records this process as the one supervisor; false if another live one already holds the file. */
export function claimSupervisor(pidFile: string, pid = process.pid, alive: (pid: number) => boolean = pidAlive): boolean {
  if (existsSync(pidFile)) {
    const other = Number(readFileSync(pidFile, 'utf8').trim());
    if (other && other !== pid && alive(other)) return false;
  }
  writeFileSync(pidFile, String(pid));
  return true;
}

/** Stops the recorded supervisor (used by uninstall and before reinstalling). True if one was running. */
export function stopSupervisor(pidFile: string, alive: (pid: number) => boolean = pidAlive, kill: (pid: number) => void = killTree): boolean {
  if (!existsSync(pidFile)) return false;
  const pid = Number(readFileSync(pidFile, 'utf8').trim());
  try { unlinkSync(pidFile); } catch {}
  if (!pid || !alive(pid)) return false;
  try { kill(pid); } catch {}
  return true;
}
