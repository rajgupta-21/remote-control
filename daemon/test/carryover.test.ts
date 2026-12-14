import { test } from 'node:test';
import assert from 'node:assert/strict';
import { buildCarryOver, CARRYOVER_MAX } from '../src/carryover.ts';

const user = (text: string) => ({ event: { kind: 'user', text } });
const say = (text: string) => ({ event: { kind: 'acp', update: { sessionUpdate: 'agent_message_chunk', content: { type: 'text', text } } } });
const other = { event: { kind: 'acp', update: { sessionUpdate: 'usage_update', used: 1, size: 2 } } };

test('goal, recent prompts, files, last reply and the failed prompt, in that order', () => {
  const events = [user('Fix the login crash'), say('Looking'), say(' at it.'), other, user('Also add a test'), say('Added test.'), user('Now run the suite')];
  const t = buildCarryOver({ events, from: 'Claude', to: 'Kiro', files: ['src/login.ts', 'test/login.test.ts'], failedPrompt: 'Now run the suite' });
  assert.match(t, /^You are continuing a task that Claude was working on/);
  assert.match(t, /git status/);
  const order = ['## The goal\nFix the login crash', "## The user's recent requests\n- Also add a test", '## Files changed so far\n- src/login.ts\n- test/login.test.ts', "## Claude's last reply\nAdded test.", '## What the user asked when Claude stopped\nNow run the suite', 'Carry on from here as Kiro.'];
  let at = -1;
  for (const part of order) {
    const i = t.indexOf(part);
    assert.ok(i > at, `${part} in order`);
    at = i;
  }
  assert.ok(!t.includes('- Now run the suite'), 'the failed prompt is not repeated as a recent request');
});

test('first prompt failing: the goal is the failed prompt, said once; empty sections are left out', () => {
  const t = buildCarryOver({ events: [user('Build the page')], from: 'Claude', to: 'Kiro', files: [], failedPrompt: 'Build the page' });
  assert.equal(t.split('Build the page').length - 1, 1);
  assert.ok(!t.includes('## Files changed'));
  assert.ok(!t.includes('recent requests'));
  assert.ok(!t.includes('last reply'));
});

test('long logs stay within the budget; long replies keep their end', () => {
  const big = 'x'.repeat(5_000);
  const events = [user(big), ...Array.from({ length: 20 }, (_, i) => [user(`step ${i} ${big}`), say(`reply ${i} ${big} END${i}`)]).flat()];
  const t = buildCarryOver({ events, from: 'Kiro', to: 'Claude', files: Array.from({ length: 100 }, (_, i) => `f${i}.ts`), failedPrompt: 'go' });
  assert.ok(t.length <= CARRYOVER_MAX);
  assert.match(t, /END19/);
  assert.match(t, /…and 60 more/);
  assert.ok(!t.includes('step 13'), 'only the last five prompts');
});
