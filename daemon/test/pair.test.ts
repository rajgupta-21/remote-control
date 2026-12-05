import { test } from 'node:test';
import assert from 'node:assert/strict';
import { pairPayload } from '../src/pair.ts';

test('pair payload v2 carries the tunnel WebSocket URL and nothing about host/port', () => {
  const cfg = { machineId: 'm1', name: 'MacBook Pro', token: 'a'.repeat(64), port: 7420, recentProjects: ['/x'] };
  const p = JSON.parse(pairPayload(cfg, 'https://x.trycloudflare.com'));
  assert.deepEqual(p, { v: 2, url: 'wss://x.trycloudflare.com/v1', token: 'a'.repeat(64), name: 'MacBook Pro', id: 'm1' });
});
