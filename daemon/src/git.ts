import { execFile } from 'node:child_process';
import { unlink } from 'node:fs/promises';
import { join } from 'node:path';

export type ChangeFile = {
  path: string;
  status: 'M' | 'A' | 'D' | 'R' | '?';
  added: number;
  removed: number;
  fromSession: boolean;
  hadPriorChanges: boolean;
};

export const DIFF_CAP = 256 * 1024;

function git(cwd: string, args: string[], okCodes = [0]): Promise<string> {
  return new Promise((resolve, reject) => {
    execFile('git', args, { cwd, maxBuffer: 64 * 1024 * 1024 }, (err, stdout, stderr) => {
      const code = err ? (typeof (err as any).code === 'number' ? (err as any).code : -1) : 0;
      if (!okCodes.includes(code)) return reject(new Error(String(stderr || err?.message).trim()));
      resolve(String(stdout));
    });
  });
}

export async function isRepo(cwd: string): Promise<boolean> {
  try {
    return (await git(cwd, ['rev-parse', '--is-inside-work-tree'])).trim() === 'true';
  } catch {
    return false;
  }
}

export async function branch(cwd: string): Promise<string | undefined> {
  try {
    return (await git(cwd, ['symbolic-ref', '--short', 'HEAD'])).trim() || undefined;
  } catch {
    return undefined;
  }
}

type StatusEntry = { path: string; status: ChangeFile['status'] };

async function status(cwd: string): Promise<StatusEntry[]> {
  const out = await git(cwd, ['status', '--porcelain=v1', '-z', '-uall']);
  const parts = out.split('\0');
  const res: StatusEntry[] = [];
  for (let i = 0; i < parts.length; i++) {
    const p = parts[i];
    if (!p) continue;
    const xy = p.slice(0, 2);
    const path = p.slice(3);
    let s: ChangeFile['status'] = 'M';
    if (xy === '??') s = '?';
    else if (xy.includes('R')) { s = 'R'; i++; } // skip the "from" path
    else if (xy.includes('A')) s = 'A';
    else if (xy.includes('D')) s = 'D';
    res.push({ path, status: s });
  }
  return res;
}

export async function snapshot(cwd: string): Promise<Set<string>> {
  if (!(await isRepo(cwd))) return new Set();
  return new Set((await status(cwd)).map((e) => e.path));
}

async function numstat(cwd: string): Promise<Map<string, [number, number]>> {
  const m = new Map<string, [number, number]>();
  let out = '';
  try {
    out = await git(cwd, ['diff', 'HEAD', '--numstat']);
  } catch {
    out = (await git(cwd, ['diff', '--cached', '--numstat'])) + (await git(cwd, ['diff', '--numstat']));
  }
  for (const line of out.split('\n')) {
    const [a, r, ...rest] = line.split('\t');
    if (!rest.length) continue;
    m.set(rest.join('\t'), [Number(a) || 0, Number(r) || 0]);
  }
  return m;
}

async function untrackedStat(cwd: string, path: string): Promise<[number, number]> {
  const out = await git(cwd, ['diff', '--no-index', '--numstat', '--', '/dev/null', path], [0, 1]);
  const [a] = out.split('\t');
  return [Number(a) || 0, 0];
}

export async function changes(cwd: string, touched: Set<string>, prior: Set<string>): Promise<ChangeFile[]> {
  if (!(await isRepo(cwd))) return [];
  const [entries, stats] = await Promise.all([status(cwd), numstat(cwd)]);
  const out: ChangeFile[] = [];
  for (const e of entries) {
    const [added, removed] = e.status === '?' ? await untrackedStat(cwd, e.path) : stats.get(e.path) ?? [0, 0];
    const fromSession = touched.has(e.path);
    out.push({ path: e.path, status: e.status, added, removed, fromSession, hadPriorChanges: fromSession && prior.has(e.path) });
  }
  return out.sort((a, b) => Number(b.fromSession) - Number(a.fromSession) || a.path.localeCompare(b.path));
}

export async function diff(cwd: string, path: string): Promise<{ diff: string; truncated: boolean }> {
  const tracked = (await git(cwd, ['ls-files', '--', path])).trim() !== '';
  const text = tracked
    ? await git(cwd, ['diff', 'HEAD', '--', path]).catch(() => git(cwd, ['diff', '--', path]))
    : await git(cwd, ['diff', '--no-index', '--', '/dev/null', path], [0, 1]);
  if (Buffer.byteLength(text) <= DIFF_CAP) return { diff: text, truncated: false };
  return { diff: Buffer.from(text).subarray(0, DIFF_CAP).toString('utf8').replace(/�+$/, ''), truncated: true };
}

export async function commit(cwd: string, paths: string[], message: string): Promise<string> {
  if (!paths.length) throw new Error('nothing to commit');
  await git(cwd, ['add', '-A', '--', ...paths]);
  await git(cwd, ['commit', '-q', '-m', message, '--', ...paths]);
  return (await git(cwd, ['rev-parse', '--short', 'HEAD'])).trim();
}

export async function restore(cwd: string, paths: string[]): Promise<void> {
  if (!paths.length) return;
  const tracked = new Set((await git(cwd, ['ls-files', '--', ...paths])).split('\n').filter(Boolean));
  const t = paths.filter((p) => tracked.has(p));
  const u = paths.filter((p) => !tracked.has(p));
  if (t.length) await git(cwd, ['restore', '--source=HEAD', '--staged', '--worktree', '--', ...t]);
  await Promise.all(u.map((p) => unlink(join(cwd, p)).catch(() => {})));
}
