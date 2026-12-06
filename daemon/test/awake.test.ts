import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Awake, type AwakeBackend } from '../src/awake.ts';

function fakeBackend(delayMs = 0) {
  const calls: string[] = [];
  const wait = () => new Promise((r) => setTimeout(r, delayMs));
  const b: AwakeBackend = {
    method: 'pmset',
    recover: async () => { calls.push('recover'); },
    engage: async () => { calls.push('engage'); await wait(); return { holding: true, lidProtected: true }; },
    release: async () => { calls.push('release'); await wait(); },
  };
  return { b, calls };
}

test('init recovers leftovers from a crash', async () => {
  const { b, calls } = fakeBackend();
  await new Awake(b).init();
  assert.deepEqual(calls, ['recover']);
});

test('set(true) twice engages once', async () => {
  const { b, calls } = fakeBackend();
  const a = new Awake(b);
  await a.set(true);
  await a.set(true);
  assert.deepEqual(calls, ['engage']);
  assert.deepEqual(a.status(), { holding: true, lidProtected: true, lidWanted: true, method: 'pmset' });
});

test('set(false) releases and status goes back to idle', async () => {
  const { b, calls } = fakeBackend();
  const a = new Awake(b);
  await a.set(true);
  await a.set(false);
  assert.deepEqual(calls, ['engage', 'release']);
  assert.deepEqual(a.status(), { holding: false, lidProtected: false, lidWanted: true, method: 'pmset' });
});

test('racing set(true)/set(false) ends released', async () => {
  const { b, calls } = fakeBackend(15);
  const a = new Awake(b);
  await Promise.all([a.set(true), a.set(false)]);
  assert.equal(a.status().holding, false);
  if (calls.includes('engage')) assert.equal(calls.at(-1), 'release');
  await a.set(true);
  await Promise.all([a.set(true), a.set(false)]);
  assert.equal(calls.at(-1), 'release');
  assert.equal(a.status().holding, false);
});

test('no backend reports nothing held', async () => {
  const a = new Awake(null);
  await a.init();
  await a.set(true);
  assert.deepEqual(a.status(), { holding: false, lidProtected: false, lidWanted: true, method: null });
});

test('lid protection is a choice: open-lid only engages without the lid, and switching re-engages', async () => {
  const seen: boolean[] = [];
  const calls: string[] = [];
  const b: AwakeBackend = {
    method: 'pmset',
    recover: async () => {},
    engage: async (lid = true) => { seen.push(lid); calls.push('engage'); return { holding: true, lidProtected: lid }; },
    release: async () => { calls.push('release'); },
  };
  const a = new Awake(b, { lid: false });
  await a.set(true);
  assert.deepEqual(seen, [false]);
  assert.equal(a.status().lidProtected, false);
  assert.equal(a.status().lidWanted, false);
  await a.setLid(true); // while engaged: release and engage again with the lid
  assert.deepEqual(calls, ['engage', 'release', 'engage']);
  assert.deepEqual(seen, [false, true]);
  assert.equal(a.status().lidProtected, true);
  await a.set(false);
  await a.setLid(false); // idle: just remembered
  assert.deepEqual(calls, ['engage', 'release', 'engage', 'release']);
  assert.equal(a.status().lidWanted, false);
});
