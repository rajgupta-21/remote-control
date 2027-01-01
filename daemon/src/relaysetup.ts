import { spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { chmodSync, existsSync, mkdtempSync, readFileSync, renameSync, rmSync, unlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { RELAY_FILE } from './constants/index.ts';
import { relayRoom } from './relaycrypto.ts';
import type { RelayConfig } from './relaylink.ts';

/** https only: the key travels in a header. Plain http is for tests on this computer. */
const URL_OK = /^(https:\/\/[a-z0-9.-]+|http:\/\/127\.0\.0\.1:\d+)$/;

/**
 * The relay's address and key live in their own file: a running daemon rewrites config.json from memory, which would
 * lose a setting that `rc relay setup` had just added. Null when no relay is set up or the file can't be used.
 */
export function loadRelay(home: string): RelayConfig | null {
  const file = join(home, RELAY_FILE);
  if (!existsSync(file)) return null;
  try {
    const r = JSON.parse(readFileSync(file, 'utf8')) as Partial<RelayConfig>;
    if (typeof r.url === 'string' && URL_OK.test(r.url) && typeof r.key === 'string' && r.key.length >= 32) return { url: r.url, key: r.key };
  } catch { /* reported below */ }
  console.error(`[rc] ${file} can't be used. Run rc relay setup again.`);
  return null;
}

export function saveRelay(home: string, r: RelayConfig): void {
  const file = join(home, RELAY_FILE), tmp = `${file}.tmp`;
  writeFileSync(tmp, JSON.stringify(r, null, 2), { mode: 0o600 });
  chmodSync(tmp, 0o600);
  renameSync(tmp, file);
}

export function removeRelay(home: string): boolean {
  const file = join(home, RELAY_FILE);
  if (!existsSync(file)) return false;
  unlinkSync(file);
  return true;
}

/** Asks the relay who is in this computer's room. Also proves that the address and the key are right. */
export async function askRelay(r: RelayConfig, token: string, fetchFn: typeof fetch = fetch): Promise<{ ok: true; computer: boolean; phones: number } | { ok: false; status: number | null }> {
  try {
    const res = await fetchFn(`${r.url}/r/${relayRoom(token)}/status`, { headers: { authorization: `Bearer ${r.key}` }, signal: AbortSignal.timeout(8_000) });
    if (!res.ok) return { ok: false, status: res.status };
    return { ok: true, ...((await res.json()) as { computer: boolean; phones: number }) };
  } catch {
    return { ok: false, status: null };
  }
}

/** The address in the file wrangler writes about a deploy (one JSON object per line). */
export function deployedUrl(output: string): string | null {
  for (const line of output.split('\n')) {
    try {
      const o = JSON.parse(line) as { type?: string; targets?: string[] };
      const t = o.type === 'deploy' ? o.targets?.find((x) => x.includes('.workers.dev')) ?? o.targets?.[0] : undefined;
      const url = t && (/^https?:/.test(t) ? t : `https://${t}`).replace(/\/$/, '');
      if (url && URL_OK.test(url)) return url;
    } catch { /* not a line of ours */ }
  }
  return null;
}

/** `rc relay setup`: puts the relay into the user's own Cloudflare account. Running it again updates the relay and keeps its key. */
export async function setupRelay(home: string, token: string, relayDir: string): Promise<boolean> {
  if (!existsSync(join(relayDir, 'wrangler.jsonc'))) { console.error(`The relay's code is missing: ${relayDir}`); return false; }
  const key = loadRelay(home)?.key ?? randomBytes(32).toString('hex');
  const out = mkdtempSync(join(tmpdir(), 'rc-relay-'));
  const wrangler = (args: string[], input?: string) => spawnSync('npx', ['--yes', 'wrangler@4', ...args], {
    cwd: relayDir, shell: process.platform === 'win32', input, stdio: [input === undefined ? 'inherit' : 'pipe', 'inherit', 'inherit'],
    env: { ...process.env, WRANGLER_OUTPUT_FILE_PATH: join(out, 'deploy.ndjson'), WRANGLER_SEND_METRICS: 'false' },
  }).status === 0;
  try {
    console.log('Putting the relay into your Cloudflare account. If you are not signed in, your browser opens for that.\n');
    if (!wrangler(['deploy'])) { console.error("\nCloudflare didn't accept the relay. The lines above say why. Fix that, then run rc relay setup again."); return false; }
    const url = deployedUrl(existsSync(join(out, 'deploy.ndjson')) ? readFileSync(join(out, 'deploy.ndjson'), 'utf8') : '');
    if (!url) { console.error("\nThe relay is deployed, but its address wasn't reported. Check that your account has a workers.dev address (Cloudflare dashboard, Workers & Pages), then run rc relay setup again."); return false; }
    // The key goes through stdin, so it never shows in the list of running programs.
    if (!wrangler(['secret', 'put', 'RELAY_KEY'], key)) { console.error("\nThe relay's key couldn't be saved. Run rc relay setup again."); return false; }
    process.stdout.write('\nWaiting for the relay');
    for (let i = 0; i < 40; i++) {
      if ((await askRelay({ url, key }, token)).ok) {
        saveRelay(home, { url, key });
        console.log(`\n\nThe relay is ready: ${url}`);
        return true;
      }
      process.stdout.write('.');
      await new Promise((r) => setTimeout(r, 3_000));
    }
    console.error('\nThe relay is deployed but does not answer yet. A new workers.dev address can take a few minutes. Run rc relay setup again then.');
    return false;
  } finally {
    rmSync(out, { recursive: true, force: true });
  }
}
