import test from 'node:test';
import assert from 'node:assert/strict';

import { diagnose, type DiagnoseInput } from '../src/admin/diagnose.ts';

const base = (o: Partial<DiagnoseInput> = {}): DiagnoseInput => ({
  version: '0.1.0', startedAt: 0, now: 134 * 60_000,
  tunnel: { url: 'https://solid-carry-aids.trycloudflare.com', healthy: true }, dns: 'ok',
  lastPhoneHost: 'solid-carry-aids.trycloudflare.com', failsLastHour: 0, blocked: 0, rotatedSinceStart: false,
  awake: { reason: 'protected', method: 'powercfg' }, battery: 80, charging: true, pause: null, ...o,
});
const st = (i: DiagnoseInput) => diagnose(i).checks.map((c) => c.status);

test('everything fine: nine checks in order, all passed, no cause', () => {
  const d = diagnose(base());
  assert.equal(d.checks.length, 9);
  assert.deepEqual(d.checks.map((c) => c.id), [1, 2, 3, 4, 5, 6, 7, 8, 9]);
  assert.ok(d.checks.every((c) => c.status === 'passed'));
  assert.equal(d.cause, null);
  assert.match(d.headline, /Nothing is wrong/);
  assert.equal(d.counts.passed, 9);
});

test('no tunnel: problem on 2, unknown on 3 and 4', () => {
  const d = diagnose(base({ tunnel: { url: null, healthy: false }, dns: 'skipped' }));
  assert.deepEqual(d.checks.slice(1, 4).map((c) => c.status), ['problem', 'unknown', 'unknown']);
  assert.equal(d.cause!.id, 2);
});

test('tunnel not answering is a problem with a fix', () => {
  const d = diagnose(base({ tunnel: { url: 'https://a-b.trycloudflare.com', healthy: false } }));
  assert.equal(d.checks[2]!.status, 'problem');
  assert.ok(d.checks[2]!.fix);
});

test('DNS failing is a problem', () => {
  assert.equal(diagnose(base({ dns: 'fail' })).checks[3]!.status, 'problem');
});

test('address changed since the phone connected is a warning that points to Pair a Phone', () => {
  const d = diagnose(base({ lastPhoneHost: 'workflow-sleeping.trycloudflare.com' }));
  const c = d.checks[4]!;
  assert.equal(c.status, 'warning');
  assert.equal(c.goto, 'pair');
  assert.match(c.detail, /workflow-sleeping.*solid-carry-aids/);
  assert.match(d.headline, /old tunnel address/);
});

test('no phone seen yet: unknown, not a warning', () => {
  assert.equal(diagnose(base({ lastPhoneHost: null })).checks[4]!.status, 'unknown');
});

test('wrong tries or a blocked address are a warning', () => {
  assert.equal(st(base({ failsLastHour: 7 }))[5], 'warning');
  assert.equal(st(base({ blocked: 1 }))[5], 'warning');
  assert.equal(st(base({ failsLastHour: 2 }))[5], 'passed');
});

test('keep awake: refused is a problem with the daemon detail; off is a warning', () => {
  const r = diagnose(base({ awake: { reason: 'refused', method: 'powercfg', detail: 'Windows refused' } })).checks[6]!;
  assert.deepEqual([r.status, r.detail], ['problem', 'Windows refused']);
  assert.equal(st(base({ awake: { reason: 'off', method: 'powercfg' } }))[6], 'warning');
});

test('battery: low and charging is a warning, low and not charging is a problem, none is unknown', () => {
  assert.equal(st(base({ battery: 10, charging: true }))[7], 'warning');
  assert.equal(st(base({ battery: 10, charging: false }))[7], 'problem');
  assert.equal(st(base({ battery: undefined }))[7], 'unknown');
});

test('a recent pause is reported as unknown with the times, and never as a problem', () => {
  const c = diagnose(base({ pause: { from: 3 * 3_600_000, to: 4 * 3_600_000 }, pauseReason: 'Windows said: battery.' })).checks[8]!;
  assert.equal(c.status, 'unknown');
  assert.match(c.detail, /did not run from/);
  assert.match(c.detail, /battery/);
});

test('a problem outranks a warning when choosing the cause', () => {
  const d = diagnose(base({ lastPhoneHost: 'x.trycloudflare.com', battery: 5, charging: false }));
  assert.equal(d.cause!.id, 8);
});

test('the relay is a tenth check, and only when it is set up', () => {
  const relay = { host: 'rc-relay.someone.workers.dev', connected: true };
  assert.equal(diagnose(base({ relay })).checks.length, 10);
  assert.equal(diagnose(base({ relay: null })).checks.length, 9);
  const off = diagnose(base({ relay: { ...relay, connected: false } }));
  assert.equal(off.cause!.id, 10);
  assert.equal(off.checks[9]!.status, 'warning');
});

test('with the relay connected, a missing or changed tunnel is not the reason a phone cannot connect', () => {
  const relay = { host: 'rc-relay.someone.workers.dev', connected: true };
  assert.equal(diagnose(base({ relay, tunnel: { url: 'https://a-b.trycloudflare.com', healthy: false }, dns: 'fail', lastPhoneHost: 'old-name.trycloudflare.com' })).cause, null);
  assert.equal(diagnose(base({ relay, lastPhoneHost: relay.host })).checks[4]!.status, 'passed');
  assert.equal(diagnose(base({ relay: { ...relay, connected: false }, tunnel: { url: null, healthy: false }, dns: 'skipped' })).cause!.id, 2);
});
