import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const made = new Set<string>();
let exitHooked = false;

/** Deletes every folder tempDir made so far in this process, including ones other tests in the file still use: call it only when nothing created earlier is needed any more. */
export function cleanupTempDirs(): void {
  for (const p of made) rmSync(p, { recursive: true, force: true });
  made.clear();
}

/**
 * A fresh folder under the OS temp dir, deleted when the test process exits (or on cleanupTempDirs()).
 * /tmp is small and often RAM-backed: tests must never leave folders there, so never call mkdtempSync(tmpdir()) directly.
 */
export function tempDir(prefix: string): string {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  made.add(dir);
  if (!exitHooked) { exitHooked = true; process.on('exit', cleanupTempDirs); }
  return dir;
}

export function tempHome(): string {
  const dir = tempDir('rc-test-');
  process.env.RC_HOME = dir;
  return dir;
}

import { spawn } from 'node:child_process';
import type { CliAdapter } from '../src/types/index.ts';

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
