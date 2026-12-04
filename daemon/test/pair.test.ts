import { test } from 'node:test';
import assert from 'node:assert/strict';
import { pairPayload } from '../src/pair.ts';

test('pair payload has exactly the fields the phone expects', () => {
  const cfg = { machineId: 'm1', name: 'MacBook Pro', token: 'a'.repeat(64), port: 7420, recentProjects: ['/x'] };
  const p = JSON.parse(pairPayload(cfg, '100.64.1.2'));
  assert.deepEqual(p, { v: 1, host: '100.64.1.2', port: 7420, token: 'a'.repeat(64), name: 'MacBook Pro', id: 'm1' });
});
