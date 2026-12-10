// Which code this daemon runs: package version plus git short sha. `rc update` compares against it.
import { execFileSync } from 'node:child_process';
import { readFileSync, realpathSync } from 'node:fs';
import { join } from 'node:path';

import { GIT_VERSION_TIMEOUT_MS } from './constants/index.ts';
import type { DaemonVersion } from './types/index.ts';

/** The `daemon/` folder this code runs from; its parent is the repository root. */
export const DAEMON_DIR = join(import.meta.dirname, '..');

/** Reads the version of the daemon folder [dir] (whose parent is the repo root). Never throws: unknown parts are left out. */
export function readVersion(dir: string): DaemonVersion {
  let pkg = 'unknown';
  try {
    const v = (JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8')) as { version?: unknown }).version;
    if (typeof v === 'string' && v) pkg = v;
  } catch { /* missing or broken package.json */ }
  try {
    const git = (...args: string[]) => execFileSync('git', args, { cwd: dir, timeout: GIT_VERSION_TIMEOUT_MS, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
    // Only our own checkout counts: git also finds an unrelated repo higher up (e.g. a home folder tracked as dotfiles).
    const [top, sha] = git('rev-parse', '--show-toplevel', '--short', 'HEAD').split('\n');
    if (top && realpathSync(top) === realpathSync(join(dir, '..')) && sha && /^[0-9a-f]{7,40}$/.test(sha)) return { package: pkg, commit: sha };
  } catch { /* not a git checkout, or git missing */ }
  return { package: pkg };
}

let cached: DaemonVersion | null = null;

/** This daemon's version, computed once (the code on disk can change, but the running code does not). */
export function daemonVersion(): DaemonVersion {
  return (cached ??= readVersion(DAEMON_DIR));
}
