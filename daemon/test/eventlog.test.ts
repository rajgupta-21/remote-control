import { test } from 'node:test';
import assert from 'node:assert/strict';
import { appendFileSync, mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { EventLog } from '../src/eventlog.ts';

const dir = () => mkdtempSync(join(tmpdir(), 'rc-log-'));

test('append returns increasing seqs from 1', () => {
  const l = new EventLog('a', dir());
  assert.deepEqual([1, 2, 3].map((i) => l.append({ i })), [1, 2, 3]);
  assert.equal(l.lastSeq, 3);
});

test('since(2) of 5 returns 3,4,5', () => {
  const l = new EventLog('a', dir());
  for (let i = 0; i < 5; i++) l.append({ i });
  assert.deepEqual(l.since(2).map((e) => e.seq), [3, 4, 5]);
  assert.deepEqual(l.since(2)[0].event, { i: 2 });
});

test('load after restart continues numbering', () => {
  const d = dir();
  const l = new EventLog('a', d);
  l.append({ x: 1 }); l.append({ x: 2 });
  const r = EventLog.load('a', d);
  assert.equal(r.lastSeq, 2);
  assert.equal(r.append({ x: 3 }), 3);
  assert.deepEqual(r.since(0).map((e) => e.seq), [1, 2, 3]);
});

test('a partial last line is skipped on load', () => {
  const d = dir();
  const l = new EventLog('a', d);
  l.append({ x: 1 });
  appendFileSync(join(d, 'a.jsonl'), '{"seq":2,"ts":1,"ev');
  const r = EventLog.load('a', d);
  assert.equal(r.lastSeq, 1);
  assert.equal(r.append({ x: 2 }), 2);
});

test('since() older than the memory window reads from disk', () => {
  const l = new EventLog('a', dir(), 3);
  for (let i = 0; i < 10; i++) l.append({ i });
  assert.deepEqual(l.since(0).map((e) => e.seq), [1, 2, 3, 4, 5, 6, 7, 8, 9, 10]);
  assert.deepEqual(l.since(8).map((e) => e.seq), [9, 10]);
});
