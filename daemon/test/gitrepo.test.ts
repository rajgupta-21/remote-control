import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, writeFileSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { repoStatus, stage, unstage, commitStaged } from '../src/gitrepo.ts';

export const sh = (cwd: string, ...a: string[]) => String(execFileSync('git', a, { cwd, stdio: ['ignore', 'pipe', 'pipe'] }));
export function fresh(): string {
  const d = mkdtempSync(join(tmpdir(), 'rc-repo-'));
  sh(d, 'init', '-q', '-b', 'main');
  sh(d, 'config', 'user.email', 't@t'); sh(d, 'config', 'user.name', 't');
  return d;
}
export function withRemote(): { d: string; bare: string } {
  const bare = mkdtempSync(join(tmpdir(), 'rc-bare-'));
  sh(bare, 'init', '-q', '--bare', '-b', 'main');
  const d = fresh();
  writeFileSync(join(d, 'a.txt'), 'one\n');
  sh(d, 'add', '.'); sh(d, 'commit', '-qm', 'init');
  sh(d, 'remote', 'add', 'origin', bare);
  sh(d, 'push', '-q', '-u', 'origin', 'main');
  return { d, bare };
}

test('status lists staged and unstaged entries with counts and ahead/behind', async () => {
  const { d } = withRemote();
  writeFileSync(join(d, 'a.txt'), 'one\ntwo\n'); sh(d, 'commit', '-qam', 'two');
  writeFileSync(join(d, 'a.txt'), 'one\ntwo\nthree\n'); sh(d, 'add', 'a.txt');
  writeFileSync(join(d, 'a.txt'), 'ONE\ntwo\nthree\n');
  writeFileSync(join(d, 'n.txt'), 'x\n');
  const s = await repoStatus(d);
  assert.equal(s.branch, 'main'); assert.equal(s.upstream, 'origin/main');
  assert.equal(s.ahead, 1); assert.equal(s.behind, 0); assert.equal(s.hasRemote, true); assert.equal(s.hasCommits, true);
  const pick = (p: string, st: boolean) => s.files.find((f) => f.path === p && f.staged === st);
  assert.deepEqual(pick('a.txt', true), { path: 'a.txt', status: 'M', staged: true, added: 1, removed: 0 });
  assert.deepEqual(pick('a.txt', false), { path: 'a.txt', status: 'M', staged: false, added: 1, removed: 1 });
  assert.equal(pick('n.txt', false)?.status, '?');
});

test('fresh repo and detached HEAD do not throw', async () => {
  const d = fresh();
  writeFileSync(join(d, 'x.txt'), 'x\n');
  const s = await repoStatus(d);
  assert.equal(s.hasCommits, false); assert.equal(s.hasRemote, false); assert.equal(s.files[0].status, '?');
  sh(d, 'add', '.'); sh(d, 'commit', '-qm', 'c1'); sh(d, 'checkout', '-q', '--detach');
  assert.equal((await repoStatus(d)).detached, true);
});

test('stage and unstage single files and all', async () => {
  const d = fresh();
  writeFileSync(join(d, 'x.txt'), 'x\n'); writeFileSync(join(d, 'y.txt'), 'y\n');
  await stage(d, ['x.txt']);
  assert.deepEqual((await repoStatus(d)).files.filter((f) => f.staged).map((f) => f.path), ['x.txt']);
  await unstage(d, []); // fresh repo: no HEAD
  assert.equal((await repoStatus(d)).files.some((f) => f.staged), false);
  await stage(d, []);
  assert.equal((await repoStatus(d)).files.filter((f) => f.staged).length, 2);
  await commitStaged(d, 'c1', false);
  writeFileSync(join(d, 'x.txt'), 'x2\n'); await stage(d, []); await unstage(d, ['x.txt']);
  assert.equal((await repoStatus(d)).files.find((f) => f.path === 'x.txt')?.staged, false);
});

test('commit takes only staged files; amend rewrites; nothing staged is refused', async () => {
  const d = fresh();
  writeFileSync(join(d, 'x.txt'), 'x\n'); writeFileSync(join(d, 'y.txt'), 'y\n');
  await stage(d, ['x.txt']);
  const sha = await commitStaged(d, 'add x', false);
  assert.match(sha, /^[0-9a-f]{7,}$/);
  assert.equal(sh(d, 'ls-files').trim(), 'x.txt');
  await commitStaged(d, 'add x (amended)', true);
  assert.equal(sh(d, 'log', '-1', '--format=%s').trim(), 'add x (amended)');
  assert.equal(sh(d, 'rev-list', '--count', 'HEAD').trim(), '1');
  await assert.rejects(commitStaged(d, 'nothing', false), /nothing is staged/);
  void readFileSync;
});
