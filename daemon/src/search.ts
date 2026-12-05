import { execFile, spawn } from 'node:child_process';
import { readdirSync } from 'node:fs';
import { open, readFile, stat } from 'node:fs/promises';
import { join, relative, sep } from 'node:path';
import { createInterface } from 'node:readline';
import { BadRequest } from './errors.ts';
import {
  BINARY_SNIFF_BYTES,
  FILE_LIST_CAP,
  FILE_LIST_TTL_MS,
  GREP_MAX_FILE_BYTES,
  GREP_MAX_MATCHES,
  GREP_TEXT_CHARS,
  GREP_TIMEOUT_MS,
  HIDDEN_ENTRIES,
  SEARCH_MAX_RESULTS,
} from './constants/index.ts';

export type GrepMatch = { path: string; line: number; text: string };
export type GrepResult = { matches: GrepMatch[]; truncated: boolean };

const cache = new Map<string, { at: number; files: string[] }>();

function gitFiles(cwd: string): Promise<string[] | null> {
  return new Promise((resolve) => {
    execFile('git', ['ls-files', '-co', '--exclude-standard', '-z'], { cwd, maxBuffer: 64 * 1024 * 1024 }, (err, out) => {
      resolve(err ? null : String(out).split('\0').filter(Boolean));
    });
  });
}

function walk(root: string): string[] {
  const out: string[] = [];
  const stack = [root];
  while (stack.length && out.length < FILE_LIST_CAP) {
    const dir = stack.pop()!;
    let ents;
    try { ents = readdirSync(dir, { withFileTypes: true }); } catch { continue; }
    for (const e of ents) {
      if (HIDDEN_ENTRIES.has(e.name) || e.name.startsWith('.')) continue;
      const p = join(dir, e.name);
      if (e.isDirectory()) stack.push(p);
      else if (e.isFile()) out.push(relative(root, p).split(sep).join('/'));
    }
  }
  return out;
}

/** Project files (git: tracked + untracked, minus ignored), cached briefly. */
export async function listProjectFiles(cwd: string): Promise<string[]> {
  const hit = cache.get(cwd);
  if (hit && Date.now() - hit.at < FILE_LIST_TTL_MS) return hit.files;
  const files = ((await gitFiles(cwd)) ?? walk(cwd)).slice(0, FILE_LIST_CAP);
  cache.set(cwd, { at: Date.now(), files });
  return files;
}

/** Subsequence match; higher is better. Basename hits, runs of consecutive characters and short paths score more. */
export function fuzzyScore(path: string, q: string): number | null {
  const p = path.toLowerCase();
  const query = q.toLowerCase().replace(/\s+/g, '');
  if (!query) return null;
  const base = p.lastIndexOf('/') + 1;
  let score = 0;
  let pi = 0;
  let prev = -2;
  for (const ch of query) {
    const at = p.indexOf(ch, pi);
    if (at < 0) return null;
    score += 1;
    if (at === prev + 1) score += 3;
    if (at >= base) score += 2;
    if (at === base || p[at - 1] === '/' || p[at - 1] === '.' || p[at - 1] === '-' || p[at - 1] === '_') score += 2;
    prev = at;
    pi = at + 1;
  }
  if (p.slice(base).includes(query)) score += 10;
  return score - p.length * 0.01;
}

export async function searchFiles(cwd: string, q: string): Promise<{ path: string }[]> {
  const files = await listProjectFiles(cwd);
  return files
    .map((path) => ({ path, s: fuzzyScore(path, q) }))
    .filter((x): x is { path: string; s: number } => x.s !== null)
    .sort((a, b) => b.s - a.s)
    .slice(0, SEARCH_MAX_RESULTS)
    .map(({ path }) => ({ path }));
}

const trim = (t: string) => t.replace(/\r?\n$/, '').slice(0, GREP_TEXT_CHARS);

function grepRg(cwd: string, q: string, o: { regex?: boolean; caseSensitive?: boolean }, rg: string): Promise<GrepResult> {
  return new Promise((resolve) => {
    const args = ['--json', '--max-count', '20', '--max-columns', String(GREP_TEXT_CHARS), '--max-filesize', '1M'];
    if (!o.regex) args.push('-F');
    if (!o.caseSensitive) args.push('-i');
    args.push('--', q, '.');
    const child = spawn(rg, args, { cwd, stdio: ['ignore', 'pipe', 'ignore'] });
    const matches: GrepMatch[] = [];
    let truncated = false;
    const done = () => { clearTimeout(timer); resolve({ matches, truncated }); };
    const timer = setTimeout(() => { truncated = true; child.kill(); }, GREP_TIMEOUT_MS);
    createInterface({ input: child.stdout }).on('line', (line) => {
      if (truncated) return;
      let m: any;
      try { m = JSON.parse(line); } catch { return; }
      if (m.type !== 'match') return;
      const path = String(m.data.path.text ?? '').replace(/^\.\//, '');
      matches.push({ path, line: m.data.line_number, text: trim(m.data.lines.text ?? '') });
      if (matches.length >= GREP_MAX_MATCHES) { truncated = true; child.kill(); }
    });
    child.on('close', done);
    child.on('error', done);
  });
}

async function grepNode(cwd: string, q: string, o: { regex?: boolean; caseSensitive?: boolean }): Promise<GrepResult> {
  const started = Date.now();
  const re = o.regex ? new RegExp(q, o.caseSensitive ? '' : 'i') : null;
  const needle = o.caseSensitive ? q : q.toLowerCase();
  const matches: GrepMatch[] = [];
  for (const path of await listProjectFiles(cwd)) {
    if (Date.now() - started > GREP_TIMEOUT_MS) return { matches, truncated: true };
    const abs = join(cwd, path);
    // async reads: a search without ripgrep must not stall every session's stream and approvals
    let text: string;
    try {
      if ((await stat(abs)).size > GREP_MAX_FILE_BYTES) continue;
      const fh = await open(abs, 'r');
      try {
        const head = Buffer.alloc(BINARY_SNIFF_BYTES);
        const { bytesRead } = await fh.read(head, 0, head.length, 0);
        if (head.subarray(0, bytesRead).includes(0)) continue;
      } finally { await fh.close(); }
      text = await readFile(abs, 'utf8');
    } catch {
      continue;
    }
    const lines = text.split('\n');
    let inFile = 0;
    for (let i = 0; i < lines.length && inFile < 20; i++) {
      const l = lines[i];
      const hit = re ? re.test(l) : (o.caseSensitive ? l : l.toLowerCase()).includes(needle);
      if (!hit) continue;
      inFile++;
      matches.push({ path, line: i + 1, text: trim(l) });
      if (matches.length >= GREP_MAX_MATCHES) return { matches, truncated: true };
    }
  }
  return { matches, truncated: false };
}

/** Content search: ripgrep when installed, otherwise a careful Node scan. Capped and time-boxed. */
export function grep(cwd: string, q: string, o: { regex?: boolean; caseSensitive?: boolean } = {}, rg: string | null = null): Promise<GrepResult> {
  if (!q) return Promise.resolve({ matches: [], truncated: false });
  if (o.regex) {
    try { new RegExp(q); } catch { return Promise.reject(new BadRequest('that search pattern is not a valid regular expression')); }
  }
  return rg ? grepRg(cwd, q, o, rg) : grepNode(cwd, q, o);
}
