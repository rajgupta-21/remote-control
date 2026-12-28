import test from 'node:test';
import assert from 'node:assert/strict';

import { asciiJson, qrMatrix } from '../src/admin/qr.ts';
import { pairPayload } from '../src/pair.ts';

test('qrMatrix returns a square grid with the three finder squares', () => {
  const m = qrMatrix('hello');
  assert.ok(m.length >= 21);
  assert.ok(m.every((r) => r.length === m.length));
  const n = m.length;
  for (const [r, c] of [[0, 0], [0, n - 7], [n - 7, 0]]) {
    assert.equal(m[r]![c], true);
    assert.equal(m[r + 3]![c + 3], true);
    assert.equal(m[r + 1]![c + 1], false);
  }
});

test('a real pairing payload fits (about 250 bytes)', () => {
  const p = pairPayload({ machineId: 'id', name: 'Laptop', token: 'a'.repeat(64), port: 7420, recentProjects: [] }, 'https://solid-carry-aids.trycloudflare.com');
  assert.ok(p.length > 150 && p.length < 400);
  const m = qrMatrix(asciiJson(p));
  assert.ok(m.length >= 41 && m.length <= 77);
});

test('non-ASCII names are escaped and still decode to the same text', () => {
  const json = JSON.stringify({ name: 'José 日本' });
  const a = asciiJson(json);
  assert.ok(/^[\x00-\x7f]*$/.test(a));
  assert.deepEqual(JSON.parse(a), { name: 'José 日本' });
  assert.equal(asciiJson('plain'), 'plain');
});
