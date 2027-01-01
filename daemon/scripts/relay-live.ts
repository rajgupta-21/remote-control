/**
 * Starts the real relay (relay/, in Cloudflare's local runtime) and a real rc server with a fake agent, writes a pairing code
 * for them to a file and runs a command with RC_RELAY_PAIRING pointing at it. For the app's RelayLiveTest:
 *   node scripts/relay-live.ts -- sh -c 'cd ../android && ./gradlew :app:testDebugUnitTest --tests "*RelayLiveTest" --rerun'
 * With Chromium installed it also opens a page in a session's browser (RC_BROWSER_SESSION), for the live pictures.
 * Uses its own temporary home and free ports: it never touches your running rc.
 */
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const cmd = process.argv.slice(process.argv.indexOf('--') + 1);
if (!process.argv.includes('--') || !cmd.length) { console.error('usage: node scripts/relay-live.ts -- <command>'); process.exit(2); }
const home = mkdtempSync(join(tmpdir(), 'rc-relay-home-'));
process.env.RC_HOME = home;
const { startServer } = await import('../src/server.ts');
const { SessionManager } = await import('../src/sessions.ts');
const { Awake } = await import('../src/awake.ts');
const { loadConfig } = await import('../src/config.ts');
const { RelayHost } = await import('../src/relay.ts');
const { pairPayload } = await import('../src/pair.ts');
const { Phones } = await import('../src/phones.ts');

const { Client } = await import('@modelcontextprotocol/sdk/client/index.js');
const { StreamableHTTPClientTransport } = await import('@modelcontextprotocol/sdk/client/streamableHttp.js');
const { chromium } = await import('playwright-core');
const { fakeAdapter } = await import('../test/helpers.ts');
const { startShop } = await import('../test/fixtures/shop.ts');

const freePort = () => new Promise<number>((r) => { const s = createServer().listen(0, '127.0.0.1', () => { const p = (s.address() as { port: number }).port; s.close(() => r(p)); }); });
const relayDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'relay');
const port = await freePort(), relay = { url: `http://127.0.0.1:${port}`, key: 'k'.repeat(64) };
const worker = spawn(join(relayDir, 'node_modules', '.bin', 'wrangler'), ['dev', '--ip', '127.0.0.1', '--port', String(port), '--inspector-port', '0', '--var', `RELAY_KEY:${relay.key}`],
  { cwd: relayDir, stdio: 'ignore', detached: true, env: { ...process.env, CI: '1', WRANGLER_SEND_METRICS: 'false' } });
const wait = async (ok: () => boolean | Promise<boolean>) => {
  for (const end = Date.now() + 40_000; !(await ok());) { if (Date.now() > end) throw new Error('timeout'); await new Promise((r) => setTimeout(r, 100)); }
};

let code = 1;
try {
  await wait(() => fetch(`${relay.url}/health`).then((r) => r.ok, () => false));
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  let host: InstanceType<typeof RelayHost>;
  const srv = await startServer({
    config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'linux', tunnel: () => ({ url: null, healthy: false }), home, admin: false,
    knowledge: { home, claudeRoot: join(home, 'projects') }, relay: { config: relay, status: () => host.status() },
  });
  host = new RelayHost({ config, relay, port: srv.port });
  host.start();
  await wait(() => host.status().connected);
  const file = join(home, 'pairing.json');
  // rc's own address stands in for the tunnel, which only passes the same WebSocket on
  writeFileSync(file, JSON.stringify({ ...JSON.parse(pairPayload(config, null, relay, new Phones(home).pairing())), url: `ws://127.0.0.1:${srv.port}/v1` }), { mode: 0o600 });
  let browserSession: string | undefined, shop: Awaited<ReturnType<typeof startShop>> | undefined, agent: InstanceType<typeof Client> | undefined;
  if (existsSync(chromium.executablePath())) {
    shop = await startShop();
    const cwd = join(home, 'work'); mkdirSync(cwd);
    const s = await sessions.create({ cwd, cli: 'fake', askBefore: 'risky', title: 'Tickets' });
    const [entry] = (sessions as any).mcp.serverFor(s.id, s.cwd);
    agent = new Client({ name: 'live', version: '0' });
    await agent.connect(new StreamableHTTPClientTransport(new URL(entry.url), { requestInit: { headers: { authorization: entry.headers[0].value } } }));
    await agent.callTool({ name: 'browser_open', arguments: { url: `${shop.url}/book` } });
    browserSession = s.id;
  }
  code = await new Promise<number>((r) => spawn(cmd[0], cmd.slice(1), { stdio: 'inherit', env: { ...process.env, RC_HOME: undefined, RC_RELAY_PAIRING: file, RC_BROWSER_SESSION: browserSession } }).on('exit', (c) => r(c ?? 1)));
  await agent?.close().catch(() => {});
  await sessions.endAll();
  shop?.stop();
  host.stop();
  await srv.close();
} catch (e) { console.error(e); } finally {
  try { process.kill(-worker.pid!, 'SIGKILL'); } catch { /* gone */ }
  rmSync(home, { recursive: true, force: true });
}
process.exit(code);
