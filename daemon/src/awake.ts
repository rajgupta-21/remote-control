import type { ChildProcess, spawn as nodeSpawn } from 'node:child_process';

import type { AwakeStatus, ExecFn as Run } from './types/index.ts';
import { CAFFEINATE_ARGS, PMSET_DISABLESLEEP as PMSET } from './constants/index.ts';

/** Keeps the Mac awake (and, with the sudoers rule, awake with the lid closed) while sessions are active. */
export class Awake {
  private readonly run: Run;
  private readonly spawn: typeof nodeSpawn;
  private child: ChildProcess | null = null;
  private lid = false;
  private want = false;
  private queue: Promise<void> = Promise.resolve();

  constructor(run: Run, spawn: typeof nodeSpawn) {
    this.run = run;
    this.spawn = spawn;
  }

  async init(): Promise<void> {
    await this.run('sudo', [...PMSET, '0']).catch(() => ({ code: 1 }));
    this.lid = false;
  }

  /** Calls are serialised; each one reconciles to the most recent wish, so racing set(true)/set(false) can't strand lid sleep off. */
  set(active: boolean): Promise<void> {
    this.want = active;
    this.queue = this.queue.then(() => this.reconcile()).catch(() => {});
    return this.queue;
  }

  private async reconcile(): Promise<void> {
    if (this.want) {
      if (!this.child) {
        const c = this.spawn('caffeinate', [...CAFFEINATE_ARGS, '-w', String(process.pid)], { stdio: 'ignore' });
        c.on?.('exit', () => { if (this.child === c) this.child = null; });
        this.child = c;
      }
      if (!this.lid) {
        const r = await this.run('sudo', [...PMSET, '1']).catch(() => ({ code: 1 }));
        this.lid = r.code === 0;
      }
    }
    if (!this.want) {
      const c = this.child;
      this.child = null;
      c?.kill();
      if (this.lid) {
        await this.run('sudo', [...PMSET, '0']).catch(() => ({ code: 1 }));
        this.lid = false;
      }
    }
  }

  status(): AwakeStatus {
    return { holding: !!this.child, lidSleepDisabled: this.lid };
  }
}
