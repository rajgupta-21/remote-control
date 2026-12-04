import type { Config, PairPayload } from './types/index.ts';

export function pairPayload(c: Config, host: string): string {
  const p: PairPayload = { v: 1, host, port: c.port, token: c.token, name: c.name, id: c.machineId };
  return JSON.stringify(p);
}
