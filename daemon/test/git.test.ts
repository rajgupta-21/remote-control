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

import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { revertHunk, splitHunks } from '../src/git.ts';
import { ConflictError } from '../src/errors.ts';

function twoHunkRepo(): string {
  const d = repo();
  const lines = Array.from({ length: 40 }, (_, i) => `line ${i + 1}`);
  writeFileSync(join(d, 'a.txt'), lines.join('\n') + '\n');
  execFileSync('git', ['commit', '-qam', 'forty lines'], { cwd: d });
  lines[2] = 'line 3 CHANGED';
  lines[35] = 'line 36 CHANGED';
  writeFileSync(join(d, 'a.txt'), lines.join('\n') + '\n');
  return d;
}

test('splitHunks hashes each hunk from its @@ line', async () => {
  const d = twoHunkRepo();
  const hs = splitHunks((await diff(d, 'a.txt')).diff);
  assert.equal(hs.length, 2);
  const body = hs[0].text.slice(hs[0].text.indexOf('@@')).replace(/\n$/, '');
  assert.equal(hs[0].hash, createHash('sha1').update(body).digest('hex'));
  assert.match(hs[0].text, /^diff --git/);
});

test('revertHunk undoes only that hunk', async () => {
  const d = twoHunkRepo();
  const hs = splitHunks((await diff(d, 'a.txt')).diff);
  await revertHunk(d, 'a.txt', 1, hs[1].hash);
  const now = readFileSync(join(d, 'a.txt'), 'utf8');
  assert.match(now, /line 3 CHANGED/);
  assert.match(now, /line 36\n/);
  assert.equal(splitHunks((await diff(d, 'a.txt')).diff).length, 1);
});

test('revertHunk refuses when the file changed since the phone looked', async () => {
  const d = twoHunkRepo();
  const hs = splitHunks((await diff(d, 'a.txt')).diff);
  writeFileSync(join(d, 'a.txt'), readFileSync(join(d, 'a.txt'), 'utf8').replace('line 36 CHANGED', 'line 36 AGAIN'));
  await assert.rejects(revertHunk(d, 'a.txt', 1, hs[1].hash), ConflictError);
  assert.match(readFileSync(join(d, 'a.txt'), 'utf8'), /line 36 AGAIN/);
});

import { blame, fileLog } from '../src/git.ts';

test('blame attributes lines to authors; uncommitted lines say so', async () => {
  const d = repo();
  const g = (env: Record<string, string>, ...a: string[]) => execFileSync('git', a, { cwd: d, env: { ...process.env, ...env } });
  writeFileSync(join(d, 'b.txt'), 'first\n');
  g({}, 'add', 'b.txt');
  g({ GIT_AUTHOR_NAME: 'Asha', GIT_AUTHOR_EMAIL: 'a@a' }, 'commit', '-qm', 'add b');
  writeFileSync(join(d, 'b.txt'), 'first\nsecond\n');
  g({}, 'add', 'b.txt');
  g({ GIT_AUTHOR_NAME: 'Ravi', GIT_AUTHOR_EMAIL: 'r@r' }, 'commit', '-qm', 'more b');
  writeFileSync(join(d, 'b.txt'), 'first\nsecond\nthird\n');
  const lines = await blame(d, 'b.txt');
  assert.deepEqual(lines.map((l) => [l.line, l.author]), [[1, 'Asha'], [2, 'Ravi'], [3, 'Not committed yet']]);
  assert.equal(lines[0].summary, 'add b');
  assert.match(lines[0].sha, /^[0-9a-f]{7}$/);
});

test('fileLog lists commits newest first and follows renames', async () => {
  const d = repo();
  const g = (...a: string[]) => execFileSync('git', a, { cwd: d });
  writeFileSync(join(d, 'old.txt'), 'x\n'.repeat(20));
  g('add', 'old.txt'); g('commit', '-qm', 'create');
  g('mv', 'old.txt', 'new.txt'); g('commit', '-qm', 'rename');
  writeFileSync(join(d, 'new.txt'), 'x\n'.repeat(20) + 'y\n');
  g('commit', '-qam', 'edit');
  const log = await fileLog(d, 'new.txt');
  assert.deepEqual(log.map((c) => c.subject), ['edit', 'rename', 'create']);
  assert.ok(log[0].time > 0);
});

test('splitHunks keeps \\r in the hash (the phone pins the same value in WordDiffTest)', () => {
  const h = splitHunks('diff --git a/x b/x\r\n--- a/x\r\n+++ b/x\r\n@@ -1,3 +1,3 @@ f\r\n a\r\n-b\r\n+B\r\n c\r\n')[0];
  assert.equal(h.hash, 'f7a08614b70cf0d6a4baba03256e1e2ce3e27311');
});

function subRepo(): { d: string; sub: string } {
  const d = repo();
  const sub = join(d, 'pkg');
  execFileSync('mkdir', ['-p', sub]);
  writeFileSync(join(sub, 'f.txt'), 'one\ntwo\n');
  execFileSync('git', ['add', '.'], { cwd: d });
  execFileSync('git', ['commit', '-qm', 'pkg'], { cwd: d });
  writeFileSync(join(sub, 'f.txt'), 'one\nTWO\n');
  writeFileSync(join(d, 'a.txt'), 'outside the session folder\n');
  return { d, sub };
}

test('changes in a subfolder session are relative to that folder and only cover it', async () => {
  const { sub } = subRepo();
  const cs = await changes(sub, new Set(['f.txt']), new Set());
  assert.deepEqual(cs.map((c) => [c.path, c.added, c.removed, c.fromSession]), [['f.txt', 1, 1, true]]);
  assert.match((await diff(sub, cs[0].path)).diff, /\+TWO/);
});

test('reverting the only hunk of a new file in a subfolder session removes the file', async () => {
  const { sub } = subRepo();
  writeFileSync(join(sub, 'u.txt'), 'new\n');
  const [h] = splitHunks((await diff(sub, 'u.txt')).diff);
  await revertHunk(sub, 'u.txt', 0, h.hash);
  assert.equal(existsSync(join(sub, 'u.txt')), false);
});

test('reverting a hunk in a subfolder session changes the file', async () => {
  const { sub } = subRepo();
  const [h] = splitHunks((await diff(sub, 'f.txt')).diff);
  await revertHunk(sub, 'f.txt', 0, h.hash);
  assert.equal((await import('node:fs')).readFileSync(join(sub, 'f.txt'), 'utf8'), 'one\ntwo\n');
});
