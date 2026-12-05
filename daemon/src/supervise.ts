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
