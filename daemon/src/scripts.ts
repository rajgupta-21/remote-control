// package.json scripts for the Terminal tab's shortcuts.
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

export type Scripts = { manager: 'npm' | 'pnpm' | 'yarn' | 'bun'; scripts: { name: string; cmd: string }[] };

export function listScripts(cwd: string): Scripts {
  const manager = existsSync(join(cwd, 'pnpm-lock.yaml')) ? 'pnpm'
    : existsSync(join(cwd, 'yarn.lock')) ? 'yarn'
    : existsSync(join(cwd, 'bun.lockb')) || existsSync(join(cwd, 'bun.lock')) ? 'bun' : 'npm';
  let scripts: Scripts['scripts'] = [];
  try {
    const pkg = JSON.parse(readFileSync(join(cwd, 'package.json'), 'utf8'));
    scripts = Object.entries(pkg.scripts ?? {}).filter(([, v]) => typeof v === 'string').map(([name, cmd]) => ({ name, cmd: cmd as string }));
  } catch { /* no package.json */ }
  return { manager, scripts };
}
