import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, writeFileSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { repoStatus, stage, unstage, commitStaged, push, pull, fetch, stashes, stash, branches, createBranch, switchBranch, log, show, revertCommit, cherryPick, compareUrl, createPr, suggestMessage } from '../src/gitrepo.ts';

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

test('log: parents for merges, ref labels, paging; fresh repo is empty', async () => {
  const { d } = withRemote();
  await createBranch(d, 'side');
  writeFileSync(join(d, 's.txt'), 's\n'); sh(d, 'add', '.'); sh(d, 'commit', '-qm', 'side work');
  await switchBranch(d, 'main');
  writeFileSync(join(d, 'm.txt'), 'm\n'); sh(d, 'add', '.'); sh(d, 'commit', '-qm', 'main work');
  sh(d, 'merge', '-q', '--no-edit', '--no-ff', 'side');
  const { commits, next } = await log(d);
  assert.equal(next, undefined);
  assert.equal(commits[0].parents.length, 2);
  assert.ok(commits[0].refs.some((r) => r.includes('main')));
  assert.ok(commits.some((c) => c.refs.includes('origin/main')));
  assert.match(commits[0].sha, /^[0-9a-f]{40}$/);
  for (let i = 0; i < 55; i++) sh(d, 'commit', '-q', '--allow-empty', '-m', `e${i}`);
  const p1 = await log(d);
  assert.equal(p1.commits.length, 50); assert.equal(p1.next, '50');
  const p2 = await log(d, p1.next);
  assert.ok(p2.commits.length > 0 && p2.commits[0].sha !== p1.commits[0].sha);
  assert.deepEqual(await log(fresh()), { commits: [] });
});

test('show returns the commit, its files and diff; bad shas are refused', async () => {
  const { d } = withRemote();
  writeFileSync(join(d, 'a.txt'), 'one\ntwo\n'); sh(d, 'commit', '-qam', 'subject line', '-m', 'body text');
  const sha = sh(d, 'rev-parse', 'HEAD').trim();
  const r = await show(d, sha);
  assert.equal(r.commit.subject, 'subject line'); assert.match(r.commit.body, /body text/);
  assert.deepEqual(r.files, [{ path: 'a.txt', status: 'M', added: 1, removed: 0 }]);
  assert.match(r.diff, /\+two/);
  const root = sh(d, 'rev-list', '--max-parents=0', 'HEAD').trim();
  assert.equal((await show(d, root)).files[0].status, 'A');
  await assert.rejects(show(d, '--all'), (e: any) => e.name === 'BadRequest');
});

test('revert makes a new commit; a conflicting cherry-pick is aborted', async () => {
  const { d } = withRemote();
  writeFileSync(join(d, 'a.txt'), 'two\n'); sh(d, 'commit', '-qam', 'two');
  const two = sh(d, 'rev-parse', 'HEAD').trim();
  await revertCommit(d, two);
  assert.equal(readFileSync(join(d, 'a.txt'), 'utf8'), 'one\n');
  await createBranch(d, 'x', 'HEAD~2');
  writeFileSync(join(d, 'a.txt'), 'x side\n'); sh(d, 'commit', '-qam', 'x');
  const head = sh(d, 'rev-parse', 'HEAD').trim();
  await assert.rejects(cherryPick(d, two), (e: any) => e.name === 'ConflictError' && /nothing was changed/.test(e.message));
  assert.equal(sh(d, 'rev-parse', 'HEAD').trim(), head);
  assert.equal(sh(d, 'status', '--porcelain').trim(), '');
});

test('compareUrl understands GitHub ssh and https remotes only', () => {
  assert.equal(compareUrl('git@github.com:o/r.git', 'feat/x'), 'https://github.com/o/r/compare/feat/x?expand=1');
  assert.equal(compareUrl('https://github.com/o/r', 'b'), 'https://github.com/o/r/compare/b?expand=1');
  assert.equal(compareUrl('https://gitlab.com/o/r.git', 'b'), undefined);
});

test('createPr without gh is unsupported and carries the compare url', async () => {
  const { d } = withRemote();
  sh(d, 'remote', 'set-url', '--push', 'origin', sh(d, 'remote', 'get-url', 'origin').trim());
  sh(d, 'config', 'remote.origin.url', 'git@github.com:o/r.git');
  await assert.rejects(createPr(d, {}, '/nonexistent/gh'), (e: any) => e.code === 'unsupported' && e.extra.compareUrl === 'https://github.com/o/r/compare/main?expand=1');
});

test('suggestMessage sends the staged diff and cleans the reply', async () => {
  const { d } = withRemote();
  await assert.rejects(suggestMessage(d, async () => 'x'), /stage/);
  writeFileSync(join(d, 'a.txt'), 'one\nTWO\n'); sh(d, 'add', '.');
  let seen = '';
  const msg = await suggestMessage(d, async (p) => { seen = p; return '\x1b[32m```\nfix: add two\n\nBody.\n```\x1b[0m\n'; });
  assert.match(seen, /\+TWO/);
  assert.equal(msg, 'fix: add two\n\nBody.');
});

test('fix: revert/cherry-pick refuses while another one is in progress and keeps its resolution', async () => {
  const { d } = withRemote();
  writeFileSync(join(d, 'a.txt'), 'two\n'); sh(d, 'commit', '-qam', 'two');
  const two = sh(d, 'rev-parse', 'HEAD').trim();
  await createBranch(d, 'x', 'HEAD~1');
  writeFileSync(join(d, 'a.txt'), 'x side\n'); sh(d, 'commit', '-qam', 'x');
  try { sh(d, 'cherry-pick', two); } catch { /* conflict expected */ }
  writeFileSync(join(d, 'a.txt'), 'resolved by hand\n');
  await assert.rejects(cherryPick(d, two), (e: any) => e.name === 'ConflictError' && /in progress/.test(e.message));
  assert.equal(readFileSync(join(d, 'a.txt'), 'utf8'), 'resolved by hand\n');
});

test('fix: a conflicting stash pop restores the tree, keeps the stash, and says why', async () => {
  const { d } = withRemote();
  writeFileSync(join(d, 'a.txt'), 'stashed\n'); await stash(d, 'push');
  writeFileSync(join(d, 'a.txt'), 'committed\n'); sh(d, 'commit', '-qam', 'c');
  await assert.rejects(stash(d, 'pop', 'stash@{0}'), (e: any) => e.name === 'ConflictError' && /conflicts/.test(e.message));
  assert.equal(readFileSync(join(d, 'a.txt'), 'utf8'), 'committed\n');
  assert.equal((await stashes(d)).length, 1);
});

test('fix: unmerged files show in status', async () => {
  const { d } = withRemote();
  await createBranch(d, 'x');
  writeFileSync(join(d, 'a.txt'), 'x\n'); sh(d, 'commit', '-qam', 'x');
  await switchBranch(d, 'main');
  writeFileSync(join(d, 'a.txt'), 'main\n'); sh(d, 'commit', '-qam', 'm');
  try { sh(d, 'merge', 'x'); } catch { /* conflict */ }
  const f = (await repoStatus(d)).files.find((x) => x.path === 'a.txt');
  assert.equal(f?.status, 'U');
});

test('fix: line counts for untracked files are capped so huge untracked trees stay fast', async () => {
  const d = fresh();
  for (let i = 0; i < 260; i++) writeFileSync(join(d, `f${i}.txt`), 'x\n');
  const s = await repoStatus(d);
  assert.equal(s.files.length, 260);
  assert.equal(s.files.filter((f) => f.added === 1).length, 200);
});
