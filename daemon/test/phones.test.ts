import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { createPrivateKey, generateKeyPairSync, sign } from 'node:crypto';
import { realpathSync, statSync } from 'node:fs';
import { join } from 'node:path';
import WebSocket from 'ws';
import { Awake } from '../src/awake.ts';
import { loadConfig } from '../src/config.ts';
import { Phones } from '../src/phones.ts';
import { RelaySeal, answerPhone, greetComputer, type Handshake } from '../src/relaycrypto.ts';
import { startServer } from '../src/server.ts';
import { SessionManager } from '../src/sessions.ts';
import { fakeAdapter, tempDir, tempHome, until } from './helpers.ts';

const cleanups: (() => unknown)[] = [];
after(async () => { for (const c of cleanups) await c(); });
const token = 'ab'.repeat(32);

// ---- the handshake on its own ----
test('both sides get the same keys, and the keys change with every connection', () => {
  const me = new Phones(tempDir('rc-phones-'));
  const go = () => { const g = greetComputer(); const a = answerPhone(token, g.greeting, me)!; return { a, b: g.finish(token, a.greeting, me.fingerprint)! }; };
  const one = go(), two = go();
  assert.deepEqual(one.a.seal.open(one.b.seal.text('hi')[0]), { kind: 'text', text: 'hi' });
  assert.deepEqual(one.b.seal.open(one.a.seal.text('yo')[0]), { kind: 'text', text: 'yo' });
  assert.deepEqual(one.a.transcript, one.b.transcript);
  assert.throws(() => two.a.seal.open(one.b.seal.text('hi')[0]));
});

test('the phone refuses another computer, also one that knows the token', () => {
  const mine = new Phones(tempDir('rc-phones-')), other = new Phones(tempDir('rc-phones-'));
  const g = greetComputer();
  assert.equal(g.finish(token, answerPhone(token, g.greeting, other)!.greeting, mine.fingerprint), null);
  // someone in the middle swaps the temporary key and keeps the computer's signature
  const real = answerPhone(token, g.greeting, mine)!.greeting, swapped = Buffer.from(real);
  answerPhone(token, g.greeting, other)!.greeting.copy(swapped, 17, 17, 82);
  assert.equal(g.finish(token, swapped, mine.fingerprint), null);
  // an answer to an earlier greeting, played again
  assert.equal(greetComputer().finish(token, real, mine.fingerprint), null);
  for (const bad of [Buffer.alloc(0), real.subarray(0, 100), Buffer.concat([Buffer.from([1]), real.subarray(1)])]) assert.equal(g.finish(token, bad, mine.fingerprint), null);
});

test('a greeting that is not a point on the curve is refused, not a crash', () => {
  const me = new Phones(tempDir('rc-phones-'));
  const bad = greetComputer().greeting; bad.fill(7, 18);
  assert.equal(answerPhone(token, bad, me), null);
  assert.equal(answerPhone(token, bad.subarray(0, 40), me), null);
});

test('a picture travels as bytes next to its facts', () => {
  const me = new Phones(tempDir('rc-phones-'));
  const g = greetComputer(), a = answerPhone(token, g.greeting, me)!, b = g.finish(token, a.greeting, me.fingerprint)!;
  assert.deepEqual(b.seal.open(a.seal.blob({ n: 1 }, Buffer.from([1, 2, 3]))), { kind: 'blob', meta: { n: 1 }, data: Buffer.from([1, 2, 3]) });
  assert.throws(() => a.seal.blob({}, Buffer.alloc(300 * 1024)), /too big/);
});

// ---- the list of phones ----
test('codes work once and for ten minutes; the key files are private', () => {
  let now = 1_000;
  const home = tempDir('rc-phones-'), p = new Phones(home, () => now);
  const { code } = p.pairing();
  assert.equal(p.useCode('nope'), false);
  assert.equal(p.useCode(code), true);
  assert.equal(p.useCode(code), false, 'once');
  const late = p.pairing().code; now += 10 * 60_000 + 1;
  assert.equal(p.useCode(late), false, 'too late');
  assert.equal(new Phones(home).fingerprint, p.fingerprint, 'the same computer after a restart');
  for (const f of ['computer-key.pem', 'pair-codes.json']) assert.equal(statSync(join(home, f)).mode & 0o777, 0o600, f);
});

// ---- with the real server ----
async function boot() {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const kHome = realpathSync(tempDir('rc-srv-home-'));
  const srv = await startServer({ config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', home, tunnel: () => ({ url: null, healthy: false }), knowledge: { home: kHome, claudeRoot: join(kHome, 'p') } });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  return { config, srv, phones: new Phones(home) };
}
const newPhone = () => { const k = generateKeyPairSync('ec', { namedCurve: 'prime256v1' }); return { key: k.publicKey.export({ type: 'spki', format: 'der' }).toString('base64'), pem: k.privateKey }; };
type Me = ReturnType<typeof newPhone>;

async function dial(port: number, tok: string, fingerprint: string) {
  const ws = new WebSocket(`ws://127.0.0.1:${port}/v1`);
  cleanups.unshift(() => ws.terminate());
  const closed = new Promise<number>((r) => ws.on('close', r)), frames: any[] = [];
  const g = greetComputer();
  let h: Handshake | null = null, id = 0;
  ws.on('message', (d) => {
    if (!h) { h = g.finish(tok, d as Buffer, fingerprint); return; }
    const m = h.seal.open(d as Buffer); if (m.kind === 'text') frames.push(JSON.parse(m.text));
  });
  await new Promise((r, no) => { ws.on('open', r); ws.on('error', no); });
  ws.send(g.greeting);
  await until(() => h !== null);
  const req = async (type: string, body: object = {}) => {
    const i = ++id; for (const r of h!.seal.text(JSON.stringify({ id: i, type, ...body }))) ws.send(r);
    await until(() => frames.some((f) => f.replyTo === i)); return frames.find((f) => f.replyTo === i);
  };
  const hello = (me: Me, o: { code?: string; sig?: string; name?: string } = {}) =>
    req('hello', { token: tok, protocol: 2, phone: { key: me.key, name: o.name ?? 'Pixel', sig: o.sig ?? sign('sha256', h!.transcript, me.pem).toString('base64'), ...(o.code ? { code: o.code } : {}) } });
  return { ws, closed, req, hello, transcript: () => h!.transcript };
}

test('a phone is added with its one-time code, and from then on its key is enough', async () => {
  const { config, srv, phones } = await boot();
  const me = newPhone(), { code } = phones.pairing();
  assert.equal((await (await dial(srv.port, config.token, phones.fingerprint)).hello(me, { code })).ok, true);
  const again = await dial(srv.port, config.token, phones.fingerprint);
  assert.equal((await again.hello(me)).ok, true);
  const { phones: list } = await again.req('phoneList');
  assert.deepEqual(list.map((x: any) => [x.name, x.you]), [['Pixel', true]]);
});

test('the token alone no longer works once a phone has a key', async () => {
  const { config, srv, phones } = await boot();
  const plain = async () => {
    const ws = new WebSocket(`ws://127.0.0.1:${srv.port}/v1`); cleanups.unshift(() => ws.terminate());
    const got = new Promise<any>((r) => ws.on('message', (d) => r(JSON.parse(String(d)))));
    await new Promise((r) => ws.on('open', r)); ws.send(JSON.stringify({ id: 1, type: 'hello', token: config.token, protocol: 2 })); return got;
  };
  assert.equal((await plain()).ok, true, 'an older app, before any phone has a key');
  const me = newPhone();
  await (await dial(srv.port, config.token, phones.fingerprint)).hello(me, { code: phones.pairing().code });
  assert.equal((await plain()).error.code, 'unauthorized');
  phones.remove(phones.list()[0].id);
  assert.equal((await plain()).error.code, 'unauthorized', 'also after the last phone was removed');
});

test('a stranger with the token, a used code, or a copied signature is refused', async () => {
  const { config, srv, phones } = await boot();
  const me = newPhone(), thief = newPhone(), { code } = phones.pairing();
  const first = await dial(srv.port, config.token, phones.fingerprint);
  assert.equal((await first.hello(me, { code })).ok, true);
  const sig = sign('sha256', first.transcript(), createPrivateKey(me.pem.export({ type: 'pkcs8', format: 'pem' }))).toString('base64');
  for (const o of [{}, { code }] as const) {
    const c = await dial(srv.port, config.token, phones.fingerprint);
    assert.equal((await c.hello(thief, o)).error.code, 'unauthorized');
    assert.equal(await c.closed, 4401);
  }
  const replay = await dial(srv.port, config.token, phones.fingerprint);
  assert.equal((await replay.hello(me, { sig })).error.code, 'unauthorized', 'a signature of another connection');
  assert.equal(phones.list().length, 1);
});

test('removing a phone hangs up on it, and it cannot come back', async () => {
  const { config, srv, phones } = await boot();
  const a = newPhone(), b = newPhone();
  const ca = await dial(srv.port, config.token, phones.fingerprint), cb = await dial(srv.port, config.token, phones.fingerprint);
  await ca.hello(a, { code: phones.pairing().code, name: 'Old phone' }); await cb.hello(b, { code: phones.pairing().code, name: 'New phone' });
  const list = (await cb.req('phoneList')).phones;
  const gone = await cb.req('phoneRemove', { phoneId: list.find((x: any) => x.name === 'Old phone').phoneId });
  assert.equal(gone.ok, true, gone.error?.message);
  assert.equal(await ca.closed, 4401);
  assert.equal((await (await dial(srv.port, config.token, phones.fingerprint)).hello(a)).error.code, 'unauthorized');
  assert.equal((await cb.req('phoneList')).phones.length, 1);
});
