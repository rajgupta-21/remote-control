import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { realpathSync } from 'node:fs';
import { join } from 'node:path';
import WebSocket from 'ws';
import { Awake } from '../src/awake.ts';
import { loadConfig } from '../src/config.ts';
import { RelaySeal } from '../src/relaycrypto.ts';
import { startServer } from '../src/server.ts';
import { SessionManager } from '../src/sessions.ts';
import { fakeAdapter, tempDir, tempHome, until } from './helpers.ts';

// The tunnel's provider can read what passes through it, so the phone seals it with the same seal as on the relay.
const cleanups: (() => unknown)[] = [];
after(async () => { for (const c of cleanups) await c(); });

async function boot() {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const kHome = realpathSync(tempDir('rc-srv-home-'));
  const srv = await startServer({ config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: null, healthy: false }), knowledge: { home: kHome, claudeRoot: join(kHome, 'p') } });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  return { config, srv };
}

/** A phone that seals. [wire] is every frame exactly as the tunnel's provider sees it. */
async function phone(port: number, token: string) {
  const ws = new WebSocket(`ws://127.0.0.1:${port}/v1`);
  cleanups.unshift(() => ws.terminate());
  const closed = new Promise<number>((r) => ws.on('close', r));
  const wire: { data: Buffer; binary: boolean }[] = [], frames: any[] = [], kinds: string[] = [];
  const hi = RelaySeal.greeting();
  let seal: RelaySeal | null = null, id = 0;
  ws.on('message', (d, binary) => {
    wire.push({ data: d as Buffer, binary });
    if (!seal) { seal = RelaySeal.make('phone', token, hi, d as Buffer); return; }
    const m = seal.open(d as Buffer);
    kinds.push(m.kind);
    if (m.kind === 'text') frames.push(JSON.parse(m.text));
  });
  await new Promise((r, no) => { ws.on('open', r); ws.on('error', no); });
  ws.send(hi);
  await until(() => seal !== null);
  const put = (b: Uint8Array) => { wire.push({ data: Buffer.from(b), binary: true }); ws.send(b); };
  return {
    ws, closed, wire, frames, kinds, put, seal: () => seal!,
    async req(type: string, body: object = {}) {
      const i = ++id;
      for (const r of seal!.text(JSON.stringify({ id: i, type, ...body }))) put(r);
      await until(() => frames.some((f) => f.replyTo === i));
      return frames.find((f) => f.replyTo === i);
    },
  };
}

test('a phone that seals works, and nothing on the wire can be read', async () => {
  const { config, srv } = await boot();
  const p = await phone(srv.port, config.token);
  const h = await p.req('hello', { token: config.token, protocol: 2 });
  assert.equal(h.ok, true);
  assert.ok(h.machine.features.includes('sealedTunnel'));
  const long = 'é'.repeat(400_000); // several records each way
  assert.equal((await p.req(long)).error.message, `unknown request ${long}`);
  assert.ok(p.wire.every((w) => w.binary));
  const all = Buffer.concat(p.wire.map((w) => w.data));
  for (const secret of [config.token, config.machineId, '"type"', '"machine"']) assert.equal(all.includes(secret), false, secret.slice(0, 9));
});

test('the sealed ping is answered', async () => {
  const { config, srv } = await boot();
  const p = await phone(srv.port, config.token);
  p.put(p.seal().ping());
  await until(() => p.kinds.includes('pong'));
});

test('a wrong token is unauthorized, and counted', async () => {
  const { srv } = await boot();
  let counted = 0;
  const fail = srv.guard.fail.bind(srv.guard);
  srv.guard.fail = (ip: string) => { counted++; return fail(ip); };
  const p = await phone(srv.port, 'ab'.repeat(32));
  for (const r of p.seal().text('{"id":1,"type":"hello"}')) p.put(r);
  assert.equal(await p.closed, 4401);
  assert.equal(counted, 1);
});

test('the right key alone is not enough: hello still comes first', async () => {
  const { config, srv } = await boot();
  const p = await phone(srv.port, config.token);
  for (const r of p.seal().text('{"id":1,"type":"listSessions"}')) p.put(r);
  assert.equal(await p.closed, 4401);
});

test('a record changed on the way ends the link, without telling the phone it is not paired', async () => {
  const { config, srv } = await boot();
  const p = await phone(srv.port, config.token);
  await p.req('hello', { token: config.token, protocol: 2 });
  const [r] = p.seal().text('{"id":9,"type":"listSessions"}');
  r[3] ^= 1;
  p.put(r);
  assert.equal(await p.closed, 4400);
});

test('plain text after the seal is refused', async () => {
  const { config, srv } = await boot();
  const p = await phone(srv.port, config.token);
  p.ws.send(JSON.stringify({ id: 1, type: 'hello', token: config.token, protocol: 2 }));
  assert.equal(await p.closed, 4400);
});
