import test from 'node:test';
import assert from 'node:assert/strict';

import { PowerLog, parseWindowsEvents, sleepReason, wakeTimes, windowsScript, type RunResult } from '../src/admin/powerlog.ts';
import { POWERLOG_CACHE_MS, POWERLOG_FAIL_CACHE_MS } from '../src/constants/index.ts';

const KP = 'Microsoft-Windows-Kernel-Power';
const PT = 'Microsoft-Windows-Power-Troubleshooter';
const sleep = (t: string, reason: string) => ({ t, id: 42, p: KP, m: `The system is entering sleep.\r\n\r\nSleep Reason: ${reason}` });
const crit = (t: string) => ({ t, id: 524, p: KP, m: 'Critical Battery Trigger Met' });
const wake = (t: string, s: string, w: string) => ({ t, id: 1, p: PT, m: `The system has returned from a low power state.\r\n\r\nSleep Time: ?${s.slice(0, 4)}?-?${s.slice(5, 7)}?-?${s.slice(8)}Z\r\nWake Time: ?${w.slice(0, 4)}?-?${w.slice(5, 7)}?-?${w.slice(8)}Z\r\n\r\nWake Source: Unknown` });

const SAMPLE = [
  crit('2026-12-27T14:58:57.0000000Z'),
  sleep('2026-12-27T14:58:59.9754000Z', 'Battery'),
  wake('2026-12-27T15:53:33.0000000Z', '2026-12-27T14:58:57.946155700', '2026-12-27T15:53:32.950266600'),
  sleep('2026-12-26T20:02:49.0330000Z', 'Application API'),
  { t: '2026-12-25T12:00:04Z', id: 42, p: KP, m: 'Sleep Reason: System Idle' },
  { t: '2026-12-25T15:00:07Z', id: 42, p: KP, m: 'Sleep Reason: Hibernate from Sleep - Fixed Timeout' },
  { t: '2026-12-25T10:00:00Z', id: 1, p: 'Some-Other-Provider', m: 'ignored' },
  { t: '2026-12-25T10:00:00Z', id: 42, p: 'Some-Other-Provider', m: 'Sleep Reason: Battery' },
];

test('reasons are read from the English text', () => {
  assert.equal(sleepReason('Sleep Reason: Battery'), 'battery');
  assert.equal(sleepReason('Sleep Reason: Application API'), 'application');
  assert.equal(sleepReason('Sleep Reason: System Idle'), 'idle');
  assert.equal(sleepReason('Sleep Reason: Hibernate from Sleep - Fixed Timeout'), 'hibernate_timeout');
  assert.equal(sleepReason('Sleep Reason: Button or Lid'), 'lid');
  assert.equal(sleepReason('Ruhezustand wegen Akku'), 'other');
  assert.equal(sleepReason(''), 'other');
});

test('wake text with odd marks between the digits gives both times', () => {
  const w = wakeTimes('Sleep Time: ?2026?-?12?-?27T14:58:57.946155700Z\nWake Time: ?2026?-?12?-?27T15:53:32.950266600Z')!;
  assert.equal(new Date(w.sleep).toISOString(), '2026-12-27T14:58:57.000Z');
  assert.equal(Math.round((w.wake - w.sleep) / 60000), 55);
  assert.equal(wakeTimes('no times here'), null);
});

test('events are paired with their wake and critical-battery trigger, newest first', () => {
  const ev = parseWindowsEvents(JSON.stringify(SAMPLE))!;
  assert.equal(ev.length, 4);
  assert.deepEqual(ev.map((e) => e.reason), ['battery', 'application', 'hibernate_timeout', 'idle']);
  assert.equal(ev[0]!.criticalBattery, true);
  assert.equal(ev[0]!.durationMin, 55);
  assert.equal(ev[0]!.wokeAt, '2026-12-27T15:53:32.000Z');
  assert.equal(ev[1]!.criticalBattery, undefined);
  assert.equal(ev[1]!.wokeAt, undefined);
});

test('a sleep from another provider is ignored', () => {
  assert.equal(parseWindowsEvents(JSON.stringify(SAMPLE))!.some((e) => e.at.startsWith('2026-12-25T10')), false);
});

test('empty output, [] and null all mean no events; one object works; garbage is a parse error', () => {
  assert.deepEqual(parseWindowsEvents(''), []);
  assert.deepEqual(parseWindowsEvents('[]'), []);
  assert.deepEqual(parseWindowsEvents('null'), []);
  assert.equal(parseWindowsEvents(JSON.stringify(SAMPLE[1]))!.length, 1);
  assert.equal(parseWindowsEvents('{ truncated'), null);
  assert.equal(parseWindowsEvents('\uFEFF[]')!.length, 0);
});

test('events without a time or id are skipped', () => {
  assert.deepEqual(parseWindowsEvents(JSON.stringify([{ id: 42, p: KP, m: 'x' }, { t: 'bad', id: 42, p: KP }, { t: '2026-12-27T00:00:00Z', p: KP }])), []);
});

test('the script is fixed text with the provider and id filters and no request value', () => {
  const s = windowsScript();
  assert.match(s, /Microsoft-Windows-Kernel-Power/);
  assert.match(s, /Id=42,524/);
  assert.match(s, /-MaxEvents 200/);
  assert.ok(!/-AsArray/.test(s));
});

function log(os: any, results: RunResult[], clock = { t: 1000 }) {
  const calls: string[][] = [];
  const run = async (cmd: string, args: string[]) => { calls.push([cmd, ...args]); await new Promise((r) => setTimeout(r, 5)); return results.shift() ?? { kind: 'failed' as const }; };
  return { calls, clock, l: new PowerLog(os, run, () => clock.t) };
}

test('WSL uses the absolute powershell path, Windows the bare name, other systems are unsupported', async () => {
  const a = log('wsl', [{ kind: 'ok', stdout: '[]' }]);
  await a.l.get();
  assert.equal(a.calls[0]![0], '/mnt/c/Windows/System32/WindowsPowerShell/v1.0/powershell.exe');
  const b = log('windows', [{ kind: 'ok', stdout: '[]' }]);
  await b.l.get();
  assert.equal(b.calls[0]![0], 'powershell.exe');
  const c = log('linux', []);
  const r = await c.l.get();
  assert.deepEqual([r.ok, c.calls.length], [false, 0]);
  assert.equal(!r.ok && r.error, 'unsupported');
});

test('each runner failure becomes its own error kind', async () => {
  for (const kind of ['unavailable', 'timeout', 'too-large', 'failed', 'no-permission'] as const) {
    const r = await log('wsl', [{ kind }]).l.get();
    assert.equal(!r.ok && r.error, kind);
  }
  const p = await log('wsl', [{ kind: 'ok', stdout: 'garbage{' }]).l.get();
  assert.equal(!p.ok && p.error, 'parse');
});

test('a second call within 60 s runs nothing; concurrent calls share one command', async () => {
  const x = log('wsl', [{ kind: 'ok', stdout: '[]' }, { kind: 'ok', stdout: '[]' }]);
  await Promise.all([x.l.get(), x.l.get(), x.l.get()]);
  assert.equal(x.calls.length, 1);
  x.clock.t += POWERLOG_CACHE_MS - 1;
  await x.l.get();
  assert.equal(x.calls.length, 1);
  x.clock.t += 2;
  await x.l.get();
  assert.equal(x.calls.length, 2);
});

test('a failure is cached for 10 s only', async () => {
  const x = log('wsl', [{ kind: 'timeout' }, { kind: 'ok', stdout: '[]' }]);
  await x.l.get();
  x.clock.t += POWERLOG_FAIL_CACHE_MS - 1;
  assert.equal((await x.l.get()).ok, false);
  assert.equal(x.calls.length, 1);
  x.clock.t += 2;
  assert.equal((await x.l.get()).ok, true);
});
