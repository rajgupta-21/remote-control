import { randomBytes, randomUUID } from 'node:crypto';
import { chmodSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { homedir, hostname } from 'node:os';
import { join } from 'node:path';

export type Config = {
  machineId: string;
  name: string;
  token: string;
  port: number;
  recentProjects: string[];
};

export function rcHome(): string {
  const dir = process.env.RC_HOME || join(homedir(), '.remote-control');
  if (!existsSync(dir)) mkdirSync(dir, { recursive: true, mode: 0o700 });
  return dir;
}

function configPath(): string {
  return join(rcHome(), 'config.json');
}

export function loadConfig(): Config {
  const file = configPath();
  if (existsSync(file)) {
    const c = JSON.parse(readFileSync(file, 'utf8')) as Partial<Config>;
    return {
      machineId: c.machineId ?? randomUUID(),
      name: c.name ?? defaultName(),
      token: c.token ?? randomBytes(32).toString('hex'),
      port: c.port ?? 7420,
      recentProjects: c.recentProjects ?? [],
    };
  }
  const c: Config = {
    machineId: randomUUID(),
    name: defaultName(),
    token: randomBytes(32).toString('hex'),
    port: 7420,
    recentProjects: [],
  };
  saveConfig(c);
  return c;
}

export function saveConfig(c: Config): void {
  const file = configPath();
  writeFileSync(file, JSON.stringify(c, null, 2), { mode: 0o600 });
  chmodSync(file, 0o600);
}

function defaultName(): string {
  return hostname().replace(/\.local$/, '');
}
