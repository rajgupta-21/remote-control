// End-to-end check against a running `rc start` and the real kiro-cli.
// Usage: node daemon/scripts/smoke.ts [kiro|claude] [--tunnel]   → prints SMOKE OK
// --tunnel connects through the public Cloudflare URL instead of 127.0.0.1.
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import WebSocket from 'ws';
import { loadConfig } from '../src/config.ts';
import { LOCALHOST, TUNNEL_METRICS_PORT, TUNNEL_STATE_FILE, WS_PATH } from '../src/constants/index.ts';
import { rcHome } from '../src/config.ts';
import { TunnelWatch, wsUrl } from '../src/tunnel.ts';

const config = loadConfig();
const args = process.argv.slice(2);
const cli = args.find((a) => !a.startsWith('--')) ?? 'kiro';
const viaTunnel = args.includes('--tunnel');
const cwd = mkdtempSync(join(tmpdir(), 'rc-smoke-'));
// every exit path (process.exit included) removes the scratch repo
process.on('exit', () => rmSync(cwd, { recursive: true, force: true }));
execFileSync('git', ['init', '-q', '-b', 'main'], { cwd });
execFileSync('git', ['-c', 'user.email=s@s', '-c', 'user.name=s', 'commit', '-q', '--allow-empty', '-m', 'init'], { cwd });

let address = `ws://${LOCALHOST}:${config.port}${WS_PATH}`;
if (viaTunnel) {
  const t = await new TunnelWatch({ metricsPort: TUNNEL_METRICS_PORT, stateFile: join(rcHome(), TUNNEL_STATE_FILE) }).refresh();
  if (!t.url) { console.error('SMOKE FAIL: tunnel not running'); process.exit(1); }
  address = wsUrl(t.url);
}
console.log(`connecting to ${address}`);
const ws = new WebSocket(address);
let id = 0;
const waiters = new Map<number, (f: any) => void>();
const req = (type: string, body: object = {}) =>
  new Promise<any>((r) => { const i = ++id; waiters.set(i, r); ws.send(JSON.stringify({ id: i, type, ...body })); });
const fail = (why: string) => { console.error('SMOKE FAIL:', why); process.exit(1); };
setTimeout(() => fail('timed out after 180 s'), 180_000);

let sessionId = '';
ws.on('message', async (d) => {
  const f = JSON.parse(String(d));
  if (f.replyTo !== undefined) return waiters.get(f.replyTo)?.(f);
  if (f.type !== 'event' || f.sessionId !== sessionId) return;
  const e = f.event;
  console.log(`#${f.seq} ${e.kind}${e.state ? ' ' + e.state : ''}${e.update ? ' ' + e.update.sessionUpdate : ''}`);
  if (e.kind === 'permission') {
    const allow = e.request.options.find((o: any) => o.kind === 'allow_once');
    await req('permission', { sessionId, requestId: e.request.requestId, optionId: allow.optionId });
  }
  if (e.kind === 'error') fail(e.message);
  if (e.kind === 'turn_end') {
    const ch = await req('getChanges', { sessionId });
    const notes = ch.files?.find((x: any) => x.path === 'notes.txt');
    if (!notes?.fromSession) fail(`notes.txt not reported as a session change: ${JSON.stringify(ch)}`);
    await req('endSession', { sessionId });
    console.log('SMOKE OK');
    process.exit(0);
  }
});
ws.on('open', async () => {
  const h = await req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  if (!h.ok) fail(JSON.stringify(h.error));
  const r = await req('newSession', { cwd, cli, askBefore: 'risky', prompt: 'Create a file notes.txt containing one line: hello from the phone. Do nothing else.' });
  if (!r.ok) fail(JSON.stringify(r.error));
  sessionId = r.session.id;
});
ws.on('error', (e) => fail(`cannot connect — is rc start running? (${e.message})`));
