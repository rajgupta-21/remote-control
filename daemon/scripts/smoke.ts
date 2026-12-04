// End-to-end check against a running `rc start` and the real kiro-cli.
// Usage: node daemon/scripts/smoke.ts [kiro|claude]   → prints SMOKE OK
import { execFileSync } from 'node:child_process';
import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import WebSocket from 'ws';
import { loadConfig } from '../src/config.ts';
import { LOCALHOST, WS_PATH } from '../src/constants/index.ts';

const config = loadConfig();
const cli = process.argv[2] ?? 'kiro';
const cwd = mkdtempSync(join(tmpdir(), 'rc-smoke-'));
execFileSync('git', ['init', '-q', '-b', 'main'], { cwd });
execFileSync('git', ['-c', 'user.email=s@s', '-c', 'user.name=s', 'commit', '-q', '--allow-empty', '-m', 'init'], { cwd });

const ws = new WebSocket(`ws://${LOCALHOST}:${config.port}${WS_PATH}`);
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
  const h = await req('hello', { token: config.token, protocol: 1, lastSeq: {} });
  if (!h.ok) fail(JSON.stringify(h.error));
  const r = await req('newSession', { cwd, cli, askBefore: 'risky', prompt: 'Create a file notes.txt containing one line: hello from the phone. Do nothing else.' });
  if (!r.ok) fail(JSON.stringify(r.error));
  sessionId = r.session.id;
});
ws.on('error', (e) => fail(`cannot connect — is rc start running? (${e.message})`));
