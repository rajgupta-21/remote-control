import { test } from 'node:test';
import assert from 'node:assert/strict';
import { RECORD_MAX, RelaySeal, relayRoom } from '../src/relaycrypto.ts';

const token = 'ab'.repeat(32);
const phoneHi = Buffer.concat([Buffer.from([1]), Buffer.alloc(16, 0x11)]);
const computerHi = Buffer.concat([Buffer.from([1]), Buffer.alloc(16, 0x22)]);
const pair = (phoneToken = token) => ({ phone: RelaySeal.make('phone', phoneToken, phoneHi, computerHi)!, computer: RelaySeal.make('computer', token, phoneHi, computerHi)! });

test('messages go both ways, also ones longer than a record', () => {
  const { phone, computer } = pair();
  assert.deepEqual(computer.open(phone.text('hëllo')[0]), { kind: 'text', text: 'hëllo' });
  const long = 'x→'.repeat(RECORD_MAX / 2);
  const records = computer.text(long);
  assert.ok(records.length > 1 && records.every((r) => r.length <= RECORD_MAX + 17));
  const got = records.map((r) => phone.open(r));
  assert.deepEqual(got.slice(0, -1).map((g) => g.kind), records.slice(1).map(() => 'part'));
  assert.deepEqual(got.at(-1), { kind: 'text', text: long });
  assert.deepEqual(computer.open(phone.ping()), { kind: 'ping' });
});

test('a changed, repeated, skipped or foreign record does not open', () => {
  const { phone, computer } = pair();
  const [a] = phone.text('one'), [b] = phone.text('two');
  const bad = Buffer.from(a); bad[0] ^= 1;
  assert.throws(() => computer.open(bad));
  assert.throws(() => computer.open(b), 'skipped one');
  assert.equal(computer.open(a).kind, 'text');
  assert.throws(() => computer.open(a), 'repeated');
  assert.throws(() => computer.open(computer.text('own')[0]), 'sent back to its sender');
  assert.throws(() => pair('cd'.repeat(32)).computer.open(pair('cd'.repeat(32)).phone.text('x')[0]), 'another token');
});

test('a record kind from a newer version is skipped, and the next one still opens', () => {
  const { phone, computer } = pair();
  assert.deepEqual(computer.open((phone as any).record(9, Buffer.from('new'))), { kind: 'other' });
  assert.deepEqual(computer.open(phone.text('after')[0]), { kind: 'text', text: 'after' });
});

test('an unknown greeting and an endless message are refused', () => {
  assert.equal(RelaySeal.make('computer', token, Buffer.from([2, ...Buffer.alloc(16)]), computerHi), null);
  assert.equal(RelaySeal.make('computer', token, Buffer.alloc(3), computerHi), null);
  const small = RelaySeal.make('computer', token, phoneHi, computerHi, 10)!;
  assert.throws(() => small.open(pair().phone.text('more than ten bytes')[0]), /too big/);
});

// The Android app checks the same values in RelayCryptoTest.kt. If these change, old phones stop connecting.
test('fixed vectors shared with the phone', () => {
  const { phone, computer } = pair();
  assert.deepEqual({ room: relayRoom(token), phone: phone.text('hi')[0].toString('hex'), computer: computer.text('hi')[0].toString('hex') }, VECTORS);
});
const VECTORS = { room: 'f9db1a8499b25591fc58c0bbd9daaa37', phone: '1dde2671fe94aad3f49f2c5a21156e9aeac600', computer: '6905b8934c59311cc903be7ebec906342ff0db' };
