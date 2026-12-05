import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { searchSessions } from '../src/searchsessions.ts';

const line = (seq: number, event: object) => JSON.stringify({ seq, ts: seq, event }) + '\n';

function logs(): string {
  const d = mkdtempSync(join(tmpdir(), 'rc-logs-'));
  writeFileSync(join(d, 'a.jsonl'), line(1, { kind: 'state', state: 'idle', summary: { title: 'Fix checkout rounding', cwd: '/p/shop' } }) + line(2, { kind: 'user', text: 'the CART total shows 19.999 for three items' }));
  writeFileSync(join(d, 'b.jsonl'), line(1, { kind: 'state', state: 'idle', summary: { title: 'Add webhook', cwd: '/p/api' } }) + line(2, { kind: 'user', text: 'stripe events' }));
  for (let i = 0; i < 40; i++) writeFileSync(join(d, `m${i}.jsonl`), line(1, { kind: 'state', state: 'idle', summary: { title: `many ${i}`, cwd: '/p/m' } }));
  return d;
}

test('matches titles and prompts, case-insensitive, with a snippet', () => {
  const d = logs();
  const hits = searchSessions(d, 'cart total');
  assert.equal(hits.length, 1);
  assert.equal(hits[0].sessionId, 'a'); assert.equal(hits[0].title, 'Fix checkout rounding'); assert.equal(hits[0].cwd, '/p/shop');
  assert.match(hits[0].snippet, /CART total shows/);
  assert.equal(searchSessions(d, 'WEBHOOK')[0].sessionId, 'b');
});

test('at most 30 hits, and an empty query finds nothing', () => {
  const d = logs();
  assert.equal(searchSessions(d, 'many').length, 30);
  assert.deepEqual(searchSessions(d, ' '), []);
});
