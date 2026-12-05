// Whole-repository git operations for the Git tab (status, staging, commit, remotes, stash, branches, history).
import { execFile } from 'node:child_process';
import { BadRequest, ConflictError } from './errors.ts';
import { git, GIT_ENV } from './git.ts';
import { GIT_NET_TIMEOUT_MS } from './constants/index.ts';

export type RepoFile = { path: string; status: 'M' | 'A' | 'D' | 'R' | '?'; staged: boolean; added: number; removed: number };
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
    else if (p.startsWith('2 ')) { const f = p.split(' '); raw.push({ path: rel(f.slice(9).join(' ')), x: f[1][0], y: f[1][1] }); i++; }
  }
  const [staged, work] = await Promise.all([numstat(cwd, ['--cached']), numstat(cwd, [])]);
  for (const r of raw) {
    if (r.x === '?') { st.files.push({ path: r.path, status: '?', staged: false, added: await untrackedLines(cwd, r.path), removed: 0 }); continue; }
    if (r.x !== '.') { const [a, d] = staged.get(r.path) ?? [0, 0]; st.files.push({ path: r.path, status: code(r.x), staged: true, added: a, removed: d }); }
    if (r.y !== '.') { const [a, d] = work.get(r.path) ?? [0, 0]; st.files.push({ path: r.path, status: code(r.y), staged: false, added: a, removed: d }); }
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
