import { execFile } from 'node:child_process';
import { cliCommand } from '../platform/spawn.ts';
import { GIT_NET_TIMEOUT_MS } from '../constants/index.ts';

/** Run a CLI once and return its stdout (commit-message suggestions). `input` goes to stdin. */
export function oneShot(cmd: string, args: string[], cwd: string, input?: string): Promise<string> {
  return new Promise((resolve, reject) => {
    const c = cliCommand(cmd, args);
    const child = execFile(c.cmd, c.args, { cwd, shell: c.shell, timeout: GIT_NET_TIMEOUT_MS, maxBuffer: 4 * 1024 * 1024 }, (err, stdout, stderr) => {
      if (err) return reject(new Error((err as any).killed ? 'the agent took too long to answer' : String(stderr).trim().split('\n')[0] || err.message));
      resolve(String(stdout));
    });
    child.stdin?.end(input ?? '');
  });
}
