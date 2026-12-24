import type { ChildProcess, spawn as nodeSpawn } from 'node:child_process';
import { execFileSync } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, readFileSync, unlinkSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { createInterface } from 'node:readline';
import { Unsupported } from './errors.ts';
import type { OsKind, TunnelStatus } from './types/index.ts';
import {
  CLOUDFLARED_BIN,
  CLOUDFLARED_RELEASES,
  RC_BIN_DIRNAME,
  TUNNEL_FAILS_BEFORE_RESTART,
  TUNNEL_FETCH_TIMEOUT_MS,
  TUNNEL_GONE_BEFORE_RESTART,
  TUNNEL_HEALTH_MS,
  WS_PATH,
} from './constants/index.ts';

const QUICK_URL = /https:\/\/[a-z0-9-]+\.trycloudflare\.com/;

/** Cloudflare deletes a quick tunnel that stays disconnected for a while (sleep, network loss); cloudflared then retries forever. */
const TUNNEL_GONE = /Tunnel not found/;

export function parseQuickTunnelUrl(line: string): string | null {
  return line.match(QUICK_URL)?.[0] ?? null;
}

export function wsUrl(httpsUrl: string): string {
  return httpsUrl.replace(/^https:/, 'wss:').replace(/\/$/, '') + WS_PATH;
}

export function cloudflaredAsset(os: OsKind, arch: string): { url: string; archive: 'tgz' | null; exe: string } {
  const a = arch === 'x64' ? 'amd64' : arch === 'arm64' ? 'arm64' : null;
  if (!a) throw new Unsupported(`no cloudflared build for ${arch}`);
  if (os === 'mac') return { url: `${CLOUDFLARED_RELEASES}cloudflared-darwin-${a}.tgz`, archive: 'tgz', exe: CLOUDFLARED_BIN };
  if (os === 'windows') {
    if (a !== 'amd64') throw new Unsupported(`no cloudflared build for Windows ${arch}`);
    return { url: `${CLOUDFLARED_RELEASES}cloudflared-windows-amd64.exe`, archive: null, exe: `${CLOUDFLARED_BIN}.exe` };
  }
  return { url: `${CLOUDFLARED_RELEASES}cloudflared-linux-${a}`, archive: null, exe: CLOUDFLARED_BIN };
}

/** PATH first, then the copy `rc install` downloads into ~/.remote-control/bin. */
export function findCloudflared(home: string, which: (bin: string) => string | null): string | null {
  const onPath = which(CLOUDFLARED_BIN);
  if (onPath) return onPath;
  for (const exe of [CLOUDFLARED_BIN, `${CLOUDFLARED_BIN}.exe`]) {
    const p = join(home, RC_BIN_DIRNAME, exe);
    if (existsSync(p)) return p;
  }
  return null;
}

/** `which` that works on macOS, Linux/WSL and Windows. */
export function whichBin(bin: string): string | null {
  try {
    const out = execFileSync(process.platform === 'win32' ? 'where' : 'which', [bin], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] });
    return out.split(/\r?\n/)[0]?.trim() || null;
  } catch {
    return null;
  }
}

export async function downloadCloudflared(os: OsKind, arch: string, home: string, fetchFn: typeof fetch = fetch): Promise<string> {
  const asset = cloudflaredAsset(os, arch);
  const dir = join(home, RC_BIN_DIRNAME);
  mkdirSync(dir, { recursive: true });
  const res = await fetchFn(asset.url);
  if (!res.ok) throw new Error(`download failed: HTTP ${res.status}`);
  const bytes = Buffer.from(await res.arrayBuffer());
  const dest = join(dir, asset.exe);
  if (asset.archive === 'tgz') {
    const tgz = join(dir, 'cloudflared.tgz');
    writeFileSync(tgz, bytes);
    execFileSync('tar', ['-xzf', tgz, '-C', dir]);
    unlinkSync(tgz);
  } else {
    writeFileSync(dest, bytes);
  }
  chmodSync(dest, 0o755);
  return dest;
}

/**
 * Body of `rc tunnel`: run cloudflared in the foreground, record its URL, exit when it exits (the service restarts us).
 * If Cloudflare has deleted the quick tunnel, cloudflared never recovers on its own, so it is stopped and a new tunnel
 * (new address) is created on restart.
 */
export function runTunnel(o: { bin: string; port: number; metricsPort: number; stateFile: string; spawn: typeof nodeSpawn }): Promise<number> {
  return new Promise((resolve) => {
    const child: ChildProcess = o.spawn(
      o.bin,
      // HTTP/2 (TCP) instead of the default QUIC (UDP): some Wi-Fi networks drop QUIC, and cloudflared then retries forever.
      ['tunnel', '--protocol', 'http2', '--url', `http://127.0.0.1:${o.port}`, '--no-autoupdate', '--metrics', `127.0.0.1:${o.metricsPort}`],
      { stdio: ['ignore', 'pipe', 'pipe'] },
    );
    let gone = 0;
    const onLine = (line: string) => {
      process.stderr.write(line + '\n');
      const url = parseQuickTunnelUrl(line);
      if (url) writeFileSync(o.stateFile, JSON.stringify({ url, pid: child.pid, startedAt: Date.now() }));
      if (TUNNEL_GONE.test(line) && ++gone === TUNNEL_GONE_BEFORE_RESTART) {
        console.error('[rc] Cloudflare deleted this tunnel — restarting cloudflared (the address will change; run rc pair)');
        child.kill();
      }
    };
    for (const s of [child.stdout, child.stderr]) if (s) createInterface({ input: s }).on('line', onLine);
    child.on('exit', (code) => resolve(code ?? 1));
    child.on('error', () => resolve(1));
  });
}

type WatchOpts = {
  metricsPort: number;
  stateFile: string;
  fetchFn?: typeof fetch;
  kill?: (pid: number) => void;
  onChange?: (s: TunnelStatus) => void;
};

/** The daemon's view of the tunnel: live URL from cloudflared's metrics, health through the public URL. */
export class TunnelWatch {
  private readonly o: WatchOpts;
  private current: TunnelStatus = { url: null, healthy: false };
  private fails = 0;
  private timer: NodeJS.Timeout | null = null;

  constructor(o: WatchOpts) {
    this.o = o;
  }

  status(): TunnelStatus {
    return this.current;
  }

  private async get(url: string): Promise<Response> {
    const f = this.o.fetchFn ?? fetch;
    return f(url, { signal: AbortSignal.timeout(TUNNEL_FETCH_TIMEOUT_MS) });
  }

  async refresh(): Promise<TunnelStatus> {
    let next: TunnelStatus = { url: null, healthy: false };
    try {
      const m = (await (await this.get(`http://127.0.0.1:${this.o.metricsPort}/quicktunnel`)).json()) as { hostname?: string };
      if (m.hostname) next = { url: `https://${m.hostname}`, healthy: false };
    } catch {}
    if (next.url) {
      try {
        const r = await this.get(`${next.url}/healthz`);
        next.healthy = r.ok && (await r.text()) === 'ok';
      } catch {}
      // Only blame the tunnel when cloudflared says it is connected to Cloudflare. If the computer is offline,
      // cloudflared reconnects with the same hostname on its own — restarting it would change the address.
      if (next.healthy) this.fails = 0;
      else if (await this.edgeConnected()) this.fails += 1;
      if (this.fails >= TUNNEL_FAILS_BEFORE_RESTART) {
        this.fails = 0;
        const pid = this.statePid();
        if (pid) {
          console.error(`[rc] tunnel ${next.url} unreachable ${TUNNEL_FAILS_BEFORE_RESTART}× — restarting cloudflared (the address will change; run rc pair)`);
          try { (this.o.kill ?? ((p) => process.kill(p)))(pid); } catch {}
        }
      }
    } else {
      this.fails = 0;
    }
    if (next.url !== this.current.url || next.healthy !== this.current.healthy) {
      this.current = next;
      this.o.onChange?.(next);
    }
    return next;
  }

  private async edgeConnected(): Promise<boolean> {
    try {
      return (await this.get(`http://127.0.0.1:${this.o.metricsPort}/ready`)).ok;
    } catch {
      return false;
    }
  }

  private statePid(): number | null {
    try {
      return Number(JSON.parse(readFileSync(this.o.stateFile, 'utf8')).pid) || null;
    } catch {
      return null;
    }
  }

  start(intervalMs = TUNNEL_HEALTH_MS): void {
    void this.refresh();
    this.timer = setInterval(() => void this.refresh(), intervalMs);
    this.timer.unref();
  }

  stop(): void {
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
  }
}
