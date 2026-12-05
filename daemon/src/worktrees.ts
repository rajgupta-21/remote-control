// Sessions in their own git worktree: created next to the repo, finished by keeping, merging or deleting.
import { existsSync, readFileSync, realpathSync, writeFileSync } from 'node:fs';
import { rcHome } from './config.ts';
import { basename, dirname, join, relative } from 'node:path';
import { BadRequest, ConflictError } from './errors.ts';
import { git } from './git.ts';

export type WorktreeInfo = { path: string; cwd: string; branch: string; base: string; repo: string };
export type WorktreeAction = 'keep' | 'merge' | 'delete';

export function slugify(seed: string): string {
  return seed.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 40).replace(/-+$/, '') || 'session';
}

export async function createWorktree(cwd: string, seed: string): Promise<WorktreeInfo> {
  let repo: string;
  try { repo = realpathSync((await git(cwd, ['rev-parse', '--show-toplevel'])).trim()); } catch { throw new BadRequest('this folder is not a git repository'); }
  const base = (await git(repo, ['symbolic-ref', '-q', '--short', 'HEAD'], [0, 1])).trim();
  if (!base) throw new BadRequest('the repository is not on a branch — switch to one first');
  const sub = relative(repo, realpathSync(cwd));
  const root = join(dirname(repo), '.rc-worktrees');
  const slug = slugify(seed);
  for (let n = 1; n < 100; n++) {
    const s = n === 1 ? slug : `${slug}-${n}`;
    const path = join(root, `${basename(repo)}-${s}`);
    const branch = `rc/${s}`;
    const taken = existsSync(path) || (await git(repo, ['rev-parse', '-q', '--verify', `refs/heads/${branch}`], [0, 1])).trim() !== '';
    if (taken) continue;
    await git(repo, ['worktree', 'add', '-q', '-b', branch, path, base]);
    return { path, cwd: sub ? join(path, sub) : path, branch, base, repo };
  }
  throw new ConflictError('too many worktrees with this name');
}

export async function removeWorktree(w: WorktreeInfo, force: boolean): Promise<void> {
  await git(w.repo, ['worktree', 'remove', ...(force ? ['--force'] : []), w.path]);
  await git(w.repo, ['branch', force ? '-D' : '-d', w.branch]);
}

export async function finishWorktree(w: WorktreeInfo, action: WorktreeAction): Promise<void> {
  if (action === 'keep') return;
  if (action === 'delete') return removeWorktree(w, true);
  if ((await git(w.path, ['status', '--porcelain'])).trim()) throw new ConflictError('the worktree has uncommitted changes — commit them first (Git tab)');
  if ((await git(w.repo, ['status', '--porcelain', '--untracked-files=no'])).trim()) throw new ConflictError(`the main checkout has uncommitted changes — commit or stash them before merging into ${w.base}`);
  const cur = (await git(w.repo, ['symbolic-ref', '-q', '--short', 'HEAD'], [0, 1])).trim();
  if (cur !== w.base) throw new ConflictError(`the main checkout is on ${cur || 'a detached HEAD'}, not ${w.base} — switch back first`);
  try {
    await git(w.repo, ['merge', '--no-ff', '--no-edit', w.branch]);
  } catch {
    await git(w.repo, ['merge', '--abort'], [0, 128]).catch(() => {});
    throw new ConflictError(`merging ${w.branch} into ${w.base} conflicts — nothing was changed`);
  }
  // the caller removes the worktree once the agent using it has stopped
}

// Worktrees outlive sessions (Keep, daemon restarts): remember them so the phone can finish them later.
export type KeptWorktree = WorktreeInfo & { title: string };
const registryFile = () => join(rcHome(), 'worktrees.json');
function readRegistry(): KeptWorktree[] {
  try { return JSON.parse(readFileSync(registryFile(), 'utf8')); } catch { return []; }
}
export function rememberWorktree(w: WorktreeInfo, title: string): void {
  writeFileSync(registryFile(), JSON.stringify([...readRegistry().filter((x) => x.path !== w.path), { ...w, title }], null, 2));
}
export function forgetWorktree(path: string): void {
  writeFileSync(registryFile(), JSON.stringify(readRegistry().filter((x) => x.path !== path), null, 2));
}
/** Remembered worktrees whose folder still exists. */
export function listWorktrees(): KeptWorktree[] {
  return readRegistry().filter((w) => existsSync(w.path));
}
