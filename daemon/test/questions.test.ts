import { test } from 'node:test';
import assert from 'node:assert/strict';
import { parseQuestion, toContent } from '../src/questions.ts';

// The shape claude-agent-acp builds for AskUserQuestion (askUserQuestionsToCreateRequest).
const one = {
  mode: 'form', sessionId: 's', message: 'Which database should the cache use?',
  requestedSchema: { type: 'object', properties: {
    question_0: { type: 'string', title: 'Database', oneOf: [{ const: 'Redis', title: 'Redis', description: 'Fast' }, { const: 'SQLite', title: 'SQLite' }] },
    question_0_custom: { type: 'string', title: 'Other', description: 'Type your own answer…' },
  } },
};
const two = {
  mode: 'form', sessionId: 's', message: 'Please answer the following questions.',
  requestedSchema: { type: 'object', properties: {
    question_0: { type: 'string', title: 'Database', description: 'Which database?', oneOf: [{ const: 'Redis', title: 'Redis' }] },
    question_0_custom: { type: 'string', title: 'Other' },
    question_1: { type: 'array', title: 'Checks', description: 'Which checks?', items: { anyOf: [{ const: 'Unit', title: 'Unit tests' }, { const: 'Lint', title: 'Lint' }] } },
    question_1_custom: { type: 'string', title: 'Other' },
  } },
};

test('a single question takes its text from the message and pairs the Other field', () => {
  const q = parseQuestion('r1', one)!;
  assert.equal(q.requestId, 'r1');
  assert.deepEqual(q.fields, [{
    key: 'question_0', question: 'Which database should the cache use?', header: 'Database', multi: false,
    options: [{ value: 'Redis', label: 'Redis', description: 'Fast' }, { value: 'SQLite', label: 'SQLite' }], customKey: 'question_0_custom',
  }]);
});

test('several questions: each takes its own text; arrays are multi-select', () => {
  const q = parseQuestion('r2', two)!;
  assert.deepEqual(q.fields.map((f) => [f.key, f.question, f.multi, f.options.length, f.customKey]), [
    ['question_0', 'Which database?', false, 1, 'question_0_custom'],
    ['question_1', 'Which checks?', true, 2, 'question_1_custom'],
  ]);
});

test('url mode and empty forms are not questions', () => {
  assert.equal(parseQuestion('r', { mode: 'url', url: 'https://x' }), null);
  assert.equal(parseQuestion('r', { mode: 'form', message: 'x', requestedSchema: { type: 'object', properties: {} } }), null);
});

test('a boolean field becomes Yes/No and its answer goes back as a boolean', () => {
  const req = { mode: 'form', message: 'Switch to a fallback model?', requestedSchema: { type: 'object', properties: { ok: { type: 'boolean', title: 'Allow' } } } };
  const q = parseQuestion('r', req)!;
  assert.deepEqual(q.fields[0].options.map((o) => o.value), ['true', 'false']);
  assert.deepEqual(toContent(req, { ok: 'true' }), { ok: true });
});

test('answers keep only known fields and the right types', () => {
  assert.deepEqual(toContent(two, { question_0: 'Redis', question_1: ['Unit', 'Lint'], question_1_custom: 'e2e', evil: 'x' }),
    { question_0: 'Redis', question_1: ['Unit', 'Lint'], question_1_custom: 'e2e' });
  assert.deepEqual(toContent(two, { question_1: 'Unit' }), { question_1: ['Unit'] });
});
