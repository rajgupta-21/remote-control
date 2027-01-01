import { wsUrl } from './tunnel.ts';
import type { RelayConfig } from './relaylink.ts';
import type { Config, PairPayload } from './types/index.ts';

/** `sealed`: this rc understands sealed messages on the tunnel, so the phone never sends the token readable. [httpsUrl]: the tunnel's address, or null when it is not up (then the phone uses the relay). [device]: this computer's key and a code that adds one phone (see phones.ts). */
export function pairPayload(c: Config, httpsUrl: string | null, relay: RelayConfig | null = null, device: { key: string; code: string } | null = null): string {
  const p: PairPayload = { v: 2, url: httpsUrl ? wsUrl(httpsUrl) : '', token: c.token, name: c.name, id: c.machineId, sealed: true, ...(device ?? {}), ...(relay ? { relay } : {}) };
  return JSON.stringify(p);
}
