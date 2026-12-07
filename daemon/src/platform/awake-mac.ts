import type { ChildProcess, spawn as nodeSpawn } from 'node:child_process';
import type { AwakeBackend } from '../awake.ts';
import type { RunOut } from './service.ts';
import { CAFFEINATE_ARGS, PMSET_DISABLESLEEP as PMSET } from '../constants/index.ts';

/** macOS: `caffeinate` while active; lid-close via `pmset disablesleep`, which needs the optional sudoers rule. */
export function macAwake(run: RunOut, spawn: typeof nodeSpawn): AwakeBackend {
  let child: ChildProcess | null = null;
  let lid = false;
  const pmset = (v: '0' | '1') => run('sudo', [...PMSET, v]).catch((e) => ({ code: 1, stdout: '', stderr: String(e?.message ?? e) }));
  /** sudo -n says "a password is required" when the sudoers rule is missing or doesn't match. */
  const why = (stderr = '') =>
    /password is required/i.test(stderr)
      ? "The lid rule isn't installed — run rc install on the Mac and allow the lid rule"
      : `pmset failed: ${stderr.split('\n').find((l) => l.trim()) ?? 'unknown error'}`;
  return {
    method: 'pmset',
    async recover() {
      await pmset('0');
    },
    async engage(wantLid = true) {
      const c = spawn('caffeinate', [...CAFFEINATE_ARGS, '-w', String(process.pid)], { stdio: 'ignore' });
      // 'spawn' or 'error' tells whether caffeinate really started
      const holding = await new Promise<boolean>((ok) => { c.once('spawn', () => ok(true)); c.once('error', () => ok(false)); });
      child = holding ? c : null;
      if (!wantLid) return { holding, lidProtected: false };
      const r = await pmset('1');
      lid = r.code === 0;
      return lid ? { holding, lidProtected: true } : { holding, lidProtected: false, detail: why(r.stderr) };
    },
    async release() {
      child?.kill();
      child = null;
      if (lid) await pmset('0');
      lid = false;
    },
  };
}
