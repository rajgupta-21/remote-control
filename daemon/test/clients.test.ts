import test from 'node:test';
import assert from 'node:assert/strict';

import { ClientRegistry } from '../src/clients.ts';

const sock = () => { const s: any = { closed: null as null | [number, string] }; s.close = (c: number, r: string) => { s.closed = [c, r]; }; return s; };

test('a phone is listed after add, with its ip, tunnel host and times', () => {
  let t = 1000;
  const r = new ClientRegistry(() => t);
  const a = sock();
  r.add(a, { ip: '1.2.3.4', host: 'x.trycloudflare.com' });
  t = 5000;
  r.touch(a);
  assert.deepEqual(r.list(), [{ ip: '1.2.3.4', host: 'x.trycloudflare.com', since: 1000, lastSeen: 5000 }]);
  assert.equal(r.size, 1);
  assert.ok(r.sockets.has(a));
});

test('remove drops it and says whether it was there', () => {
  const r = new ClientRegistry();
  const a = sock();
  r.add(a, { ip: 'x' });
  assert.equal(r.remove(a), true);
  assert.equal(r.remove(a), false);
  assert.equal(r.size, 0);
});

test('add and remove emit change; touch on an unknown socket does nothing', () => {
  const r = new ClientRegistry();
  let n = 0;
  r.on('change', () => n++);
  const a = sock();
  r.touch(a);
  r.add(a, { ip: 'x' });
  r.remove(a);
  assert.equal(n, 2);
});

test('closeAll closes every phone and returns how many', () => {
  const r = new ClientRegistry();
  const a = sock(), b = sock();
  r.add(a, { ip: '1' }); r.add(b, { ip: '2' });
  assert.equal(r.closeAll(4401, 'token rotated'), 2);
  assert.deepEqual(a.closed, [4401, 'token rotated']);
});

test('list is newest first and is a copy', () => {
  let t = 1;
  const r = new ClientRegistry(() => t);
  r.add(sock(), { ip: 'old' }); t = 9; r.add(sock(), { ip: 'new' });
  const l = r.list();
  assert.deepEqual(l.map((c) => c.ip), ['new', 'old']);
  l[0]!.ip = 'changed';
  assert.equal(r.list()[0]!.ip, 'new');
});
