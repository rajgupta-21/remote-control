// Whole-repository git operations for the Git tab (status, staging, commit, remotes, stash, branches, history).
import { execFile } from 'node:child_process';
import { existsSync } from 'node:fs';
import { isAbsolute, join } from 'node:path';
import { BadRequest, ConflictError, RcError } from './errors.ts';
import { git, GIT_ENV } from './git.ts';
import { DIFF_CAP, GIT_LOG_PAGE, GIT_NET_TIMEOUT_MS } from './constants/index.ts';

export type RepoFile = { path: string; status: 'M' | 'A' | 'D' | 'R' | '?' | 'U'; staged: boolean; added: number; removed: number };
export type RepoStatus = {
  branch?: string; detached: boolean; upstream?: string; ahead: number; behind: number;
  hasRemote: boolean; hasCommits: boolean; files: RepoFile[];
};

function code(c: string): RepoFile['status'] {
  return c === 'A' ? 'A' : c === 'D' ? 'D' : c === 'R' || c === 'C' ? 'R' : 'M';
}

async function numstat(cwd: string, args: string[]): Promise<Map<string, [number, number]>> {
  const m = new Map<string, [number, number]>();
  for (const line of (await git(cwd, ['diff', ...args, '--numstat', '--relative'])).split('\n')) {
    const [a, r, ...rest] = line.split('\t');
    if (rest.length) m.set(rest.join('\t'), [Number(a) || 0, Number(r) || 0]);
  }
  return m;
}

async function untrackedLines(cwd: string, path: string): Promise<number> {
  const out = await git(cwd, ['diff', '--no-index', '--numstat', '--', '/dev/null', path], [0, 1]);
  return Number(out.split('\t')[0]) || 0;
}

const UNTRACKED_COUNT_CAP = 200;

export async function repoStatus(cwd: string): Promise<RepoStatus> {
  const [prefix, out, remotes] = await Promise.all([
    git(cwd, ['rev-parse', '--show-prefix']).then((p) => p.trim()),
    git(cwd, ['status', '--porcelain=v2', '--branch', '-z', '-uall', '--', '.']),
    git(cwd, ['remote']),
  ]);
  const st: RepoStatus = { detached: false, ahead: 0, behind: 0, hasRemote: remotes.trim() !== '', hasCommits: true, files: [] };
  const rel = (p: string) => (p.startsWith(prefix) ? p.slice(prefix.length) : p);
  const parts = out.split('\0');
  const raw: { path: string; x: string; y: string }[] = [];
  for (let i = 0; i < parts.length; i++) {
    const p = parts[i];
    if (!p) continue;
    if (p.startsWith('# branch.oid ')) st.hasCommits = p.slice(13) !== '(initial)';
    else if (p.startsWith('# branch.head ')) { const h = p.slice(14); if (h === '(detached)') st.detached = true; else st.branch = h; }
    else if (p.startsWith('# branch.upstream ')) st.upstream = p.slice(18);
    else if (p.startsWith('# branch.ab ')) { const [a, b] = p.slice(12).split(' '); st.ahead = Math.abs(Number(a)); st.behind = Math.abs(Number(b)); }
    else if (p.startsWith('? ')) raw.push({ path: rel(p.slice(2)), x: '?', y: '?' });
    else if (p.startsWith('1 ')) { const f = p.split(' '); raw.push({ path: rel(f.slice(8).join(' ')), x: f[1][0], y: f[1][1] }); }
    else if (p.startsWith('u ')) { const f = p.split(' '); raw.push({ path: rel(f.slice(10).join(' ')), x: 'U', y: '.' }); }
    else if (p.startsWith('2 ')) { const f = p.split(' '); raw.push({ path: rel(f.slice(9).join(' ')), x: f[1][0], y: f[1][1] }); i++; }
  }
  const [staged, work] = await Promise.all([numstat(cwd, ['--cached']), numstat(cwd, [])]);
  for (const r of raw) {
    if (r.x === '?') { st.files.push({ path: r.path, status: '?', staged: false, added: 0, removed: 0 }); continue; }
    if (r.x === 'U') { const [a, d] = work.get(r.path) ?? [0, 0]; st.files.push({ path: r.path, status: 'U', staged: false, added: a, removed: d }); continue; }
    if (r.x !== '.') { const [a, d] = staged.get(r.path) ?? [0, 0]; st.files.push({ path: r.path, status: code(r.x), staged: true, added: a, removed: d }); }
    if (r.y !== '.') { const [a, d] = work.get(r.path) ?? [0, 0]; st.files.push({ path: r.path, status: code(r.y), staged: false, added: a, removed: d }); }
  }
  // Counting lines costs one git spawn per untracked file: count the first few, in small parallel batches.
  const untracked = st.files.filter((f) => f.status === '?').slice(0, UNTRACKED_COUNT_CAP);
  for (let i = 0; i < untracked.length; i += 16) {
    await Promise.all(untracked.slice(i, i + 16).map(async (f) => { f.added = await untrackedLines(cwd, f.path); }));
  }
  return st;
}

async function hasHead(cwd: string): Promise<boolean> {
  return (await git(cwd, ['rev-parse', '--verify', '-q', 'HEAD'], [0, 1])).trim() !== '';
}

export async function stage(cwd: string, paths: string[]): Promise<void> {
  await git(cwd, ['add', '-A', '--', ...(paths.length ? paths : ['.'])]);
}

export async function unstage(cwd: string, paths: string[]): Promise<void> {
  const ps = paths.length ? paths : ['.'];
  if (await hasHead(cwd)) await git(cwd, ['restore', '--staged', '--', ...ps]);
  else await git(cwd, ['rm', '-q', '-r', '--cached', '--', ...ps]);
}

export async function commitStaged(cwd: string, message: string, amend: boolean): Promise<string> {
  const msg = message.trim();
  if (!msg) throw new BadRequest('write a commit message first');
  const nothing = (await git(cwd, ['diff', '--cached', '--quiet'], [0, 1]).then(() => true, () => false)) &&
    (await git(cwd, ['diff', '--cached', '--name-only'])).trim() === '';
  if (nothing && !amend) throw new BadRequest('nothing is staged');
  await git(cwd, ['commit', '-q', ...(amend ? ['--amend'] : []), '-m', msg]);
  return (await git(cwd, ['rev-parse', '--short', 'HEAD'])).trim();
}

/** git against a remote: time-boxed, no prompts, readable failures. */
export function gitNet(cwd: string, args: string[], timeout = GIT_NET_TIMEOUT_MS): Promise<string> {
  return new Promise((resolve, reject) => {
    execFile('git', args, { cwd, env: GIT_ENV, timeout, maxBuffer: 16 * 1024 * 1024 }, (err, stdout, stderr) => {
      if (!err) return resolve(String(stdout) + String(stderr));
      if ((err as any).killed) return reject(new Error(`the remote didn't answer within ${Math.round(timeout / 1000)} s`));
      const lines = String(stderr).split('\n').map((l) => l.replace(/^(fatal|error): /, '').trim()).filter(Boolean);
      reject(new Error(lines.slice(0, 3).join(' — ') || err.message));
    });
  });
}

async function requireRemote(cwd: string): Promise<string> {
  const remotes = (await git(cwd, ['remote'])).split('\n').filter(Boolean);
  if (!remotes.length) throw new BadRequest('this repository has no remote');
  return remotes.includes('origin') ? 'origin' : remotes[0];
}

export async function push(cwd: string): Promise<{ branch: string; setUpstream: boolean }> {
  const remote = await requireRemote(cwd);
  const st = await repoStatus(cwd);
  if (st.detached || !st.branch) throw new BadRequest('not on a branch');
  const setUpstream = !st.upstream;
  await gitNet(cwd, ['push', ...(setUpstream ? ['-u', remote, st.branch] : [])]);
  return { branch: st.branch, setUpstream };
}

export async function pull(cwd: string): Promise<{ updated: boolean }> {
  await requireRemote(cwd);
  const before = (await git(cwd, ['rev-parse', 'HEAD'])).trim();
  try {
    await gitNet(cwd, ['pull', '--ff-only', '--no-rebase']);
  } catch (e: any) {
    if (/fast-forward|diverg/i.test(e.message)) throw new ConflictError('your branch and the remote have both moved — merge on the computer or ask the agent');
    throw e;
  }
  return { updated: (await git(cwd, ['rev-parse', 'HEAD'])).trim() !== before };
}

export async function fetch(cwd: string): Promise<void> {
  await requireRemote(cwd);
  await gitNet(cwd, ['fetch', '--prune']);
}

// ---- stash ----
const STASH_REF = /^stash@\{\d+\}$/;

export async function stashes(cwd: string): Promise<{ ref: string; message: string; time: number }[]> {
  const out = await git(cwd, ['stash', 'list', '--format=%gd%x00%s%x00%ct']);
  return out.split('\n').filter(Boolean).map((l) => { const [ref, message, t] = l.split('\0'); return { ref, message, time: Number(t) }; });
}

export async function stash(cwd: string, action: 'push' | 'pop' | 'drop', ref?: string, message?: string): Promise<void> {
  if (action === 'push') {
    await git(cwd, ['stash', 'push', '-u', ...(message?.trim() ? ['-m', message.trim()] : [])]);
    return;
  }
  const r = ref ?? 'stash@{0}';
  if (!STASH_REF.test(r)) throw new BadRequest('not a stash entry');
  try {
    await git(cwd, ['stash', action, r]);
  } catch (e: any) {
    if (action === 'pop') {
      const unmerged = (await git(cwd, ['diff', '--name-only', '--diff-filter=U'])).trim();
      if (unmerged) await git(cwd, ['reset', '-q', '--merge']).catch(() => {});
      throw new ConflictError(unmerged ? 'the stash conflicts with your changes — it was kept and nothing was changed' : firstLine(e.message) || "the stash doesn't apply cleanly — it was kept");
    }
    throw e;
  }
}

// ---- branches ----
function firstLine(s: string): string {
  return s.split('\n').map((l) => l.replace(/^(fatal|error): /, '').trim()).find(Boolean) ?? '';
}

async function checkBranchName(cwd: string, name: string): Promise<void> {
  if (!name || name.startsWith('-')) throw new BadRequest('that is not a valid branch name');
  try { await git(cwd, ['check-ref-format', '--branch', name]); } catch { throw new BadRequest('that is not a valid branch name'); }
}

export type BranchInfo = { name: string; remote: boolean; upstream?: string; ahead: number; behind: number; time: number };

export async function branches(cwd: string): Promise<{ current?: string; branches: BranchInfo[] }> {
  const [cur, out] = await Promise.all([
    git(cwd, ['symbolic-ref', '-q', '--short', 'HEAD'], [0, 1]).then((s) => s.trim() || undefined),
    git(cwd, ['for-each-ref', '--format=%(refname)%00%(refname:short)%00%(upstream:short)%00%(upstream:track)%00%(committerdate:unix)', 'refs/heads', 'refs/remotes']),
  ]);
  const list: BranchInfo[] = [];
  for (const l of out.split('\n').filter(Boolean)) {
    const [full, name, up, track, t] = l.split('\0');
    if (full.endsWith('/HEAD')) continue;
    list.push({
      name, remote: full.startsWith('refs/remotes/'), upstream: up || undefined,
      ahead: Number(track.match(/ahead (\d+)/)?.[1] ?? 0), behind: Number(track.match(/behind (\d+)/)?.[1] ?? 0), time: Number(t),
    });
  }
  list.sort((a, b) => Number(a.remote) - Number(b.remote) || Number(b.name === cur) - Number(a.name === cur) || b.time - a.time);
  return { current: cur, branches: list };
}

async function guardedSwitch(cwd: string, args: string[]): Promise<void> {
  try {
    await git(cwd, ['switch', '-q', ...args]);
  } catch (e: any) {
    if (/overwritten|conflict|uncommitted|local changes/i.test(e.message)) throw new ConflictError(firstLine(e.message));
    throw e;
  }
}

export async function createBranch(cwd: string, name: string, from?: string): Promise<void> {
  await checkBranchName(cwd, name);
  if (from !== undefined && (from.startsWith('-') || !from)) throw new BadRequest('not a valid starting point');
  await guardedSwitch(cwd, ['-c', name, ...(from ? [from] : [])]);
}

export async function switchBranch(cwd: string, name: string): Promise<void> {
  if (!name || name.startsWith('-')) throw new BadRequest('that is not a valid branch name');
  const { branches: all } = await branches(cwd);
  const b = all.find((x) => x.name === name);
  if (!b) throw new BadRequest('no such branch');
  if (!b.remote) return guardedSwitch(cwd, [name]);
  const local = name.slice(name.indexOf('/') + 1);
  if (all.some((x) => !x.remote && x.name === local)) return guardedSwitch(cwd, [local]);
  await guardedSwitch(cwd, ['--track', '-c', local, name]);
}

// ---- history ----
export type LogCommit = { sha: string; parents: string[]; author: string; time: number; subject: string; refs: string[] };
const FMT = '%H%x00%P%x00%an%x00%ct%x00%s%x00%D';
const EMPTY_TREE = '4b825dc642cb6eb9a060e54bf8d69288fbee4904';

function checkSha(sha: string): void {
  if (!/^[0-9a-f]{4,40}$/.test(sha)) throw new BadRequest('not a commit id');
}

function parseCommit(l: string): LogCommit {
  const [sha, p, author, t, subject, d] = l.split('\0');
  return { sha, parents: p ? p.split(' ') : [], author, time: Number(t), subject, refs: d ? d.split(', ').filter(Boolean) : [] };
}

export async function log(cwd: string, cursor?: string): Promise<{ commits: LogCommit[]; next?: string }> {
  if (!(await hasHead(cwd))) return { commits: [] };
  const skip = Math.max(0, Number(cursor) || 0);
  const out = await git(cwd, ['log', '--topo-order', `--format=${FMT}`, '-n', String(GIT_LOG_PAGE + 1), `--skip=${skip}`, 'HEAD', '--branches', '--remotes']);
  const all = out.split('\n').filter(Boolean).map(parseCommit);
  const commits = all.slice(0, GIT_LOG_PAGE);
  return all.length > GIT_LOG_PAGE ? { commits, next: String(skip + GIT_LOG_PAGE) } : { commits };
}

export async function show(cwd: string, sha: string) {
  checkSha(sha);
  const head = (await git(cwd, ['log', '-1', `--format=${FMT}%x00%b`, sha, '--'])).replace(/\n$/, '');
  const i = head.split('\0', 6).join('\0').length;
  const commit = { ...parseCommit(head.slice(0, i)), body: head.slice(i + 1).trim() };
  const base = commit.parents[0] ?? EMPTY_TREE;
  const [num, names, patch] = await Promise.all([
    git(cwd, ['diff', '--numstat', base, sha]),
    git(cwd, ['diff', '--name-status', base, sha]),
    git(cwd, ['diff', base, sha]),
  ]);
  const st = new Map(names.split('\n').filter(Boolean).map((l) => { const [c, ...p] = l.split('\t'); return [p.at(-1)!, c[0]] as const; }));
  const files = num.split('\n').filter(Boolean).map((l) => {
    const [a, r, ...p] = l.split('\t');
    const path = p.join('\t');
    const c = st.get(path) ?? 'M';
    return { path, status: (c === 'A' ? 'A' : c === 'D' ? 'D' : c === 'R' ? 'R' : 'M') as RepoFile['status'], added: Number(a) || 0, removed: Number(r) || 0 };
  });
  const truncated = Buffer.byteLength(patch) > DIFF_CAP;
  return { commit, files, diff: truncated ? Buffer.from(patch).subarray(0, DIFF_CAP).toString('utf8').replace(/�+$/, '') : patch, truncated };
}

async function inProgress(cwd: string): Promise<boolean> {
  for (const ref of ['CHERRY_PICK_HEAD', 'REVERT_HEAD', 'MERGE_HEAD']) {
    if ((await git(cwd, ['rev-parse', '-q', '--verify', ref], [0, 1]).catch(() => '')).trim()) return true;
  }
  const seq = (await git(cwd, ['rev-parse', '--git-path', 'sequencer'])).trim();
  return existsSync(isAbsolute(seq) ? seq : join(cwd, seq));
}

async function applyCommit(cwd: string, op: 'revert' | 'cherry-pick', sha: string): Promise<string> {
  checkSha(sha);
  if (await inProgress(cwd)) throw new ConflictError('a merge, revert or cherry-pick is already in progress on the computer — finish or abort it there first');
  const parents = (await git(cwd, ['log', '-1', '--format=%P', sha, '--'])).trim().split(' ').filter(Boolean);
  try {
    await git(cwd, [op, '--no-edit', ...(parents.length > 1 ? ['-m', '1'] : []), sha]);
  } catch {
    await git(cwd, [op, '--abort'], [0, 128]).catch(() => {});
    throw new ConflictError("that commit doesn't apply cleanly here — nothing was changed");
  }
  return (await git(cwd, ['rev-parse', '--short', 'HEAD'])).trim();
}
export const revertCommit = (cwd: string, sha: string) => applyCommit(cwd, 'revert', sha);
export const cherryPick = (cwd: string, sha: string) => applyCommit(cwd, 'cherry-pick', sha);

// ---- pull requests ----
export function compareUrl(remote: string, branch: string): string | undefined {
  const m = remote.trim().match(/github\.com[:/]([^/]+)\/(.+?)(?:\.git)?\/?$/);
  return m ? `https://github.com/${m[1]}/${m[2]}/compare/${branch}?expand=1` : undefined;
}

function run(cmd: string, args: string[], cwd: string, timeout = GIT_NET_TIMEOUT_MS): Promise<{ ok: boolean; out: string; err: string }> {
  return new Promise((resolve) => {
    execFile(cmd, args, { cwd, env: GIT_ENV, timeout }, (err, stdout, stderr) => resolve({ ok: !err, out: String(stdout ?? ''), err: String(stderr ?? '') }));
  });
}

export async function createPr(cwd: string, o: { title?: string; body?: string }, ghBin = 'gh'): Promise<{ url: string }> {
  const st = await repoStatus(cwd);
  if (!st.branch) throw new BadRequest('not on a branch');
  const remote = (await git(cwd, ['remote', 'get-url', 'origin'], [0, 2]).catch(() => '')).trim();
  const url = compareUrl(remote, st.branch);
  if (!(await run(ghBin, ['auth', 'status'], cwd, 15_000)).ok) {
    throw new RcError('unsupported', "GitHub CLI isn't set up on the computer", url ? { compareUrl: url } : {});
  }
  if (!st.upstream || st.ahead > 0) await push(cwd);
  const args = ['pr', 'create', '--head', st.branch, ...(o.title ? ['--title', o.title, '--body', o.body ?? ''] : ['--fill'])];
  const r = await run(ghBin, args, cwd);
  if (!r.ok) throw new Error(firstLine(r.err) || 'gh could not create the pull request');
  return { url: r.out.trim().split('\n').at(-1) ?? '' };
}

// ---- commit message suggestion ----
const SUGGEST_DIFF_CAP = 32 * 1024;
export const SUGGEST_PROMPT = 'Write a git commit message for this staged diff: a conventional subject ≤ 72 characters, a blank line, then 1–3 short lines of body. Reply with the message only.';

export async function suggestMessage(cwd: string, oneShot: (prompt: string) => Promise<string>): Promise<string> {
  const diff = await git(cwd, ['diff', '--cached']);
  if (!diff.trim()) throw new BadRequest('stage something first');
  const reply = await oneShot(`${SUGGEST_PROMPT}\n\n${diff.slice(0, SUGGEST_DIFF_CAP)}`);
  return reply.replace(/\x1b\[[0-9;?]*[A-Za-z]/g, '').replace(/```[a-z]*\n?/g, '').trim();
}
