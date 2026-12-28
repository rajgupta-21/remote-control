import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

import { tempDir } from './helpers.ts';
import { AdminSessions } from '../src/admin/session.ts';
import { writeLaunch } from '../src/admin/launch.ts';
import { ADMIN_CODE_BLOCK_MS, ADMIN_CONFIRM_TTL_MS, ADMIN_LAUNCH_FILE, ADMIN_LAUNCH_TTL_MS, ADMIN_SESSION_IDLE_MS, ADMIN_SESSION_MAX_MS } from '../src/constants/index.ts';

function setup() {
  const home = tempDir('rc-adm-');
  let t = 1_000_000;
  const clock = { now: () => t, add: (ms: number) => { t += ms; } };
  return { home, clock, s: new AdminSessions({ home, now: clock.now }) };
}

test('a valid launch code gives a session, and the launch file is gone', () => {
  const { home, clock, s } = setup();
  const { code } = writeLaunch(home, 0, clock.now());
  const r = s.exchange(code);
  assert.ok(r.ok);
  if (r.ok) { assert.match(r.session, /^[0-9a-f]{64}$/); assert.equal(s.verify(r.session), true); }
  assert.equal(existsSync(join(home, ADMIN_LAUNCH_FILE)), false);
});

test('the launch file is mode 600 and holds a hash, not the code', () => {
  const { home, clock } = setup();
  const { code } = writeLaunch(home, 0, clock.now());
  const f = join(home, ADMIN_LAUNCH_FILE);
  assert.equal(statSync(f).mode & 0o777, 0o600);
  assert.ok(!require_('node:fs').readFileSync(f, 'utf8').includes(code));
});
function require_(m: string) { return process.getBuiltinModule(m) as typeof import('node:fs'); }

test('the URL carries the code only after #', () => {
  const home = tempDir('rc-adm-');
  const { code, url } = writeLaunch(home, 7422);
  assert.equal(url, `http://localhost:7422/#${code}`);
  assert.equal(new URL(url).search, '');
});

test('a code works once', () => {
  const { home, clock, s } = setup();
  const { code } = writeLaunch(home, 0, clock.now());
  assert.ok(s.exchange(code).ok);
  assert.equal(s.exchange(code).ok, false);
});

test('an expired code is refused', () => {
  const { home, clock, s } = setup();
  const { code } = writeLaunch(home, 0, clock.now());
  clock.add(ADMIN_LAUNCH_TTL_MS + 1);
  assert.deepEqual(s.exchange(code), { ok: false, status: 401 });
});

test('a wrong code, no file, or junk is refused', () => {
  const { home, clock, s } = setup();
  assert.equal(s.exchange('x').ok, false);
  writeLaunch(home, 0, clock.now());
  assert.equal(s.exchange('wrong').ok, false);
  writeFileSync(join(home, ADMIN_LAUNCH_FILE), '{ not json');
  assert.equal(s.exchange('x').ok, false);
  assert.equal(s.exchange(undefined).ok, false);
  assert.equal(s.exchange({}).ok, false);
});

test('a wrong try still deletes the launch file (a guesser gets one shot per file)', () => {
  const { home, clock, s } = setup();
  writeLaunch(home, 0, clock.now());
  s.exchange('wrong');
  assert.equal(existsSync(join(home, ADMIN_LAUNCH_FILE)), false);
});

test('5 wrong codes block the exchange for 60 s, and the good code then works', () => {
  const { home, clock, s } = setup();
  for (let i = 0; i < 5; i++) s.exchange('bad');
  const { code } = writeLaunch(home, 0, clock.now());
  assert.deepEqual(s.exchange(code), { ok: false, status: 429 });
  clock.add(ADMIN_CODE_BLOCK_MS + 1);
  const { code: c2 } = writeLaunch(home, 0, clock.now());
  assert.ok(s.exchange(c2).ok);
});

test('session: idle 30 min ends it, use keeps it alive, 8 h is the hard limit', () => {
  const { home, clock, s } = setup();
  const r = s.exchange(writeLaunch(home, 0, clock.now()).code);
  assert.ok(r.ok);
  const sec = r.ok ? r.session : '';
  clock.add(ADMIN_SESSION_IDLE_MS - 1000);
  assert.equal(s.verify(sec), true);
  clock.add(ADMIN_SESSION_IDLE_MS - 1000);
  assert.equal(s.verify(sec), true);
  clock.add(ADMIN_SESSION_IDLE_MS + 1);
  assert.equal(s.verify(sec), false);
  assert.equal(s.active(), false);
  const r2 = s.exchange(writeLaunch(home, 0, clock.now()).code);
  const sec2 = r2.ok ? r2.session : '';
  for (let i = 0; i < 20; i++) { clock.add(ADMIN_SESSION_IDLE_MS - 1000); s.verify(sec2); }
  assert.ok(clock.now() > 0 && ADMIN_SESSION_MAX_MS < 20 * ADMIN_SESSION_IDLE_MS);
  assert.equal(s.verify(sec2), false);
});

test('a wrong or missing secret is refused, and a new login replaces the old session', () => {
  const { home, clock, s } = setup();
  const a = s.exchange(writeLaunch(home, 0, clock.now()).code);
  const b = s.exchange(writeLaunch(home, 0, clock.now()).code);
  assert.ok(a.ok && b.ok);
  if (a.ok && b.ok) { assert.equal(s.verify(a.session), false); assert.equal(s.verify(b.session), true); }
  assert.equal(s.verify('nope'), false);
  assert.equal(s.verify(undefined), false);
  assert.equal(s.verify(''), false);
});

test('confirm ids are one-time, short-lived and tied to the action', () => {
  const { clock, s } = setup();
  const id = s.confirm('rotate');
  assert.equal(s.consume(id, 'lid-off'), false);
  const id2 = s.confirm('rotate');
  assert.equal(s.consume(id2, 'rotate'), true);
  assert.equal(s.consume(id2, 'rotate'), false);
  const id3 = s.confirm('rotate');
  clock.add(ADMIN_CONFIRM_TTL_MS + 1);
  assert.equal(s.consume(id3, 'rotate'), false);
  assert.equal(s.consume(undefined, 'rotate'), false);
});

test('the portal guard is its own: it never touches another guard', () => {
  const { s } = setup();
  for (let i = 0; i < 6; i++) s.exchange('bad');
  assert.equal(s.guard.blocked('admin'), true);
  assert.equal(s.guard.blocked('1.2.3.4'), false);
});
