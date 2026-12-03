import { test } from 'node:test';
import { DIFF_CAP } from '../src/constants/index.ts';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { isRepo, branch, snapshot, changes, diff, commit, restore } from '../src/git.ts';

function repo(): string {
  const d = mkdtempSync(join(tmpdir(), 'rc-git-'));
  const g = (...a: string[]) => execFileSync('git', a, { cwd: d });
  g('init', '-q', '-b', 'main');
  g('config', 'user.email', 't@t'); g('config', 'user.name', 't');
  writeFileSync(join(d, 'a.txt'), 'one\n');
  writeFileSync(join(d, 'c.txt'), 'keep\n');
  g('add', '.'); g('commit', '-q', '-m', 'init');
  return d;
}

test('isRepo and branch', async () => {
  const d = repo();
  assert.equal(await isRepo(d), true);
  assert.equal(await branch(d), 'main');
  assert.equal(await isRepo(mkdtempSync(join(tmpdir(), 'rc-nogit-'))), false);
});

test('changes separates session files from the owner\'s prior edits', async () => {
  const d = repo();
  writeFileSync(join(d, 'a.txt'), 'one\nmine\n'); // owner's edit before session
  const prior = await snapshot(d);
  assert.deepEqual([...prior], ['a.txt']);
  writeFileSync(join(d, 'b.txt'), 'x\ny\n'); // session creates b
  const files = await changes(d, new Set(['b.txt']), prior);
  const a = files.find((f) => f.path === 'a.txt')!;
  const b = files.find((f) => f.path === 'b.txt')!;
  assert.equal(a.fromSession, false);
  assert.equal(b.fromSession, true);
  assert.equal(b.status, '?');
  assert.equal(b.added, 2);
  assert.equal(a.added, 1);
});

test('touching a file that already had edits sets hadPriorChanges', async () => {
  const d = repo();
  writeFileSync(join(d, 'a.txt'), 'one\nmine\n');
  const prior = await snapshot(d);
  writeFileSync(join(d, 'a.txt'), 'one\nmine\nagent\n');
  const [a] = await changes(d, new Set(['a.txt']), prior);
  assert.equal(a.fromSession, true);
  assert.equal(a.hadPriorChanges, true);
});

test('commit includes only the given paths', async () => {
  const d = repo();
  writeFileSync(join(d, 'a.txt'), 'dirty\n');
  writeFileSync(join(d, 'b.txt'), 'new\n');
  const sha = await commit(d, ['b.txt'], 'add b');
  assert.match(sha, /^[0-9a-f]{7,}$/);
  const left = await changes(d, new Set(), new Set());
  assert.deepEqual(left.map((f) => f.path), ['a.txt']);
});

test('restore reverts tracked files and deletes untracked ones', async () => {
  const d = repo();
  writeFileSync(join(d, 'c.txt'), 'changed\n');
  writeFileSync(join(d, 'b.txt'), 'new\n');
  await restore(d, ['b.txt', 'c.txt']);
  assert.equal(existsSync(join(d, 'b.txt')), false);
  assert.deepEqual(await changes(d, new Set(), new Set()), []);
});

test('diff of an untracked file is all additions; huge diffs are truncated', async () => {
  const d = repo();
  writeFileSync(join(d, 'n.txt'), 'l1\nl2\n');
  const small = await diff(d, 'n.txt');
  assert.match(small.diff, /\+l1/);
  assert.equal(small.truncated, false);
  writeFileSync(join(d, 'big.txt'), 'x'.repeat(100) + '\n'.repeat(1) + ('y'.repeat(99) + '\n').repeat(3000));
  const big = await diff(d, 'big.txt');
  assert.equal(big.truncated, true);
  assert.ok(big.diff.length <= DIFF_CAP);
});
