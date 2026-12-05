import { test } from 'node:test';
import assert from 'node:assert/strict';
import { makeClaudeAdapter } from '../src/adapters/claude.ts';

test('spawn runs the bundled claude-agent-acp with node in cwd', () => {
  const calls: any[] = [];
  const c = makeClaudeAdapter({
    spawn: ((cmd: string, args: string[], opts: any) => { calls.push({ cmd, args, opts }); return {} as any; }) as any,
    run: async () => ({ code: 0, stdout: '' }),
    entry: '/x/claude-agent-acp/dist/index.js',
  });
  c.spawn({ cwd: '/p', model: 'ignored-here' });
  assert.equal(calls[0].cmd, process.execPath);
  assert.deepEqual(calls[0].args, ['/x/claude-agent-acp/dist/index.js']);
  assert.equal(calls[0].opts.cwd, '/p');
  assert.equal(c.id, 'claude');
});

test('detect parses claude --version and auth status JSON', async () => {
  const c = makeClaudeAdapter({
    spawn: (() => ({})) as any,
    run: async (_c, args) =>
      args[0] === '--version' ? { code: 0, stdout: '2.1.335 (Claude Code)\n' } : { code: 0, stdout: '{"loggedIn": false}' },
    entry: '/x',
  });
  assert.deepEqual(await c.detect(), { id: 'claude', name: 'Claude Code', installed: true, version: '2.1.335', loggedIn: false });
});

test('detect reports not installed when claude is missing', async () => {
  const c = makeClaudeAdapter({ spawn: (() => ({})) as any, run: async () => { throw new Error('ENOENT'); }, entry: '/x' });
  assert.deepEqual(await c.detect(), { id: 'claude', name: 'Claude Code', installed: false });
});
