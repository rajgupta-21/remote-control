import { test } from 'node:test';
import { tempDir } from './helpers.ts';
import assert from 'node:assert/strict';
import { makeKiroAdapter } from '../src/adapters/kiro.ts';

test('spawn builds `kiro-cli acp --model m` in cwd', () => {
  const calls: any[] = [];
  const k = makeKiroAdapter({
    spawn: ((cmd: string, args: string[], opts: any) => { calls.push({ cmd, args, opts }); return {} as any; }) as any,
    run: async () => ({ code: 0, stdout: '' }),
  });
  k.spawn({ cwd: '/p', model: 'm' });
  assert.equal(calls[0].cmd, 'kiro-cli');
  assert.deepEqual(calls[0].args, ['acp', '--model', 'm']);
  assert.equal(calls[0].opts.cwd, '/p');
});

test('spawn passes --agent when given', () => {
  const calls: any[] = [];
  const k = makeKiroAdapter({
    spawn: ((cmd: string, args: string[]) => { calls.push(args); return {} as any; }) as any,
    run: async () => ({ code: 0, stdout: '' }),
  });
  k.spawn({ cwd: '/p', agent: 'reviewer' });
  assert.deepEqual(calls[0], ['acp', '--agent', 'reviewer']);
});

test('detect parses version and login state', async () => {
  const k = makeKiroAdapter({
    spawn: (() => ({})) as any,
    run: async (_c, args) =>
      args[0] === '--version' ? { code: 0, stdout: 'kiro-cli 3.8.1\n' } : { code: 1, stdout: 'Not logged in' },
  });
  assert.deepEqual(await k.detect(), { id: 'kiro', name: 'kiro-cli', installed: true, version: '3.8.1', loggedIn: false });
});

test('detect reports not installed when the binary is missing', async () => {
  const k = makeKiroAdapter({
    spawn: (() => ({})) as any,
    run: async () => { throw Object.assign(new Error('nope'), { code: 'ENOENT' }); },
  });
  assert.deepEqual(await k.detect(), { id: 'kiro', name: 'kiro-cli', installed: false });
});

test('fix: on native Windows kiro has no one-shot (cmd.exe would split and run the prompt)', () => {
  assert.equal(makeKiroAdapter({ platform: 'win32' }).oneShot, undefined);
  assert.equal(typeof makeKiroAdapter({ platform: 'linux' }).oneShot, 'function');
});

test('listSaved reads kiro-cli 3.x sessions from disk when --all-cwds answers []', async () => {
  const { mkdirSync, writeFileSync } = await import('node:fs');
  const { join } = await import('node:path');
  const root = tempDir('rc-kiro-');
  mkdirSync(join(root, 'abc', 'sess_1'), { recursive: true });
  writeFileSync(join(root, 'abc', 'sess_1', 'session.json'), JSON.stringify({ id: 'sess_1', title: 'Fix login', workspacePaths: ['/p/app'], lastModifiedAt: '2026-12-01T00:00:00.000Z' }));
  writeFileSync(join(root, 'dashboard-search.db-wal'), '');
  const a = makeKiroAdapter({ savedRoot: root, run: async () => ({ code: 0, stdout: '[]' }) });
  assert.deepEqual(await a.listSaved!(), [{ id: 'sess_1', cwd: '/p/app', title: 'Fix login', updatedAt: '2026-12-01T00:00:00.000Z' }]);
});
