import { test } from 'node:test';
import assert from 'node:assert/strict';
import { recapItems } from '../src/recap.ts';

const ev = (ts: number, event: object) => ({ seq: 0, ts, event });

test('recap counts activity after `since`, needing-you first, with the last reply line', () => {
  const since = 1_000;
  const sessions = [
    { id: 'a', title: 'Fix login', project: 'web', state: 'done', filesChanged: 3 },
    { id: 'b', title: 'Old', project: 'web', state: 'idle', filesChanged: 0 },
    { id: 'c', title: 'Deploy', project: 'api', state: 'needs_you', filesChanged: 1 },
  ];
  const logs: Record<string, any[]> = {
    a: [ev(500, { kind: 'user', text: 'old' }), ev(1500, { kind: 'user', text: 'fix it' }), ev(1600, { kind: 'acp', update: { sessionUpdate: 'tool_call', toolCallId: 't1' } }),
      ev(1700, { kind: 'acp', update: { sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Fixed the login bug.\nDetails…' } } })],
    b: [ev(200, { kind: 'user', text: 'x' })],
    c: [ev(2000, { kind: 'permission', request: {} })],
  };
  const items = recapItems(sessions as any, (id) => logs[id]!, since);
  assert.deepEqual(items.map((i) => i.sessionId), ['c', 'a']);
  assert.deepEqual({ ...items[1] }, { sessionId: 'a', title: 'Fix login', project: 'web', state: 'done', prompts: 1, toolCalls: 1, filesChanged: 3, needsYou: false, last: 'Fixed the login bug.' });
  assert.equal(items[0]!.needsYou, true);
});
