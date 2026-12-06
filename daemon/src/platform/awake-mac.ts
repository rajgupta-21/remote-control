import type { ChildProcess, spawn as nodeSpawn } from 'node:child_process';
import type { AwakeBackend } from '../awake.ts';
import type { ExecFn } from '../types/index.ts';
import { CAFFEINATE_ARGS, PMSET_DISABLESLEEP as PMSET } from '../constants/index.ts';

/** macOS: `caffeinate` while active; lid-close via `pmset disablesleep`, which needs the optional sudoers rule. */
export function macAwake(run: ExecFn, spawn: typeof nodeSpawn): AwakeBackend {
  let child: ChildProcess | null = null;
  let lid = false;
  const pmset = (v: '0' | '1') => run('sudo', [...PMSET, v]).catch(() => ({ code: 1 }));
  return {
    method: 'pmset',
    async recover() {
      await pmset('0');
    },
    async engage(wantLid = true) {
      child = spawn('caffeinate', [...CAFFEINATE_ARGS, '-w', String(process.pid)], { stdio: 'ignore' });
      lid = wantLid && (await pmset('1')).code === 0;
      return { holding: true, lidProtected: lid };
    },
    async release() {
      child?.kill();
      child = null;
      if (lid) await pmset('0');
      lid = false;
    },
  };
}
