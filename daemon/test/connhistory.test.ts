import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

import { tempDir } from './helpers.ts';
import { ConnectionHistory } from '../src/connhistory.ts';
import { CONNECTION_HISTORY_FILE, CONNECTION_HISTORY_MAX } from '../src/constants/index.ts';

const T = (n: string, healthy = true) => ({ url: `https://${n}.trycloudflare.com`, healthy });

test('a new address is added once; the same one only moves its last-seen time', () => {
  let t = 100;
  const h = new ConnectionHistory(tempDir('rc-adm-'), () => t);
  h.recordTunnel(T('a'));
  t = 200; h.recordTunnel(T('a'));
  t = 300; h.recordTunnel(T('b'));
  const s = h.snapshot();
  assert.deepEqual(s.addresses.map((a) => [a.host, a.firstSeen]), [['b.trycloudflare.com', 300], ['a.trycloudflare.com', 100]]);
  assert.equal(s.addresses[1]!.lastSeen, 200);
});

test('no tunnel url records nothing', () => {
  const h = new ConnectionHistory(tempDir('rc-adm-'));
  h.recordTunnel({ url: null, healthy: false });
  assert.equal(h.snapshot().addresses.length, 0);
});

test('it survives a restart and the file is mode 600 with hostnames only', () => {
  const home = tempDir('rc-adm-');
  const a = new ConnectionHistory(home);
  a.recordTunnel(T('a'));
  a.recordPhone('a.trycloudflare.com', '8.8.8.8');
  const b = new ConnectionHistory(home);
  assert.equal(b.snapshot().addresses[0]!.host, 'a.trycloudflare.com');
  assert.equal(b.lastPhoneHost(), 'a.trycloudflare.com');
  const f = join(home, CONNECTION_HISTORY_FILE);
  assert.equal(statSync(f).mode & 0o777, 0o600);
  assert.ok(!/https:|token/i.test(readFileSync(f, 'utf8')));
});

test('a corrupt or missing file gives an empty history and a flag', () => {
  const home = tempDir('rc-adm-');
  assert.equal(new ConnectionHistory(home).snapshot().corrupt, false);
  writeFileSync(join(home, CONNECTION_HISTORY_FILE), '{ nope');
  const h = new ConnectionHistory(home);
  assert.deepEqual([h.snapshot().addresses.length, h.snapshot().corrupt], [0, true]);
  h.recordTunnel(T('a'));
  assert.equal(h.snapshot().corrupt, false);
});

test('local connections are not recorded as the last phone address, and a port is dropped', () => {
  const h = new ConnectionHistory(tempDir('rc-adm-'));
  h.recordPhone('localhost:7420', '127.0.0.1');
  h.recordPhone('127.0.0.1', '127.0.0.1');
  h.recordPhone(null, '1.1.1.1');
  assert.equal(h.lastPhoneHost(), null);
  h.recordPhone('X.trycloudflare.com:443', '1.1.1.1');
  assert.equal(h.lastPhoneHost(), 'x.trycloudflare.com');
});

test('it keeps at most 50 addresses', () => {
  const h = new ConnectionHistory(tempDir('rc-adm-'));
  for (let i = 0; i < CONNECTION_HISTORY_MAX + 10; i++) h.recordTunnel(T(`h${i}`));
  assert.equal(h.snapshot().addresses.length, CONNECTION_HISTORY_MAX);
  assert.equal(h.snapshot().addresses[0]!.host, `h${CONNECTION_HISTORY_MAX + 9}.trycloudflare.com`);
});
