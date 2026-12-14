// One repo's code-map index: which files it has (git-tracked plus untracked-but-not-ignored, minus vendored, generated,
// large and binary files), what each one holds (extract.ts) and a little about the repo itself (purpose, stack, entry
// points, branch). Stored as one compact JSON file per repo under <rcHome>/codemap/<hash of the real path>/. Updates
// are incremental: a file is parsed again only when its mtime or size changed, deleted files are dropped.
import { execFile, execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { closeSync, existsSync, fsyncSync, lstatSync, mkdirSync, openSync, readFileSync, readSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { basename, dirname, join, posix } from 'node:path';

import { GIT_ENV } from '../git.ts';
import { loadTs } from '../knowledgecode.ts';
import { extractPython, extractTs, extractYaml, type Extract } from './extract.ts';
import { CODEMAP_FILE_BYTES, CODEMAP_FILES_MAX, CODEMAP_SLICE_MS } from '../constants/index.ts';

/** Bump when what extract.ts records changes: older indexes are then rebuilt from scratch. */
export const INDEX_SCHEMA = 2;
export const INDEX_FILE = 'index.json';

export type Lang = 'ts' | 'py' | 'yaml' | 'other';
/** One file: mtime (ms), size, language, what it holds; big: too large to parse; err: the parser failed. */
export type FileRec = Extract & { m: number; s: number; g: Lang; big?: 1; err?: 1 };
export type RepoMeta = {
  name: string;
  /** package.json name, its dependencies (all kinds), description. */
  pkg?: string; deps?: string[]; desc?: string;
  /** First meaningful line of the README. */
  readme?: string;
  stack: string[];
  entries: string[];
  branch?: string; head?: string;
  /** tsconfig `baseUrl` (repo-relative) and `paths`. */
  baseUrl?: string; paths?: Record<string, string[]>;
};
export type RepoIndex = {
  schema: number; root: string; builtAt: number; meta: RepoMeta; files: Record<string, FileRec>;
  /** ast: the TypeScript compiler was there; scanner: it wasn't, TS files have no symbols. */
  parser: 'ast' | 'scanner';
};

const SKIP_DIRS = new Set([
  'node_modules', 'vendor', 'vendors', 'dist', 'build', 'out', 'coverage', '.next', '.nuxt', '.output', '.svelte-kit', '__generated__', 'generated',
  '.git', 'target', 'bower_components', '.venv', 'venv', '__pycache__', '.terraform', '.rc-worktrees', '.turbo', '.cache', 'storybook-static', '.gradle',
]);
const SKIP_FILES = new Set(['package-lock.json', 'yarn.lock', 'pnpm-lock.yaml', 'npm-shrinkwrap.json', 'poetry.lock', 'Pipfile.lock', 'composer.lock', 'Cargo.lock', 'go.sum']);
const SKIP_EXT = /\.(min\.js|min\.css|map|lock|png|jpe?g|gif|webp|ico|svg|pdf|zip|gz|tgz|jar|war|exe|dll|so|dylib|woff2?|ttf|eot|otf|mp[34]|mov|avi|wasm|bin|class|pyc|xlsx?|docx?|pptx?|sqlite|db)$/i;

/** True for paths the map leaves out: vendored, generated or build output, lock files and binaries. */
export function skipPath(rel: string): boolean {
  const parts = rel.split('/');
  if (parts.slice(0, -1).some((p) => SKIP_DIRS.has(p))) return true;
  const name = parts[parts.length - 1]!;
  return SKIP_FILES.has(name) || SKIP_EXT.test(name) || /\.generated\.\w+$|\.pb\.\w+$|_pb2\.py$/.test(name);
}

export function langOf(rel: string): Lang {
  if (/\.(ts|tsx|mts|cts|js|jsx|mjs|cjs)$/i.test(rel)) return 'ts';
  if (/\.py$/i.test(rel)) return 'py';
  if (/\.ya?ml$/i.test(rel)) return 'yaml';
  return 'other';
}

/** The index folder of a repo: <dir>/<first 16 hex of sha1(real path)>. */
export const indexDir = (dir: string, root: string) => join(dir, createHash('sha1').update(root).digest('hex').slice(0, 16));

export function readIndex(file: string): RepoIndex | null {
  try {
    const x = JSON.parse(readFileSync(file, 'utf8'));
    return x && x.schema === INDEX_SCHEMA && x.files && x.meta ? x as RepoIndex : null;
  } catch { return null; }
}

/** Compact JSON, written to a temp file and renamed, so a reader never sees half an index. */
export function writeIndex(file: string, idx: RepoIndex): void {
  mkdirSync(dirname(file), { recursive: true, mode: 0o700 });
  const tmp = `${file}.${process.pid}.${Date.now()}.tmp`;
  try {
    const fd = openSync(tmp, 'w', 0o600);
    try { writeFileSync(fd, JSON.stringify(idx)); fsyncSync(fd); } finally { closeSync(fd); }
    renameSync(tmp, file);
  } catch (e) { rmSync(tmp, { force: true }); throw e; }
}

const gitOut = (cwd: string, args: string[]) => new Promise<string>((resolve, reject) => {
  execFile('git', args, { cwd, maxBuffer: 64 * 1024 * 1024, env: GIT_ENV, timeout: 30_000 }, (err, out) => (err ? reject(err) : resolve(String(out))));
});

/** The repo's files the map covers (repo-relative, `/`-separated): tracked plus untracked-not-ignored, without skipped ones. */
export async function listFiles(root: string): Promise<string[]> {
  const out = await gitOut(root, ['-c', 'core.quotepath=off', 'ls-files', '-z', '--cached', '--others', '--exclude-standard']);
  const seen = new Set<string>();
  for (const f of out.split('\0')) if (f && !skipPath(f)) seen.add(f);
  return [...seen].sort().slice(0, CODEMAP_FILES_MAX);
}

/** mtime and size of a regular file (symlinks and folders: null, so a link can't pull in files outside the repo). */
export function statOf(abs: string): { m: number; s: number } | null {
  try {
    const st = lstatSync(abs);
    return st.isFile() ? { m: Math.floor(st.mtimeMs), s: st.size } : null;
  } catch { return null; }
}

/** HEAD's commit and branch, from .git files and one cheap git call (null outside a repo). */
export function headOf(root: string): { head?: string; branch?: string } {
  try {
    const out = execFileSync('git', ['rev-parse', 'HEAD', '--abbrev-ref', 'HEAD'], { cwd: root, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 5_000, env: GIT_ENV }).trim().split('\n');
    return { ...(out[0] && /^[0-9a-f]{40}$/.test(out[0]) ? { head: out[0] } : {}), ...(out[1] && out[1] !== 'HEAD' ? { branch: out[1] } : {}) };
  } catch { return {}; }
}

const readSmall = (p: string, max = 256 * 1024): string | null => {
  try { const st = lstatSync(p); if (!st.isFile() || st.size > max) return null; return readFileSync(p, 'utf8'); } catch { return null; }
};
const readJson = (p: string): any => { const t = readSmall(p); if (t === null) return null; try { return JSON.parse(t); } catch { return null; } };

/** JSON with comments and trailing commas (tsconfig). */
function readJsonc(p: string): any {
  const t = readSmall(p);
  if (t === null) return null;
  try { return JSON.parse(t); } catch { /* has comments */ }
  try {
    const clean = t.replace(/("(?:[^"\\]|\\.)*")|\/\/[^\n]*|\/\*[\s\S]*?\*\//g, (_m, s) => s ?? '').replace(/,(\s*[}\]])/g, '$1');
    return JSON.parse(clean);
  } catch { return null; }
}

/** First line of a README that says something: not a heading, badge, HTML, link list or table. */
export function readmeLine(text: string): string | undefined {
  let heading: string | undefined;
  let inCode = false;
  for (const raw of text.replace(/^---[\s\S]*?\n---\n/, '').split('\n')) {
    const l = raw.trim();
    if (l.startsWith('```')) { inCode = !inCode; continue; }
    if (inCode || !l) continue;
    if (l.startsWith('#')) { heading ??= l.replace(/^#+\s*/, '').trim(); continue; }
    if (/^(\[!\[|!\[|<|\||[-*_=]{3,}$|\[[^\]]*\]:)/.test(l)) continue;
    const s = l.replace(/^[-*>]\s+/, '').replace(/\[([^\]]*)\]\([^)]*\)/g, '$1').replace(/[*_`]/g, '').trim();
    if (s.length >= 12) return s.length > 160 ? `${s.slice(0, 159)}…` : s;
  }
  return heading;
}

const STACK: [RegExp, string][] = [
  [/^@nestjs\/core$/, 'NestJS'], [/^express$/, 'Express'], [/^fastify$/, 'Fastify'], [/^koa$/, 'Koa'], [/^next$/, 'Next.js'], [/^react$/, 'React'],
  [/^@angular\/core$/, 'Angular'], [/^vue$/, 'Vue'], [/^svelte$/, 'Svelte'], [/^sequelize$/, 'Sequelize'], [/^typeorm$/, 'TypeORM'], [/^@prisma\/client$/, 'Prisma'],
  [/^mongoose$/, 'Mongoose'], [/^kafkajs$/, 'Kafka'], [/^bullmq?$/, 'Bull'], [/^@aws-sdk\//, 'AWS SDK'], [/^graphql$/, 'GraphQL'], [/^electron$/, 'Electron'],
];

/** What the repo is: name, purpose, stack, entry points, tsconfig paths, branch. Cheap: a few small files. */
export function repoMeta(root: string, files: string[], recs: Record<string, FileRec>): RepoMeta {
  const meta: RepoMeta = { name: basename(root), stack: [], entries: [] };
  const pkg = readJson(join(root, 'package.json'));
  const has = new Set(files);
  if (pkg && typeof pkg === 'object') {
    if (typeof pkg.name === 'string') meta.pkg = pkg.name;
    if (typeof pkg.description === 'string' && pkg.description.trim()) meta.desc = pkg.description.trim().slice(0, 160);
    const deps = [...new Set(['dependencies', 'devDependencies', 'peerDependencies', 'optionalDependencies'].flatMap((k) => (pkg[k] && typeof pkg[k] === 'object' ? Object.keys(pkg[k]) : [])))];
    if (deps.length) meta.deps = deps;
    for (const [re, name] of STACK) if (deps.some((d) => re.test(d)) && !meta.stack.includes(name)) meta.stack.push(name);
    const cands = [pkg.main, ...(typeof pkg.bin === 'string' ? [pkg.bin] : Object.values(pkg.bin ?? {}))].filter((x): x is string => typeof x === 'string');
    for (const c of cands) {
      const rel = posix.normalize(c).replace(/^\.\//, '');
      const src = rel.replace(/^(dist|build|lib|out)\//, 'src/').replace(/\.(m|c)?js$/, '.ts');
      const hit = [rel, src, src.replace(/\.ts$/, '.js')].find((x) => has.has(x));
      if (hit && !meta.entries.includes(hit)) meta.entries.push(hit);
    }
  }
  for (const e of ['src/main.ts', 'src/index.ts', 'src/server.ts', 'src/app.ts', 'index.ts', 'index.js', 'server.js', 'app.py', 'main.py', 'manage.py', 'src/main.py', 'site.yml', 'playbook.yml', 'main.yml', 'src/app/page.tsx', 'src/app/layout.tsx', 'app/page.tsx', 'src/pages/_app.tsx', 'pages/_app.tsx']) {
    if (has.has(e) && !meta.entries.includes(e)) meta.entries.push(e);
  }
  meta.entries = meta.entries.slice(0, 5);
  const langs = { ts: 0, js: 0, py: 0, yaml: 0 };
  for (const f of files) {
    if (/\.(ts|tsx|mts|cts)$/.test(f)) langs.ts++; else if (/\.(js|jsx|mjs|cjs)$/.test(f)) langs.js++; else if (f.endsWith('.py')) langs.py++; else if (/\.ya?ml$/.test(f)) langs.yaml++;
  }
  const req = readSmall(join(root, 'requirements.txt')) ?? '';
  const pyproject = readSmall(join(root, 'pyproject.toml')) ?? '';
  for (const [w, name] of [['fastapi', 'FastAPI'], ['flask', 'Flask'], ['django', 'Django']] as const) if (new RegExp(`^${w}\\b`, 'im').test(req) || new RegExp(`["']?${w}\\b`, 'i').test(pyproject)) meta.stack.push(name);
  const k8s = Object.values(recs).some((r) => r.sy?.some((s) => s.k === 'k8s'));
  const plays = Object.values(recs).some((r) => r.sy?.some((s) => s.k === 'playbook')) || has.has('ansible.cfg');
  if (k8s) meta.stack.push('Kubernetes');
  if (files.some((f) => basename(f) === 'Chart.yaml')) meta.stack.push('Helm');
  if (plays) meta.stack.push('Ansible');
  if (files.some((f) => /(^|\/)Dockerfile/.test(f))) meta.stack.push('Docker');
  if (files.some((f) => /(^|\/)(docker-)?compose[^/]*\.ya?ml$/.test(f))) meta.stack.push('Compose');
  const main = langs.ts >= langs.js && langs.ts ? 'TypeScript' : langs.js ? 'JavaScript' : '';
  meta.stack.unshift(...[main, langs.py > 0 ? 'Python' : ''].filter(Boolean));
  if (!main && !langs.py && langs.yaml) meta.stack.unshift('YAML');
  meta.stack = [...new Set(meta.stack)];
  const readme = files.find((f) => /^readme(\.md|\.rst|\.txt)?$/i.test(f));
  const line = readme ? readmeLine(readSmall(join(root, readme)) ?? '') : undefined;
  if (line) meta.readme = line;
  const tsc = readJsonc(join(root, 'tsconfig.json'));
  let co = tsc?.compilerOptions ?? {};
  if (!co.paths && typeof tsc?.extends === 'string' && tsc.extends.startsWith('.')) co = { ...(readJsonc(join(root, tsc.extends))?.compilerOptions ?? {}), ...co };
  if (typeof co.baseUrl === 'string') meta.baseUrl = posix.normalize(co.baseUrl).replace(/^\.\/?$/, '').replace(/^\.\//, '');
  if (co.paths && typeof co.paths === 'object') meta.paths = Object.fromEntries(Object.entries(co.paths).filter(([, v]) => Array.isArray(v)).map(([k, v]) => [k, (v as unknown[]).filter((x): x is string => typeof x === 'string')]));
  Object.assign(meta, headOf(root));
  return meta;
}

/** Reads the start of a file to tell text from binary. */
function looksBinary(abs: string): boolean {
  try {
    const fd = openSync(abs, 'r');
    try { const b = Buffer.alloc(4096); const n = readSync(fd, b, 0, b.length, 0); return b.subarray(0, n).includes(0); } finally { closeSync(fd); }
  } catch { return true; }
}

/** Parses one file into its record. */
export async function parseOne(root: string, rel: string, st: { m: number; s: number }): Promise<FileRec> {
  const g = langOf(rel);
  const rec: FileRec = { m: st.m, s: st.s, g };
  if (g === 'other') return rec;
  if (st.s > CODEMAP_FILE_BYTES) return { ...rec, big: 1 };
  const abs = join(root, rel);
  if (looksBinary(abs)) return { ...rec, g: 'other' };
  let text: string;
  try { text = readFileSync(abs, 'utf8'); } catch { return { ...rec, err: 1 }; }
  try {
    if (g === 'ts') {
      const ts = await loadTs();
      if (!ts) return rec;
      return { ...rec, ...extractTs(ts, rel, text) };
    }
    if (g === 'py') return { ...rec, ...extractPython(text) };
    return { ...rec, ...extractYaml(rel, text) };
  } catch { return { ...rec, err: 1 }; }
}

export type Changes = { files: string[]; stats: Map<string, { m: number; s: number }>; changed: string[]; removed: string[] };

/** Which files changed since [prev] (null: every file is new). One `git ls-files` plus one lstat per file. */
export async function changesSince(root: string, prev: RepoIndex | null): Promise<Changes> {
  const files = await listFiles(root);
  const stats = new Map<string, { m: number; s: number }>();
  const changed: string[] = [];
  for (const f of files) {
    const st = statOf(join(root, f));
    if (!st) continue;
    stats.set(f, st);
    const old = prev?.files[f];
    if (!old || old.m !== st.m || old.s !== st.s) changed.push(f);
  }
  const removed = prev ? Object.keys(prev.files).filter((f) => !stats.has(f)) : [];
  return { files: [...stats.keys()], stats, changed, removed };
}

const tick = () => new Promise<void>((r) => setImmediate(r));

/**
 * Brings [prev] up to date: parses changed files, drops removed ones, refreshes the repo facts. Yields to the event loop
 * every CODEMAP_SLICE_MS so the daemon stays responsive. Stops after [budgetMs] with done=false (what was parsed is
 * kept; the rest is picked up by the next pass). [now] stamps builtAt.
 */
export async function updateRepo(root: string, prev: RepoIndex | null, o: { budgetMs?: number; changes?: Changes; now?: () => number } = {}): Promise<{ idx: RepoIndex; done: boolean; parsed: number; changed: boolean }> {
  const now = o.now ?? Date.now;
  const t0 = Date.now();
  const ch = o.changes ?? await changesSince(root, prev);
  const ts = await loadTs();
  const files: Record<string, FileRec> = {};
  for (const f of ch.files) { const old = prev?.files[f]; if (old) files[f] = old; }
  let parsed = 0;
  let done = true;
  let slice = Date.now();
  for (const f of ch.changed) {
    if (o.budgetMs !== undefined && Date.now() - t0 > o.budgetMs) { done = false; break; }
    files[f] = await parseOne(root, f, ch.stats.get(f)!);
    parsed++;
    if (Date.now() - slice > CODEMAP_SLICE_MS) { await tick(); slice = Date.now(); }
  }
  // files not reached this pass keep their old record (re-parsed next time: their stamp still differs) or stay out
  const changed = parsed > 0 || ch.removed.length > 0 || !prev;
  const metaFiles = Object.keys(files);
  const meta = changed || !prev ? repoMeta(root, metaFiles, files) : { ...prev.meta, ...headOf(root) };
  const idx: RepoIndex = { schema: INDEX_SCHEMA, root, builtAt: changed || !prev ? now() : prev.builtAt, meta, files, parser: ts ? 'ast' : 'scanner' };
  return { idx, done, parsed, changed: changed || meta.head !== prev?.meta.head || meta.branch !== prev?.meta.branch };
}

export const isGitDir = (dir: string) => existsSync(join(dir, '.git'));
