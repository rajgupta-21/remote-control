import { networkInterfaces } from 'node:os';

/** True for IPv4 in Tailscale's CGNAT range 100.64.0.0/10. */
export function isTailscale(ip: string): boolean {
  const m = ip.match(/^100\.(\d+)\.\d+\.\d+$/);
  return !!m && Number(m[1]) >= 64 && Number(m[1]) <= 127;
}

export function tailscaleIp(ifaces: ReturnType<typeof networkInterfaces> = networkInterfaces()): string | undefined {
  for (const list of Object.values(ifaces)) {
    for (const a of list ?? []) {
      if ((a.family === 'IPv4' || (a.family as unknown) === 4) && isTailscale(a.address)) return a.address;
    }
  }
  return undefined;
}
