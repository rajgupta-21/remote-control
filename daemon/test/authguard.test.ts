import { test } from 'node:test';
import assert from 'node:assert/strict';
import { AuthGuard } from '../src/authguard.ts';
import { AUTH_BLOCK_MS, AUTH_FAIL_WINDOW_MS } from '../src/constants/index.ts';

function clock() {
  let t = 1_000_000;
  return { now: () => t, add: (ms: number) => { t += ms; } };
}

test('5 failures from one IP block it; other IPs are unaffected', () => {
  const c = clock();
  const g = new AuthGuard(c.now);
  for (let i = 0; i < 4; i++) g.fail('1.1.1.1');
  assert.equal(g.blocked('1.1.1.1'), false);
  g.fail('1.1.1.1');
  assert.equal(g.blocked('1.1.1.1'), true);
  assert.equal(g.blocked('2.2.2.2'), false);
});

test('block lifts after an hour', () => {
  const c = clock();
  const g = new AuthGuard(c.now);
  for (let i = 0; i < 5; i++) g.fail('1.1.1.1');
  c.add(AUTH_BLOCK_MS + 1);
  assert.equal(g.blocked('1.1.1.1'), false);
});

test('failures older than the window do not count', () => {
  const c = clock();
  const g = new AuthGuard(c.now);
  for (let i = 0; i < 4; i++) g.fail('1.1.1.1');
  c.add(AUTH_FAIL_WINDOW_MS + 1);
  g.fail('1.1.1.1');
  assert.equal(g.blocked('1.1.1.1'), false);
});

test('50 failures across IPs within an hour raise the alarm', () => {
  const c = clock();
  const g = new AuthGuard(c.now);
  for (let i = 0; i < 49; i++) g.fail(`10.0.0.${i}`);
  assert.equal(g.alarm(), false);
  g.fail('10.0.1.1');
  assert.equal(g.alarm(), true);
});

test('options change the limits and the block time', () => {
  const c = clock();
  const g = new AuthGuard(c.now, { failLimit: 2, blockMs: 1000 });
  g.fail('a');
  assert.equal(g.blocked('a'), false);
  g.fail('a');
  assert.equal(g.blocked('a'), true);
  c.add(1001);
  assert.equal(g.blocked('a'), false);
});

test('snapshot lists blocked addresses with the time left and recent failures, as a copy', () => {
  const c = clock();
  const g = new AuthGuard(c.now);
  for (let i = 0; i < 5; i++) g.fail('1.1.1.1');
  g.fail('2.2.2.2');
  g.fail('2.2.2.2');
  c.add(60_000);
  const s = g.snapshot();
  assert.deepEqual(s.blocked, [{ ip: '1.1.1.1', secondsLeft: Math.ceil((AUTH_BLOCK_MS - 60_000) / 1000) }]);
  assert.deepEqual(s.recent, [{ ip: '2.2.2.2', count: 2 }]);
  assert.equal(s.failsLastHour, 7);
  assert.equal(s.alarm, false);
  s.blocked.length = 0;
  assert.equal(g.snapshot().blocked.length, 1);
});

test('old addresses are forgotten so the maps cannot grow for ever', () => {
  const c = clock();
  const g = new AuthGuard(c.now);
  for (let i = 0; i < 100; i++) g.fail(`10.0.0.${i}`);
  c.add(AUTH_FAIL_WINDOW_MS + 1);
  g.fail('9.9.9.9');
  assert.deepEqual(g.snapshot().recent, [{ ip: '9.9.9.9', count: 1 }]);
});

test('onChange fires on every failure', () => {
  let n = 0;
  const g = new AuthGuard(Date.now, { onChange: () => { n++; } });
  g.fail('a');
  g.fail('b');
  assert.equal(n, 2);
});
