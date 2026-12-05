import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, writeFileSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { repoStatus, stage, unstage, commitStaged, push, pull, fetch, stashes, stash, branches, createBranch, switchBranch } from '../src/gitrepo.ts';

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

function otherClone(bare: string): string {
  const c = mkdtempSync(join(tmpdir(), 'rc-clone-'));
  execFileSync('git', ['clone', '-q', bare, c]);
  sh(c, 'config', 'user.email', 'o@o'); sh(c, 'config', 'user.name', 'o');
  return c;
}

test('push sets the upstream the first time', async () => {
  const { d } = withRemote();
  sh(d, 'switch', '-q', '-c', 'feat');
  writeFileSync(join(d, 'f.txt'), 'f\n'); sh(d, 'add', '.'); sh(d, 'commit', '-qm', 'f');
  assert.deepEqual(await push(d), { branch: 'feat', setUpstream: true });
  assert.equal((await repoStatus(d)).upstream, 'origin/feat');
  writeFileSync(join(d, 'f.txt'), 'g\n'); sh(d, 'commit', '-qam', 'g');
  assert.deepEqual(await push(d), { branch: 'feat', setUpstream: false });
});

test('pull fast-forwards and fetch updates behind', async () => {
  const { d, bare } = withRemote();
  const c = otherClone(bare);
  writeFileSync(join(c, 'b.txt'), 'b\n'); sh(c, 'add', '.'); sh(c, 'commit', '-qm', 'b'); sh(c, 'push', '-q');
  await fetch(d);
  assert.equal((await repoStatus(d)).behind, 1);
  assert.deepEqual(await pull(d), { updated: true });
  assert.equal(readFileSync(join(d, 'b.txt'), 'utf8'), 'b\n');
  assert.deepEqual(await pull(d), { updated: false });
});

test('pull refuses when both sides moved and leaves the tree alone', async () => {
  const { d, bare } = withRemote();
  const c = otherClone(bare);
  writeFileSync(join(c, 'a.txt'), 'theirs\n'); sh(c, 'commit', '-qam', 'theirs'); sh(c, 'push', '-q');
  writeFileSync(join(d, 'a.txt'), 'mine\n'); sh(d, 'commit', '-qam', 'mine');
  await assert.rejects(pull(d), (e: any) => e.name === 'ConflictError' && /both moved/.test(e.message));
  assert.equal(readFileSync(join(d, 'a.txt'), 'utf8'), 'mine\n');
});

test('an unreachable ssh remote fails fast with a readable error', async () => {
  const { d } = withRemote();
  sh(d, 'remote', 'set-url', 'origin', 'ssh://git@127.0.0.1:1/x.git');
  const t0 = Date.now();
  await assert.rejects(fetch(d), (e: any) => e instanceof Error && e.message.length > 0);
  assert.ok(Date.now() - t0 < 15_000);
});

test('push without a remote is refused', async () => {
  const d = fresh();
  writeFileSync(join(d, 'x'), 'x'); sh(d, 'add', '.'); sh(d, 'commit', '-qm', 'x');
  await assert.rejects(push(d), /no remote/);
});

test('stash push (with untracked), list, pop and drop', async () => {
  const { d } = withRemote();
  writeFileSync(join(d, 'a.txt'), 'changed\n'); writeFileSync(join(d, 'u.txt'), 'u\n');
  await stash(d, 'push', undefined, 'wip one');
  assert.equal((await repoStatus(d)).files.length, 0);
  const l = await stashes(d);
  assert.equal(l.length, 1); assert.equal(l[0].ref, 'stash@{0}'); assert.match(l[0].message, /wip one/);
  await stash(d, 'pop', 'stash@{0}');
  assert.equal(readFileSync(join(d, 'u.txt'), 'utf8'), 'u\n');
  await stash(d, 'push'); await stash(d, 'drop', 'stash@{0}');
  assert.equal((await stashes(d)).length, 0);
  await assert.rejects(stash(d, 'drop', 'HEAD'), /BadRequest|stash/);
});

test('branches: create, list, switch, invalid names', async () => {
  const { d } = withRemote();
  await createBranch(d, 'feat/x');
  assert.equal((await repoStatus(d)).branch, 'feat/x');
  const b = await branches(d);
  assert.equal(b.current, 'feat/x');
  assert.ok(b.branches.some((x) => x.name === 'main' && !x.remote));
  assert.ok(b.branches.some((x) => x.name === 'origin/main' && x.remote));
  await switchBranch(d, 'main');
  assert.equal((await repoStatus(d)).branch, 'main');
  for (const bad of ['-x', 'a..b', 'has space']) await assert.rejects(createBranch(d, bad), (e: any) => e.name === 'BadRequest');
});

test('switching to a remote branch creates a local tracking branch', async () => {
  const { d, bare } = withRemote();
  const c = otherClone(bare);
  sh(c, 'switch', '-q', '-c', 'theirs'); sh(c, 'push', '-q', '-u', 'origin', 'theirs');
  await fetch(d);
  await switchBranch(d, 'origin/theirs');
  const s = await repoStatus(d);
  assert.equal(s.branch, 'theirs'); assert.equal(s.upstream, 'origin/theirs');
});

test('a switch that would overwrite local changes is refused and keeps them', async () => {
  const { d } = withRemote();
  await createBranch(d, 'other');
  writeFileSync(join(d, 'a.txt'), 'other side\n'); sh(d, 'commit', '-qam', 'other');
  await switchBranch(d, 'main');
  writeFileSync(join(d, 'a.txt'), 'my edit\n');
  await assert.rejects(switchBranch(d, 'other'), (e: any) => e.name === 'ConflictError');
  assert.equal(readFileSync(join(d, 'a.txt'), 'utf8'), 'my edit\n');
});
