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
  await new Awake(b, { lid: false }).init();
  assert.deepEqual(calls, ['recover']);
});

test('set(true) twice engages once', async () => {
  const { b, calls } = fakeBackend();
  const a = new Awake(b, { lid: false });
  await a.set(true);
  await a.set(true);
  assert.deepEqual(calls, ['engage']);
  assert.deepEqual(a.status(), { holding: true, lidProtected: true, lidWanted: false, method: 'pmset', reason: 'off' });
});

test('lid off: set(false) releases and status goes back to idle', async () => {
  const { b, calls } = fakeBackend();
  const a = new Awake(b, { lid: false });
  await a.set(true);
  await a.set(false);
  assert.deepEqual(calls, ['engage', 'release']);
  assert.deepEqual(a.status(), { holding: false, lidProtected: false, lidWanted: false, method: 'pmset', reason: 'off' });
});

test('racing set(true)/set(false) ends released', async () => {
  const { b, calls } = fakeBackend(15);
  const a = new Awake(b, { lid: false });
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
  assert.deepEqual(a.status(), { holding: false, lidProtected: false, lidWanted: true, method: null, reason: 'refused', detail: 'Keeping awake isn\'t supported on this computer' });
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

// ---- stay reachable: the lid switch keeps the computer awake even between turns ----

function lidBackend(result: { holding: boolean; lidProtected: boolean; detail?: string } | null = null) {
  const calls: string[] = [];
  const seen: boolean[] = [];
  const b: AwakeBackend = {
    method: 'powercfg',
    recover: async () => { calls.push('recover'); },
    engage: async (lid = true) => { calls.push('engage'); seen.push(lid); return result ?? { holding: true, lidProtected: lid }; },
    release: async () => { calls.push('release'); },
  };
  return { b, calls, seen };
}

test('lid on: engages at start-up with no activity', async () => {
  const { b, calls, seen } = lidBackend();
  const a = new Awake(b, { lid: true });
  await a.init();
  assert.deepEqual(calls, ['recover', 'engage']);
  assert.deepEqual(seen, [true]);
  assert.equal(a.status().reason, 'protected');
});

test('lid on: set(false) after a turn does not release', async () => {
  const { b, calls } = lidBackend();
  const a = new Awake(b, { lid: true });
  await a.init();
  await a.set(true);
  await a.set(false);
  assert.deepEqual(calls, ['recover', 'engage']);
  assert.equal(a.status().reason, 'protected');
});

test('switching lid off with no activity releases', async () => {
  const { b, calls } = lidBackend();
  const a = new Awake(b, { lid: true });
  await a.init();
  await a.setLid(false);
  assert.equal(calls.at(-1), 'release');
  assert.deepEqual(a.status(), { holding: false, lidProtected: false, lidWanted: false, method: 'powercfg', reason: 'off' });
});

test('switching lid on with no activity engages at once', async () => {
  const { b, calls, seen } = lidBackend();
  const a = new Awake(b, { lid: false });
  await a.init();
  await a.setLid(true);
  assert.deepEqual(calls, ['recover', 'engage']);
  assert.deepEqual(seen, [true]);
  assert.equal(a.status().reason, 'protected');
});

test('lid off: engages without lid only while active', async () => {
  const { b, calls, seen } = lidBackend();
  const a = new Awake(b, { lid: false });
  await a.init();
  assert.deepEqual(calls, ['recover']);
  await a.set(true);
  assert.deepEqual(seen, [false]);
  await a.set(false);
  assert.equal(calls.at(-1), 'release');
  assert.equal(a.status().reason, 'off');
});

test('backend refuses lid: reason refused with detail', async () => {
  const { b } = lidBackend({ holding: true, lidProtected: false, detail: 'no sudo rule' });
  const a = new Awake(b, { lid: true });
  await a.init();
  assert.deepEqual(a.status(), { holding: true, lidProtected: false, lidWanted: true, method: 'powercfg', reason: 'refused', detail: 'no sudo rule' });
});

test('shutdown releases even while the lid switch is on, and later wishes are ignored', async () => {
  const { b, calls } = lidBackend();
  const a = new Awake(b, { lid: true });
  await a.init();
  await a.shutdown();
  assert.equal(calls.at(-1), 'release');
  await a.set(true);
  assert.equal(calls.at(-1), 'release');
  assert.equal(a.status().holding, false);
});

// ---- a refused engage heals by itself (e.g. WSL login before Windows interop is up) ----

function flakyBackend(failures: number) {
  const calls: string[] = [];
  let left = failures;
  const b: AwakeBackend = {
    method: 'powercfg',
    recover: async () => {},
    engage: async (lid = true) => {
      calls.push('engage');
      if (left-- > 0) return { holding: true, lidProtected: false, detail: "Couldn't read this PC's lid setting (powercfg)" };
      return { holding: true, lidProtected: lid };
    },
    release: async () => { calls.push('release'); },
  };
  return { b, calls };
}
const tick = (ms: number) => new Promise((r) => setTimeout(r, ms));

test('refused lid protection is retried until it works', async () => {
  const { b } = flakyBackend(2);
  const a = new Awake(b, { lid: true, retryMs: 5 });
  await a.init();
  assert.equal(a.status().reason, 'refused');
  await tick(80);
  assert.equal(a.status().reason, 'protected');
});

test('no retries after shutdown', async () => {
  const { b, calls } = flakyBackend(100);
  const a = new Awake(b, { lid: true, retryMs: 5 });
  await a.init();
  await a.shutdown();
  const n = calls.length;
  await tick(50);
  assert.equal(calls.length, n);
});

test('turning the switch off stops retrying', async () => {
  const { b, calls } = flakyBackend(100);
  const a = new Awake(b, { lid: true, retryMs: 5 });
  await a.init();
  await a.setLid(false);
  const n = calls.filter((c) => c === 'engage').length;
  await tick(50);
  assert.equal(calls.filter((c) => c === 'engage').length, n);
});

test('lid timeout: with no phone and nothing running, protection pauses after the timeout and resumes when a phone connects', async () => {
  const { b, calls } = fakeBackend();
  const a = new Awake(b, { lid: true, timeoutUnitMs: 1 });
  await a.init();
  await a.setClients(1);
  await a.setTimeoutMin(30);
  await a.setClients(0); // phone left
  await new Promise((r) => setTimeout(r, 60));
  await a.settled();
  assert.equal(a.status().reason, 'timed_out');
  assert.equal(a.status().lidTimeoutMin, 30);
  assert.equal(a.status().holding, false);
  await a.setClients(1); // phone back
  assert.equal(a.status().reason, 'protected');
  assert.deepEqual(calls, ['recover', 'engage', 'release', 'engage']);
});

test('lid timeout never pauses while an agent is working', async () => {
  const { b } = fakeBackend();
  const a = new Awake(b, { lid: true, timeoutUnitMs: 1 });
  await a.init();
  await a.setTimeoutMin(15);
  await a.set(true);
  await a.setClients(0);
  await new Promise((r) => setTimeout(r, 40));
  await a.settled();
  assert.equal(a.status().reason, 'protected');
  await a.set(false); // work finished: the clock starts now
  await new Promise((r) => setTimeout(r, 40));
  await a.settled();
  assert.equal(a.status().reason, 'timed_out');
});

test('timeout 0 (always) keeps protection on with no phone', async () => {
  const { b } = fakeBackend();
  const a = new Awake(b, { lid: true, timeoutUnitMs: 1 });
  await a.init();
  await a.setTimeoutMin(0);
  await a.setClients(0);
  await new Promise((r) => setTimeout(r, 30));
  await a.settled();
  assert.equal(a.status().reason, 'protected');
  assert.equal(a.status().lidTimeoutMin, undefined);
});
