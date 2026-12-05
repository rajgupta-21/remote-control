import { test } from 'node:test';
import assert from 'node:assert/strict';
import { cliCommand } from '../src/platform/spawn.ts';

test('on Windows, CLIs go through the shell so npm .cmd shims resolve', () => {
  assert.deepEqual(cliCommand('kiro-cli', ['acp'], 'win32'), { cmd: 'kiro-cli', args: ['acp'], shell: true });
});

test('elsewhere, CLIs are executed directly', () => {
  assert.deepEqual(cliCommand('kiro-cli', ['acp'], 'linux'), { cmd: 'kiro-cli', args: ['acp'], shell: false });
});
