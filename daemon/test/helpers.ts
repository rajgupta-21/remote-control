import { mkdtempSync, readdirSync, rmSync, statSync } from 'node:fs';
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
  if (!exitHooked) {
    exitHooked = true;
    process.on('exit', cleanupTempDirs);
    // a killed test run (Ctrl+C, timeout) skips 'exit': clean up, then die by the same signal
    for (const s of ['SIGINT', 'SIGTERM'] as const) process.once(s, () => { cleanupTempDirs(); process.kill(process.pid, s); });
  }
  return dir;
}

/** Every prefix passed to tempDir() in daemon/test (a test checks this list against the sources). Never includes `rc-update-`. */
export const TEMP_PREFIXES = [
  'rc-acp-', 'rc-adm-', 'rc-ai-', 'rc-cm-home-', 'rc-all-a-', 'rc-all-b-', 'rc-att-', 'rc-bare-', 'rc-board-', 'rc-board-proj-', 'rc-clone-', 'rc-ct-', 'rc-ct-proj-', 'rc-cwd-', 'rc-empty-',
  'rc-files-', 'rc-fw-', 'rc-git-', 'rc-grep-busy-', 'rc-hook-proj-', 'rc-hyg-', 'rc-kc-', 'rc-kh-', 'rc-khome-', 'rc-kiro-', 'rc-kproj-', 'rc-link-',
  'rc-log-', 'rc-logs-', 'rc-mem-home-', 'rc-mem-proj-', 'rc-mcp-cwd-', 'rc-mcp-git-', 'rc-mcp-home-', 'rc-nogit-', 'rc-none-', 'rc-notes-', 'rc-out-', 'rc-personal-', 'rc-phones-', 'rc-browser-',
  'rc-fakebin-', 'rc-relay-home-', 'rc-relaycode-', 'rc-relayset-', 'rc-tun-', 'rc-pkg-', 'rc-pol-', 'rc-proj-', 'rc-real-', 'rc-repo-', 'rc-s-', 'rc-sched-proj-', 'rc-search-', 'rc-sess-', 'rc-share-', 'rc-srv-',
  'rc-srv-home-', 'rc-srv-mcp-', 'rc-test-', 'rc-trig-', 'rc-upd-', 'rc-upd-broken-', 'rc-upd-lone-', 'rc-upd-plain-', 'rc-upd-sweep-',
  'rc-rules-home-', 'rc-rules-proj-', 'rc-usage-', 'rc-vault-', 'rc-ver-', 'rc-ver-git-', 'rc-write-', 'rc-wt-', 'rc-wts-',
];

/** Removes leftovers of crashed test runs: folders in [base] starting with a test prefix and untouched for [maxAgeMs]. Never throws. */
export function sweepStaleTempDirs(base: string = tmpdir(), maxAgeMs = 2 * 60 * 60 * 1000, now = Date.now()): void {
  try {
    for (const name of readdirSync(base)) {
      if (name.startsWith('rc-update-') || !TEMP_PREFIXES.some((p) => name.startsWith(p))) continue;
      try {
        const full = join(base, name);
        if (now - statSync(full).mtimeMs > maxAgeMs) rmSync(full, { recursive: true, force: true });
      } catch { /* in use or already gone */ }
    }
  } catch { /* unreadable base */ }
}
sweepStaleTempDirs();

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
