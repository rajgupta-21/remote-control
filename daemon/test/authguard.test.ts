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
