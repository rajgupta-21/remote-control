import { test } from 'node:test';
import assert from 'node:assert/strict';
import { pairPayload } from '../src/pair.ts';

test('pair payload v2 carries the tunnel WebSocket URL and nothing about host/port', () => {
  const cfg = { machineId: 'm1', name: 'MacBook Pro', token: 'a'.repeat(64), port: 7420, recentProjects: ['/x'] };
  const p = JSON.parse(pairPayload(cfg, 'https://x.trycloudflare.com'));
  assert.deepEqual(p, { v: 2, url: 'wss://x.trycloudflare.com/v1', token: 'a'.repeat(64), name: 'MacBook Pro', id: 'm1', sealed: true });
});

test('with a relay the code carries it, also when the tunnel is not up', () => {
  const c = { machineId: 'id', name: 'Laptop', token: 'a'.repeat(64), port: 7420, recentProjects: [] };
  const relay = { url: 'https://rc-relay.someone.workers.dev', key: 'k'.repeat(64) };
  assert.deepEqual(JSON.parse(pairPayload(c, 'https://x.trycloudflare.com', relay)), { v: 2, url: 'wss://x.trycloudflare.com/v1', token: c.token, name: 'Laptop', id: 'id', sealed: true, relay });
  assert.equal(JSON.parse(pairPayload(c, null, relay)).url, '');
  assert.equal('relay' in JSON.parse(pairPayload(c, 'https://x.trycloudflare.com')), false);
});
