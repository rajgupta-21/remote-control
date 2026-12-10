// Event rules for schedules, checked by polling (no webhooks needed): a new commit on a branch,
// changed files, or a test command that starts failing. Each probe returns a signature; a change fires once.
import { exec } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readdirSync, statSync } from 'node:fs';
import { join } from 'node:path';

import { git } from './git.ts';
import { HIDDEN_ENTRIES, TRIGGER_FILES_CAP, TRIGGER_TEST_OUTPUT_TAIL, TRIGGER_TEST_TIMEOUT_MS } from './constants/index.ts';
import { safeResolve } from './files.ts';

export type TriggerProbe = {
  /** Local branch head plus, with `remote`, the remote branch head. */
  commit(cwd: string, branch: string, remote: boolean): Promise<string>;
  /** Changes whenever a file under `paths` is added, removed or modified. */
  files(cwd: string, paths: string[]): Promise<string>;
  /** Runs the command; `failing` when it exits non-zero. */
  test(cwd: string, command: string): Promise<{ failing: boolean; output: string }>;
};

export const realProbe: TriggerProbe = {
  async commit(cwd, branch, remote) {
    const local = (await git(cwd, ['rev-parse', '--verify', '--quiet', `refs/heads/${branch}`], [0, 1])).trim();
    if (!remote) return local;
    const r = await git(cwd, ['ls-remote', 'origin', `refs/heads/${branch}`], [0, 2]).catch(() => '');
    return `${local}|${r.split('\t')[0]?.trim() ?? ''}`;
  },
  async files(cwd, paths) {
    const h = createHash('sha256');
    let n = 0;
    const walk = (abs: string, rel: string) => {
      if (n >= TRIGGER_FILES_CAP) return;
      let st;
      try { st = statSync(abs); } catch { h.update(`${rel}:missing\n`); return; }
      if (st.isDirectory()) {
        for (const name of readdirSync(abs).sort()) if (!HIDDEN_ENTRIES.has(name)) walk(join(abs, name), `${rel}/${name}`);
      } else {
        n++;
        h.update(`${rel}:${st.size}:${st.mtimeMs}\n`);
      }
    };
    for (const p of paths) walk(safeResolve(cwd, p), p);
    return h.digest('hex');
  },
  test(cwd, command) {
    return new Promise((resolve) => {
      exec(command, { cwd, timeout: TRIGGER_TEST_TIMEOUT_MS, maxBuffer: 8 * 1024 * 1024 }, (err, stdout, stderr) => {
        const output = `${stdout}${stderr}`.slice(-TRIGGER_TEST_OUTPUT_TAIL);
        resolve({ failing: !!err, output });
      });
    });
  },
};
