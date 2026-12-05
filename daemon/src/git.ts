import { execFile } from 'node:child_process';
import { createHash } from 'node:crypto';
import { ConflictError } from './errors.ts';
import { unlink } from 'node:fs/promises';
import { join } from 'node:path';

import type { ChangeFile, DiffResult } from './types/index.ts';
import { DIFF_CAP } from './constants/index.ts';

export type { ChangeFile };

/** No interactive prompts ever: credential helpers and ssh fail fast instead of hanging the daemon. */
export const GIT_ENV = { ...process.env, GIT_TERMINAL_PROMPT: '0', GIT_SSH_COMMAND: process.env.GIT_SSH_COMMAND ?? 'ssh -o BatchMode=yes' };

export function git(cwd: string, args: string[], okCodes = [0], input?: string): Promise<string> {
  return new Promise((resolve, reject) => {
    const child = execFile('git', args, { cwd, maxBuffer: 64 * 1024 * 1024, env: GIT_ENV }, (err, stdout, stderr) => {
      const code = err ? (typeof (err as any).code === 'number' ? (err as any).code : -1) : 0;
      if (!okCodes.includes(code)) return reject(new Error(String(stderr || err?.message).trim()));
      resolve(String(stdout));
    });
    if (input !== undefined) child.stdin?.end(input);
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

/** Porcelain status prints repo-root paths; sessions may live in a subfolder, so limit to it and strip the prefix. */
async function status(cwd: string): Promise<StatusEntry[]> {
  const [prefix, out] = await Promise.all([
    git(cwd, ['rev-parse', '--show-prefix']).then((p) => p.trim()),
    git(cwd, ['status', '--porcelain=v1', '-z', '-uall', '--', '.']),
  ]);
  const parts = out.split('\0');
  const res: StatusEntry[] = [];
  for (let i = 0; i < parts.length; i++) {
    const p = parts[i];
    if (!p) continue;
    const xy = p.slice(0, 2);
    const path = p.slice(3).startsWith(prefix) ? p.slice(3 + prefix.length) : p.slice(3);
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
    out = await git(cwd, ['diff', 'HEAD', '--numstat', '--relative']);
  } catch {
    out = (await git(cwd, ['diff', '--cached', '--numstat', '--relative'])) + (await git(cwd, ['diff', '--numstat', '--relative']));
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

export async function diff(cwd: string, path: string): Promise<DiffResult> {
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

/**
 * One patch per hunk: the file header plus that hunk. `hash` is sha1 of the hunk from its `@@` line to its last
 * line (joined with \n, no trailing newline) — the phone computes the same to say which hunk it means.
 */
export function splitHunks(unified: string): { header: string; text: string; hash: string }[] {
  const lines = unified.split('\n');
  if (lines.at(-1) === '') lines.pop();
  const first = lines.findIndex((l) => l.startsWith('@@'));
  if (first < 0) return [];
  const fileHeader = lines.slice(0, first);
  const out: { header: string; text: string; hash: string }[] = [];
  let cur: string[] = [];
  const flush = () => {
    if (!cur.length) return;
    out.push({ header: cur[0], text: [...fileHeader, ...cur].join('\n') + '\n', hash: createHash('sha1').update(cur.join('\n')).digest('hex') });
    cur = [];
  };
  for (const l of lines.slice(first)) {
    if (l.startsWith('@@')) flush();
    cur.push(l);
  }
  flush();
  return out;
}

/** Reverts one hunk of the file's change (vs HEAD), only if it is still exactly the hunk the phone saw. */
export async function revertHunk(cwd: string, path: string, index: number, hash: string): Promise<void> {
  const hunks = splitHunks((await diff(cwd, path)).diff);
  const h = hunks[index];
  if (!h || h.hash !== hash) throw new ConflictError('the file changed — reload the diff');
  // A new file's diff is one hunk that adds it; `git apply -R` from a subfolder silently skips such paths.
  const tracked = (await git(cwd, ['ls-files', '--', path])).trim() !== '';
  if (!tracked && hunks.length === 1) return unlink(join(cwd, path));
  await git(cwd, ['apply', '-R', '--whitespace=nowarn', '-'], [0], h.text);
}

export type BlameLine = { line: number; sha: string; author: string; time: number; summary: string };

/** Who last touched each line (`git blame --line-porcelain`). Uncommitted lines get sha 0000000. */
export async function blame(cwd: string, path: string): Promise<BlameLine[]> {
  const out = await git(cwd, ['blame', '--line-porcelain', '--', path]);
  const lines: BlameLine[] = [];
  let cur: Partial<BlameLine> = {};
  for (const l of out.split('\n')) {
    const head = l.match(/^([0-9a-f]{40}) \d+ (\d+)/);
    if (head) { cur = { sha: head[1].slice(0, 7), line: Number(head[2]) }; continue; }
    if (l.startsWith('author ')) cur.author = l.slice(7);
    else if (l.startsWith('author-time ')) cur.time = Number(l.slice(12));
    else if (l.startsWith('summary ')) cur.summary = l.slice(8);
    else if (l.startsWith('\t')) {
      const uncommitted = /^0+$/.test(cur.sha ?? '');
      lines.push({ line: cur.line!, sha: cur.sha!, author: uncommitted ? 'Not committed yet' : (cur.author ?? ''), time: cur.time ?? 0, summary: cur.summary ?? '' });
    }
  }
  return lines;
}

export type FileCommit = { sha: string; author: string; time: number; subject: string };

/** The file's history, newest first, across renames. */
export async function fileLog(cwd: string, path: string, limit = 30): Promise<FileCommit[]> {
  const out = await git(cwd, ['log', '--follow', '-n', String(limit), '--format=%h%x1f%an%x1f%at%x1f%s', '--', path]);
  return out.split('\n').filter(Boolean).map((l) => {
    const [sha, author, time, subject] = l.split('\x1f');
    return { sha, author, time: Number(time), subject };
  });
}
