import { chmodSync, writeFileSync } from 'node:fs';
import { randomBytes } from 'node:crypto';
import { join } from 'node:path';
import { spawn as nodeSpawn } from 'node:child_process';

import { ADMIN_LAUNCH_FILE, ADMIN_LAUNCH_TTL_MS, ADMIN_PORT } from '../constants/index.ts';
import type { OsKind } from '../types/index.ts';
import { sha256 } from './session.ts';

/** Writes the one-time launch file (mode 0600) and returns the page address. The code is in the fragment (#...), which browsers never send to a server. */
export function writeLaunch(home: string, port: number | undefined, now = Date.now()): { code: string; url: string } {
  const code = randomBytes(16).toString('hex');
  const file = join(home, ADMIN_LAUNCH_FILE);
  writeFileSync(file, JSON.stringify({ codeHash: sha256(code), expiresAt: now + ADMIN_LAUNCH_TTL_MS }), { mode: 0o600 });
  chmodSync(file, 0o600);
  return { code, url: `http://localhost:${port ?? ADMIN_PORT}/#${code}` };
}

/** The command that opens [url] in the user's browser on this OS, or null. WSL uses Windows' own opener. */
export function openerFor(os: OsKind): { cmd: string; args: (url: string) => string[] } | null {
  if (os === 'mac') return { cmd: 'open', args: (u) => [u] };
  if (os === 'wsl') return { cmd: 'cmd.exe', args: (u) => ['/c', 'start', '', u] };
  if (os === 'windows') return { cmd: 'cmd', args: (u) => ['/c', 'start', '', u] };
  if (os === 'linux') return { cmd: 'xdg-open', args: (u) => [u] };
  return null;
}

/** Best effort: true if an opener was started. The caller always prints the URL too. */
export function openBrowser(url: string, os: OsKind, spawn: typeof nodeSpawn = nodeSpawn): boolean {
  const o = openerFor(os);
  if (!o) return false;
  try {
    const c = spawn(o.cmd, o.args(url), { stdio: 'ignore', detached: true });
    c.on?.('error', () => {});
    c.unref?.();
    return true;
  } catch {
    return false;
  }
}
