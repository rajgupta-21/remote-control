import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

export function tempHome(): string {
  const dir = mkdtempSync(join(tmpdir(), 'rc-test-'));
  process.env.RC_HOME = dir;
  return dir;
}

import { spawn } from 'node:child_process';
import type { CliAdapter } from '../src/adapters/types.ts';

const FAKE = join(import.meta.dirname, 'fake-agent.ts');
export const fakeAdapter: CliAdapter = {
  id: 'fake',
  name: 'fake',
  detect: async () => ({ id: 'fake', name: 'fake', installed: true, version: '0.0.1', loggedIn: true }),
  spawn: ({ cwd }) => spawn(process.execPath, [FAKE], { cwd, stdio: ['pipe', 'pipe', 'inherit'] }),
};

export function until(fn: () => boolean, ms = 3000): Promise<void> {
  return new Promise((resolve, reject) => {
    const t0 = Date.now();
    const tick = () => (fn() ? resolve() : Date.now() - t0 > ms ? reject(new Error('timeout')) : setTimeout(tick, 10));
    tick();
  });
}
