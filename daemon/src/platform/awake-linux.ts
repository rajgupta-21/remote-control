import type { ChildProcess, spawn as nodeSpawn } from 'node:child_process';
import type { AwakeBackend } from '../awake.ts';

const WITH_LID = 'idle:sleep:handle-lid-switch';
const SLEEP_ONLY = 'idle:sleep';
const REFUSED = 'Your system refused to block the lid switch (polkit). Keep the lid open, or set HandleLidSwitch=ignore in /etc/systemd/logind.conf';

/**
 * Linux: hold a logind inhibitor while active. Blocking the lid switch may be refused by polkit;
 * then fall back to sleep-only and report the lid as unprotected. The inhibitor waits on `tail --pid=<daemon>`, so it ends when the daemon does, even after a crash.
 */
export function linuxAwake(spawn: typeof nodeSpawn, settleMs = 1_000): AwakeBackend {
  let child: ChildProcess | null = null;

  /** Starts an inhibitor; resolves with it if it is still running after `settleMs`, else null. */
  const tryHold = (what: string) =>
    new Promise<ChildProcess | null>((resolve) => {
      let c: ChildProcess;
      try {
        c = spawn('systemd-inhibit', [`--what=${what}`, '--who=remote-control', '--why=Tasks are running', '--mode=block', 'tail', `--pid=${process.pid}`, '-f', '/dev/null'], { stdio: 'ignore' });
      } catch {
        return resolve(null);
      }
      const timer = setTimeout(() => { c.off?.('exit', onExit); resolve(c); }, settleMs);
      const onExit = () => { clearTimeout(timer); resolve(null); };
      c.once('exit', onExit);
      c.once?.('error', onExit);
    });

  return {
    method: 'systemd-inhibit',
    async recover() {},
    async engage(wantLid = true) {
      child = wantLid ? await tryHold(WITH_LID) : null;
      if (child) return { holding: true, lidProtected: true };
      child = await tryHold(SLEEP_ONLY);
      return { holding: !!child, lidProtected: false, ...(wantLid ? { detail: REFUSED } : {}) };
    },
    async release() {
      child?.kill();
      child = null;
    },
  };
}
