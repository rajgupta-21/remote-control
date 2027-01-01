import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { join } from 'node:path';
import { PassThrough } from 'node:stream';
import { tempDir } from './helpers.ts';
import { keepTunnel, runTunnel, TUNNEL_BLOCKED, type TunnelProtocol } from '../src/tunnel.ts';

const REFUSED = '2026-12-30T06:47:20Z ERR Unable to establish connection with Cloudflare edge error="DialContext error: dial tcp 198.41.200.53:7844: i/o timeout" connIndex=0';
const UDP_REFUSED = '2026-12-07T07:32:44Z ERR Failed to dial a quic connection error="failed to dial to edge with quic: timeout: no recent network activity" connIndex=0';
const UP = '2026-12-30T05:57:58Z INF Registered tunnel connection connIndex=0 location=bom08 protocol=http2';

/** A cloudflared that prints [lines] and stays up until it is killed; `exit 7` ends it by itself. */
function run(lines: string[], protocol?: TunnelProtocol) {
  const args: string[][] = [];
  const spawn = ((_bin: string, a: string[]) => {
    args.push(a);
    const c = Object.assign(new EventEmitter(), { pid: 1, stdout: new PassThrough(), stderr: new PassThrough(), kill: () => { c.emit('exit', null); return true; } });
    setImmediate(() => { for (const l of lines) l === 'exit 7' ? setTimeout(() => c.emit('exit', 7), 20) : c.stderr.write(l + '\n'); });
    return c;
  }) as any;
  return runTunnel({ bin: 'cloudflared', port: 1, metricsPort: 2, stateFile: join(tempDir('rc-tun-'), 't.json'), spawn, protocol }).then((code) => ({ code, args }));
}

test('five refused dials and none that worked: this network blocks the protocol', async (t) => {
  t.mock.method(console, 'error', () => {}); t.mock.method(process.stderr, 'write', () => true);
  assert.equal((await run(Array(5).fill(REFUSED))).code, TUNNEL_BLOCKED);
  const quic = await run(Array(5).fill(UDP_REFUSED), 'quic');
  assert.equal(quic.code, TUNNEL_BLOCKED);
  assert.equal(quic.args[0][quic.args[0].indexOf('--protocol') + 1], 'quic');
});

test('a tunnel that worked before is left alone: it keeps its address while cloudflared dials again', async (t) => {
  t.mock.method(process.stderr, 'write', () => true);
  assert.equal((await run([UP, ...Array(30).fill(REFUSED), 'exit 7'])).code, 7);
});

test('TCP, then UDP, then a pause, then again; any other end goes back to the supervisor', async () => {
  const seen: string[] = [];
  const codes = [TUNNEL_BLOCKED, TUNNEL_BLOCKED, TUNNEL_BLOCKED, 1];
  assert.equal(await keepTunnel(async (p) => { seen.push(p); return codes.shift()!; }, async () => { seen.push('pause'); }), 1);
  assert.deepEqual(seen, ['http2', 'quic', 'pause', 'http2', 'quic']);
});
