import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, utimesSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { usageDays } from '../src/usage.ts';

const day = (d: string, h: number, m = 0) => new Date(`${d}T${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:00`).getTime();
const line = (seq: number, ts: number, event: object) => JSON.stringify({ seq, ts, event }) + '\n';

test('usageDays counts prompts, tool calls, files and active minutes per local day', () => {
  const dir = mkdtempSync(join(tmpdir(), 'rc-usage-'));
  writeFileSync(join(dir, 's1.jsonl'),
    line(1, day('2026-12-03', 10), { kind: 'user', text: 'a' }) +
    line(2, day('2026-12-03', 10), { kind: 'state', state: 'working' }) +
    line(3, day('2026-12-03', 10, 1), { kind: 'acp', update: { sessionUpdate: 'tool_call', toolCallId: 't1', kind: 'edit', locations: [{ path: '/p/a.ts' }] } }) +
    line(4, day('2026-12-03', 10, 1), { kind: 'acp', update: { sessionUpdate: 'tool_call_update', toolCallId: 't1', status: 'completed' } }) +
    line(5, day('2026-12-03', 10, 10), { kind: 'state', state: 'done' }));
  writeFileSync(join(dir, 's2.jsonl'),
    line(1, day('2026-12-04', 9), { kind: 'user', text: 'b' }) +
    line(2, day('2026-12-04', 9), { kind: 'state', state: 'working' }) +
    line(3, day('2026-12-04', 9, 5), { kind: 'state', state: 'needs_you' }) +
    line(4, day('2026-12-04', 9, 7), { kind: 'state', state: 'idle' }) +
    line(5, day('2026-12-04', 9, 8), { kind: 'user', text: 'c' }));
  const days = usageDays(dir, 7, new Date('2026-12-04T12:00:00'));
  assert.equal(days.length, 7);
  assert.equal(days[6].date, '2026-12-04');
  assert.equal(days[5].date, '2026-12-03');
  assert.deepEqual(days[5], { date: '2026-12-03', prompts: 1, toolCalls: 1, filesChanged: 1, activeMinutes: 10 });
  assert.deepEqual(days[6], { date: '2026-12-04', prompts: 2, toolCalls: 0, filesChanged: 0, activeMinutes: 7 });
  assert.deepEqual(days[0], { date: '2026-11-28', prompts: 0, toolCalls: 0, filesChanged: 0, activeMinutes: 0 });
});

test('usageDays skips log files not modified within the window', () => {
  const dir = mkdtempSync(join(tmpdir(), 'rc-usage-'));
  const f = join(dir, 'old.jsonl');
  writeFileSync(f, line(1, day('2026-12-04', 9), { kind: 'user', text: 'x' }));
  const old = new Date('2026-01-01T00:00:00');
  utimesSync(f, old, old);
  const days = usageDays(dir, 7, new Date('2026-12-04T12:00:00'));
  assert.equal(days[6].prompts, 0);
});

test('usageDays sums cost and tokens reported by the CLI (ACP usage_update)', () => {
  const dir = mkdtempSync(join(tmpdir(), 'rc-usage-'));
  writeFileSync(join(dir, 's.jsonl'),
    line(1, day('2026-12-04', 9), { kind: 'acp', update: { sessionUpdate: 'usage_update', used: 29000, size: 1000000 } }) +
    line(2, day('2026-12-04', 9, 1), { kind: 'acp', update: { sessionUpdate: 'usage_update', used: 32631, size: 1000000, cost: { amount: 0.17, currency: 'USD' } } }) +
    line(3, day('2026-12-04', 9, 5), { kind: 'acp', update: { sessionUpdate: 'usage_update', used: 40000, size: 1000000, cost: { amount: 0.08, currency: 'USD' } } }));
  const d = usageDays(dir, 7, new Date('2026-12-04T12:00:00'))[6];
  assert.equal(Math.round(d.costUsd! * 100) / 100, 0.25);
  assert.equal(d.tokens, 40000);
});

test('files changed counts paths that arrive in tool_call_update (Claude style)', () => {
  const dir = mkdtempSync(join(tmpdir(), 'rc-usage-'));
  writeFileSync(join(dir, 's.jsonl'),
    line(1, day('2026-12-04', 9), { kind: 'acp', update: { sessionUpdate: 'tool_call', toolCallId: 't', kind: 'edit', locations: [] } }) +
    line(2, day('2026-12-04', 9), { kind: 'acp', update: { sessionUpdate: 'tool_call_update', toolCallId: 't', locations: [{ path: '/p/notes.txt' }] } }));
  assert.equal(usageDays(dir, 7, new Date('2026-12-04T12:00:00'))[6].filesChanged, 1);
});
