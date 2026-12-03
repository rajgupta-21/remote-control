import type { ChildProcess, spawn as nodeSpawn } from 'node:child_process';

type Run = (cmd: string, args: string[]) => Promise<{ code: number }>;
const PMSET = ['-n', '/usr/bin/pmset', '-a', 'disablesleep'];

/** Keeps the Mac awake (and, with the sudoers rule, awake with the lid closed) while sessions are active. */
export class Awake {
  private readonly run: Run;
  private readonly spawn: typeof nodeSpawn;
  private child: ChildProcess | null = null;
  private lid = false;

  constructor(run: Run, spawn: typeof nodeSpawn) {
    this.run = run;
    this.spawn = spawn;
  }

  async init(): Promise<void> {
    await this.run('sudo', [...PMSET, '0']).catch(() => ({ code: 1 }));
    this.lid = false;
  }

  async set(active: boolean): Promise<void> {
    if (active) {
      if (this.child) return;
      this.child = this.spawn('caffeinate', ['-i', '-s'], { stdio: 'ignore' });
      this.child.on?.('exit', () => { this.child = null; });
      const r = await this.run('sudo', [...PMSET, '1']).catch(() => ({ code: 1 }));
      this.lid = r.code === 0;
    } else {
      if (!this.child && !this.lid) return;
      this.child?.kill();
      this.child = null;
      if (this.lid) await this.run('sudo', [...PMSET, '0']).catch(() => ({ code: 1 }));
      this.lid = false;
    }
  }

  status(): { holding: boolean; lidSleepDisabled: boolean } {
    return { holding: !!this.child, lidSleepDisabled: this.lid };
  }
}
