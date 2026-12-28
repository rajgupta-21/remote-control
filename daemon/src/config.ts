import { execFile } from 'node:child_process';
import { randomBytes, randomUUID } from 'node:crypto';
import { chmodSync, existsSync, mkdirSync, readFileSync, renameSync, unlinkSync, writeFileSync } from 'node:fs';
import { homedir, hostname } from 'node:os';
import { join } from 'node:path';

import type { Config } from './types/index.ts';
import { CONFIG_FILE, DEFAULT_PORT, LID_TIMEOUT_CHOICES, RC_HOME_DIRNAME } from './constants/index.ts';

export type { Config };

export function rcHome(): string {
  const dir = process.env.RC_HOME || join(homedir(), RC_HOME_DIRNAME);
  if (!existsSync(dir)) mkdirSync(dir, { recursive: true, mode: 0o700 });
  return dir;
}

function configPath(): string {
  return join(rcHome(), CONFIG_FILE);
}

export function loadConfig(): Config {
  const file = configPath();
  if (existsSync(file)) {
    let c: Partial<Config>;
    try {
      c = JSON.parse(readFileSync(file, 'utf8')) as Partial<Config>;
      if (!c || typeof c !== 'object' || Array.isArray(c)) throw new Error('not an object');
    } catch (e: any) {
      throw new Error(`Can't read ${file} (${e?.message ?? e}). Fix the file, or delete it and run rc install and rc pair again.`);
    }
    const config: Config = {
      machineId: c.machineId ?? randomUUID(),
      name: c.name ?? defaultName(),
      token: c.token ?? randomBytes(32).toString('hex'),
      port: c.port ?? DEFAULT_PORT,
      recentProjects: c.recentProjects ?? [],
      ...(typeof c.lidProtection === 'boolean' ? { lidProtection: c.lidProtection } : {}),
      ...(typeof c.lidTimeoutMin === 'number' && LID_TIMEOUT_CHOICES.includes(c.lidTimeoutMin) ? { lidTimeoutMin: c.lidTimeoutMin } : {}),
      ...(typeof c.adminPortal === 'boolean' ? { adminPortal: c.adminPortal } : {}),
      ...(typeof c.adminPort === 'number' && Number.isInteger(c.adminPort) && c.adminPort >= 0 && c.adminPort <= 65535 ? { adminPort: c.adminPort } : {}),
    };
    // A token we just made up would be a different one on every start until something saved it: save it now.
    if (c.token === undefined || c.machineId === undefined) saveConfig(config);
    return config;
  }
  const c: Config = {
    machineId: randomUUID(),
    name: defaultName(),
    token: randomBytes(32).toString('hex'),
    port: DEFAULT_PORT,
    recentProjects: [],
  };
  saveConfig(c);
  return c;
}

/** Writes a temp file, then renames it over config.json, so a crash never leaves a half-written file (the daemon could not start with one). */
export function saveConfig(c: Config): void {
  const file = configPath();
  const tmp = `${file}.tmp`;
  try {
    writeFileSync(tmp, JSON.stringify(c, null, 2), { mode: 0o600 });
    chmodSync(tmp, 0o600);
    renameSync(tmp, file);
  } catch (e) {
    try { unlinkSync(tmp); } catch { /* nothing to clean */ }
    throw e;
  }
  chmodSync(file, 0o600);
  // chmod is a no-op on Windows; restrict the file to the current user instead (best effort).
  if (process.platform === 'win32' && process.env.USERNAME) {
    execFile('icacls', [file, '/inheritance:r', '/grant:r', `${process.env.USERNAME}:F`], () => {});
  }
}

function defaultName(): string {
  return hostname().replace(/\.local$/, '');
}
