import { wsUrl } from './tunnel.ts';
import type { Config, PairPayload } from './types/index.ts';

export function pairPayload(c: Config, httpsUrl: string): string {
  const p: PairPayload = { v: 2, url: wsUrl(httpsUrl), token: c.token, name: c.name, id: c.machineId };
  return JSON.stringify(p);
}
