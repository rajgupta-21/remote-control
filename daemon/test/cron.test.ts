process.env.TZ = 'America/New_York'; // DST: 2026-03-08 02:00 → 03:00, 2026-11-01 02:00 → 01:00

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { describeCron, nextRun, parseCron } from '../src/cron.ts';

const at = (s: string) => new Date(s); // local time (no Z)
const iso = (d: Date | null) => (d ? `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}` : null);

test('every 15 minutes', () => {
  assert.equal(iso(nextRun('*/15 * * * *', at('2026-12-10T10:07:30'))), '2026-12-10 10:15');
  assert.equal(iso(nextRun('*/15 * * * *', at('2026-12-10T10:45:00'))), '2026-12-10 11:00');
});

test('daily at 09:30 is strictly after the given time', () => {
  assert.equal(iso(nextRun('30 9 * * *', at('2026-12-10T09:30:00'))), '2026-12-11 09:30');
  assert.equal(iso(nextRun('30 9 * * *', at('2026-12-10T09:29:59'))), '2026-12-10 09:30');
});

test('weekdays at 08:00, Friday evening → Monday', () => {
  assert.equal(iso(nextRun('0 8 * * 1-5', at('2026-12-11T18:00'))), '2026-12-14 08:00'); // Fri → Mon
  assert.equal(iso(nextRun('0 8 * * MON-FRI', at('2026-12-11T18:00'))), '2026-12-14 08:00');
});

test('weekly on some days, lists and Sunday as 0 or 7', () => {
  assert.equal(iso(nextRun('0 20 * * 2,4', at('2026-12-10T21:00'))), '2026-12-15 20:00'); // Thu → Tue
  assert.equal(iso(nextRun('0 7 * * 7', at('2026-12-10T00:00'))), '2026-12-13 07:00');
  assert.equal(iso(nextRun('0 7 * * 0', at('2026-12-10T00:00'))), '2026-12-13 07:00');
});

test('month ends: the 31st skips short months', () => {
  assert.equal(iso(nextRun('0 0 31 * *', at('2027-01-31T12:00'))), '2027-03-31 00:00');
});

test('leap day', () => {
  assert.equal(iso(nextRun('0 9 29 2 *', at('2026-01-01T00:00'))), '2028-02-29 09:00');
});

test('day-of-month and day-of-week both set → either matches (standard cron)', () => {
  assert.equal(iso(nextRun('0 0 1 * 1', at('2026-12-02T00:00'))), '2026-12-07 00:00'); // Monday before the 1st
});

test('DST spring forward: a time that does not exist runs at the first minute after the gap', () => {
  const d = nextRun('30 2 * * *', at('2026-03-07T03:00'));
  assert.equal(iso(d), '2026-03-08 03:30');
  assert.equal(iso(nextRun('30 2 * * *', d!)), '2026-03-09 02:30');
});

test('DST fall back: 01:30 that happens twice runs once', () => {
  const first = nextRun('30 1 * * *', at('2026-11-01T00:00'))!;
  assert.equal(iso(first), '2026-11-01 01:30');
  const second = nextRun('30 1 * * *', first)!;
  assert.equal(iso(second), '2026-11-02 01:30');
});

test('hourly across the fall-back hour does not loop or go backwards', () => {
  let t = at('2026-11-01T00:30');
  const seen: number[] = [];
  for (let i = 0; i < 4; i++) { t = nextRun('0 * * * *', t)!; seen.push(t.getTime()); }
  for (let i = 1; i < seen.length; i++) assert.ok(seen[i]! > seen[i - 1]!);
});

test('invalid expressions are rejected with a readable message', () => {
  for (const bad of ['', '* * * *', '60 * * * *', '* 24 * * *', '* * 0 * *', '* * * 13 *', '* * * * 8', '*/0 * * * *', 'a b c d e', '5-1 * * * *']) {
    assert.throws(() => parseCron(bad), /cron/i, bad);
  }
});

test('an expression that can never match returns null instead of looping', () => {
  assert.equal(nextRun('0 0 30 2 *', at('2026-01-01T00:00')), null);
});

test('describeCron gives plain words for the presets', () => {
  assert.equal(describeCron('*/15 * * * *'), 'Every 15 minutes');
  assert.equal(describeCron('30 9 * * *'), 'Every day at 09:30');
  assert.equal(describeCron('0 8 * * 1-5'), 'Weekdays at 08:00');
  assert.equal(describeCron('0 20 * * 2,4'), 'Tue, Thu at 20:00');
  assert.equal(describeCron('0 0 1 * *'), 'Custom: 0 0 1 * *');
});
