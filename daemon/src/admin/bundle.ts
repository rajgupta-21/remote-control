import type { Config } from '../types/index.ts';

const IPV4 = /\b(\d{1,3}\.\d{1,3}\.\d{1,3})\.\d{1,3}\b/g;

/** Hides every secret rc knows (compared by value, not by pattern) and the last part of IPv4 addresses. */
export function redactText(text: string, secrets: string[]): string {
  let out = text;
  for (const s of secrets) if (s && s.length >= 8) out = out.split(s).join('[hidden]');
  return out.replace(IPV4, '$1.x');
}

/** The settings that are safe to share: no token and no machine id. */
export function safeConfig(c: Config): Record<string, unknown> {
  const { token: _t, machineId: _m, recentProjects, ...rest } = c as Config & Record<string, unknown>;
  return { ...rest, recentProjectCount: Array.isArray(recentProjects) ? recentProjects.length : 0 };
}
