import { test } from 'node:test';
import assert from 'node:assert/strict';
import { decide, ruleFor } from '../src/policy.ts';

test('risky auto-allows read-ish kinds', () => {
  for (const k of ['read', 'search', 'fetch', 'think']) assert.equal(decide('risky', k, 'x', []), 'allow', k);
});
test('risky asks for write/exec kinds', () => {
  for (const k of ['edit', 'execute', 'delete', 'move', 'other']) assert.equal(decide('risky', k, 'x', []), 'ask', k);
});
test('everything asks even for read', () => assert.equal(decide('everything', 'read', 'x', []), 'ask'));
test('nothing allows execute', () => assert.equal(decide('nothing', 'execute', 'rm -rf x', []), 'allow'));
test('a session rule allows a matching command', () => {
  assert.equal(decide('risky', 'execute', 'npm test', ['execute:npm']), 'allow');
  assert.equal(decide('risky', 'execute', 'rm x', ['execute:npm']), 'ask');
});
test('ruleFor uses kind and first word', () => {
  assert.equal(ruleFor('execute', 'npm test -- a'), 'execute:npm');
  assert.equal(ruleFor('edit', '  src/a.ts'), 'edit:src/a.ts');
});
