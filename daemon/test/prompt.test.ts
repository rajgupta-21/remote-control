import { test } from 'node:test';
import assert from 'node:assert/strict';
import { PassThrough } from 'node:stream';
import { makeAsker } from '../src/prompt.ts';

test('answers piped in all at once reach consecutive questions', async () => {
  const input = new PassThrough();
  const ask = makeAsker(input, new PassThrough());
  input.end('y\nN\n');
  assert.equal(await ask('first? '), 'y');
  assert.equal(await ask('second? '), 'n');
  ask.close();
});

test('a question asked after input ended gets an empty answer instead of hanging', async () => {
  const input = new PassThrough();
  const ask = makeAsker(input, new PassThrough());
  input.end('y\n');
  assert.equal(await ask('first? '), 'y');
  assert.equal(await ask('second? '), '');
  ask.close();
});
