import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, writeFileSync, readFileSync, realpathSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { createWorktree, finishWorktree } from '../src/worktrees.ts';

const sh = (cwd: string, ...a: string[]) => String(execFileSync('git', a, { cwd, stdio: ['ignore', 'pipe', 'pipe'] })).trim();
function repo(): string {
  const parent = realpathSync(mkdtempSync(join(tmpdir(), 'rc-wt-')));
  const d = join(parent, 'shop');
  mkdirSync(join(d, 'web'), { recursive: true });
  sh(d, 'init', '-q', '-b', 'main'); sh(d, 'config', 'user.email', 't@t'); sh(d, 'config', 'user.name', 't');
  writeFileSync(join(d, 'a.txt'), 'one\n'); writeFileSync(join(d, 'web', 'w.txt'), 'w\n');
  sh(d, 'add', '.'); sh(d, 'commit', '-qm', 'init');
  return d;
}

test('creates a worktree next to the repo on a new rc/ branch, keeping the subfolder', async () => {
  const d = repo();
  const wt = await createWorktree(join(d, 'web'), 'Fix the Checkout total!');
  assert.equal(wt.path, join(dirname(d), '.rc-worktrees', 'shop-fix-the-checkout-total'));
  assert.equal(wt.cwd, join(wt.path, 'web'));
  assert.equal(wt.branch, 'rc/fix-the-checkout-total'); assert.equal(wt.base, 'main'); assert.equal(wt.repo, d);
  assert.equal(sh(wt.path, 'branch', '--show-current'), 'rc/fix-the-checkout-total');
});

test('the same prompt twice gets distinct worktrees', async () => {
  const d = repo();
  const a = await createWorktree(d, 'same task');
  const b = await createWorktree(d, 'same task');
  assert.notEqual(a.path, b.path); assert.equal(b.branch, 'rc/same-task-2');
});

test('merge brings the work into the base and leaves removal to the caller', async () => {
  const d = repo();
  const wt = await createWorktree(d, 'feature');
  writeFileSync(join(wt.path, 'a.txt'), 'changed\n'); sh(wt.path, 'commit', '-qam', 'work');
  await finishWorktree(wt, 'merge');
  assert.equal(readFileSync(join(d, 'a.txt'), 'utf8'), 'changed\n');
  assert.equal(existsSync(wt.path), true); // the agent may still be using it; the server removes it after ending
});

test('merge is refused when the main checkout is dirty or the merge conflicts, and nothing changes', async () => {
  const d = repo();
  const wt = await createWorktree(d, 'clash');
  writeFileSync(join(wt.path, 'a.txt'), 'theirs\n'); sh(wt.path, 'commit', '-qam', 'theirs');
  writeFileSync(join(d, 'a.txt'), 'dirty\n');
  await assert.rejects(finishWorktree(wt, 'merge'), (e: any) => e.name === 'ConflictError' && /uncommitted/.test(e.message));
  sh(d, 'commit', '-qam', 'mine');
  const head = sh(d, 'rev-parse', 'HEAD');
  await assert.rejects(finishWorktree(wt, 'merge'), (e: any) => e.name === 'ConflictError' && /nothing was changed/.test(e.message));
  assert.equal(sh(d, 'rev-parse', 'HEAD'), head); assert.equal(sh(d, 'status', '--porcelain'), '');
  assert.equal(existsSync(wt.path), true);
});

test('delete removes the worktree and its branch; keep leaves both', async () => {
  const d = repo();
  const k = await createWorktree(d, 'keep me');
  await finishWorktree(k, 'keep');
  assert.equal(existsSync(k.path), true);
  const x = await createWorktree(d, 'throw away');
  writeFileSync(join(x.path, 'n.txt'), 'uncommitted\n');
  await finishWorktree(x, 'delete');
  assert.equal(existsSync(x.path), false); assert.equal(sh(d, 'branch', '--list', x.branch), '');
});

test('a folder that is not a git repo is refused', async () => {
  await assert.rejects(createWorktree(mkdtempSync(join(tmpdir(), 'rc-nogit-')), 'x'), (e: any) => e.name === 'BadRequest');
});
