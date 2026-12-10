// The board web page (one file, shared by the phone's WebView and client links) and small helpers.
import { execFile } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

import { DAEMON_DIR } from './version.ts';
import { RcError } from './errors.ts';

/** daemon/web/board.html, read fresh each time so an update is picked up. */
export function boardPage(): string {
  return readFileSync(join(DAEMON_DIR, 'web', 'board.html'), 'utf8');
}

/** `gh issue create` in [cwd]; resolves with the new issue's URL. */
export function ghIssue(cwd: string, title: string, body: string): Promise<string> {
  return new Promise((resolve, reject) => {
    execFile('gh', ['issue', 'create', '--title', title || 'Design comment', '--body', body], { cwd, timeout: 60_000 }, (err, stdout, stderr) => {
      if (err) return reject(new RcError('cli_error', `couldn't create the issue: ${String(stderr || err.message).trim().split('\n')[0]}`));
      const url = String(stdout).trim().split('\n').pop() ?? '';
      resolve(url);
    });
  });
}
