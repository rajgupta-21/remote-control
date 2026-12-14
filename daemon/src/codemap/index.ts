// The code map service: which repos a folder means (a repo, or every child repo of a workspace folder), building
// their indexes in the background one repo at a time, keeping them fresh when they're asked, and the short
// line that tells a new session the map is there. Local and deterministic: git, the file system and the TypeScript
// parser, never a model. Indexes live in <rcHome>/codemap/; the user's folders are only read.
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, readdirSync, realpathSync, rmSync, statSync, writeFileSync, mkdirSync } from 'node:fs';
import { homedir } from 'node:os';
import { basename, dirname, isAbsolute, join, relative, sep } from 'node:path';

import {
  CODEMAP_CACHE_MS, CODEMAP_CHECK_EVERY_MS, CODEMAP_DIRNAME, CODEMAP_INDEX_WAIT_MS, CODEMAP_QUERY_BUDGET_MS, CODEMAP_REPOS_MAX,
} from '../constants/index.ts';
import { GIT_ENV } from '../git.ts';
import { storePath } from '../store.ts';
import { Model, squash } from './model.ts';
import { changesSince, INDEX_FILE, indexDir, isGitDir, readIndex, updateRepo, writeIndex, type Changes, type RepoIndex } from './repo.ts';

/** A repo, or a workspace: a folder that isn't a repo whose children (depth 1 or 2) are. [focus]: the repo a session sits in. */
export type Scope = { kind: 'repo' | 'workspace'; root: string; repos: string[]; focus?: string };
/** How fresh an answer is. */
export type Fresh = { repos: number; indexed: number; reparsed: number; stale: string[]; missing: string[]; oldest?: number };
/** The phone's repo nodes (see knowledge.ts KNode / KEdge). */
export type RepoGraph = { nodes: { id: string; type: 'repo'; label: string; summary: string; project: string; cwd: string; path: string; createdAt: string; updatedAt: string }[]; edges: { from: string; to: string; kind: 'depends' | 'calls' | 'deploys' }[] };

export type CodeMapDeps = {
  /** Folder of the indexes; default <rcHome>/codemap. */
  dir?: string;
  /** Only folders inside it are indexed; default the user's home. */
  home?: string;
  log?: (m: string) => void;
  now?: () => number;
  /** Tests: how long a query may re-index itself. */
  budgetMs?: number;
};

const SKIP_CHILD = new Set(['node_modules', '.rc-worktrees']);
const real = (p: string) => { try { return realpathSync(p); } catch { return null; } };
const isDir = (p: string) => { try { return statSync(p).isDirectory(); } catch { return false; } };
const inside = (root: string, p: string) => { const r = relative(root, p); return !!r && !r.startsWith('..') && !isAbsolute(r); };

/** The git work tree [dir] is in, or null. */
function gitTop(dir: string): string | null {
  try {
    const t = execFileSync('git', ['rev-parse', '--show-toplevel'], { cwd: dir, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 5_000, env: GIT_ENV }).trim();
    return t ? real(t) ?? t : null;
  } catch { return null; }
}

/** Git repos directly in [dir] or one level further (hidden folders, node_modules and .rc-worktrees skipped), sorted. */
export function childRepos(dir: string): string[] {
  const out: string[] = [];
  const kids = (d: string) => { try { return readdirSync(d, { withFileTypes: true }).filter((e) => e.isDirectory() && !e.name.startsWith('.') && !SKIP_CHILD.has(e.name)).map((e) => join(d, e.name)).sort(); } catch { return []; } };
  for (const a of kids(dir)) {
    if (out.length >= CODEMAP_REPOS_MAX) break;
    if (isGitDir(a)) { out.push(a); continue; }
    for (const b of kids(a)) { if (out.length >= CODEMAP_REPOS_MAX) break; if (isGitDir(b)) out.push(b); }
  }
  return out;
}

const ago = (ms: number) => {
  const s = Math.max(0, Math.round(ms / 1000));
  if (s < 90) return 'just now';
  const m = Math.round(s / 60);
  if (m < 90) return `${m} min ago`;
  const h = Math.round(m / 60);
  return h < 36 ? `${h} h ago` : `${Math.round(h / 24)} days ago`;
};

type Loaded = { idx: RepoIndex; usedAt: number; checkedAt: number };

export class CodeMap {
  private readonly dir: string;
  private readonly home: string;
  private readonly d: CodeMapDeps;
  private readonly loaded = new Map<string, Loaded>();
  private readonly models = new Map<string, { key: string; model: Model; usedAt: number }>();
  private readonly inflight = new Map<string, Promise<{ done: boolean; parsed: number }>>();
  private readonly queue: string[] = [];
  private running: Promise<void> | null = null;
  private stopped = false;
  private sweeper: NodeJS.Timeout | undefined;

  constructor(d: CodeMapDeps = {}) {
    this.d = d;
    this.dir = d.dir ?? storePath(CODEMAP_DIRNAME);
    this.home = real(d.home ?? homedir()) ?? (d.home ?? homedir());
  }

  private now(): number { return this.d.now?.() ?? Date.now(); }
  private log(m: string): void { (this.d.log ?? ((x: string) => console.error(x)))(`[rc] code map: ${m}`); }
  private indexFile(root: string): string { return join(indexDir(this.dir, root), INDEX_FILE); }

  // ---- scope ----

  /** Workspace folders the map knows (a session or code_index ran there): their child repos see each other. */
  private workspaces(): string[] {
    try { const x = JSON.parse(readFileSync(join(this.dir, 'workspaces.json'), 'utf8')); return Array.isArray(x) ? x.filter((s) => typeof s === 'string') : []; } catch { return []; }
  }

  private rememberWorkspace(root: string): void {
    const all = this.workspaces();
    if (all.includes(root)) return;
    mkdirSync(this.dir, { recursive: true, mode: 0o700 });
    writeFileSync(join(this.dir, 'workspaces.json'), JSON.stringify([...all, root].filter((w) => isDir(w))));
  }

  /** True when [p] may be indexed: inside the home folder (not the home folder itself). */
  allowed(p: string): boolean {
    return inside(this.home, p);
  }

  /**
   * What [dir] means for the map: its repo (seeing its siblings too when the parent folder is a known workspace),
   * or the repos of a workspace folder. Null outside home, for home itself, or without repos.
   */
  scope(dir: string): Scope | null {
    const p = real(dir);
    if (!p || !this.allowed(p) || !isDir(p)) return null;
    const top = isGitDir(p) ? p : gitTop(p);
    if (top && this.allowed(top)) {
      const ws = this.workspaces().find((w) => w === dirname(top) || w === dirname(dirname(top)));
      if (ws) { const repos = childRepos(ws); if (repos.includes(top)) return { kind: 'workspace', root: ws, repos, focus: top }; }
      return { kind: 'repo', root: top, repos: [top] };
    }
    if (top) return null;
    const repos = childRepos(p);
    return repos.length ? { kind: 'workspace', root: p, repos } : null;
  }

  // ---- building ----

  /** A session started in [dir] (or the knowledge graph rebuilds): index its repos in the background. Never throws. */
  touch(dir: string): Scope | null {
    try {
      const s = this.scope(dir);
      if (!s) return null;
      if (s.kind === 'workspace' && !s.focus) this.rememberWorkspace(s.root);
      for (const r of s.repos) this.enqueue(r);
      return s;
    } catch (e) { this.log(`not indexed: ${(e as Error).message}`); return null; }
  }

  private enqueue(root: string): void {
    if (this.stopped || this.queue.includes(root)) return;
    this.queue.push(root);
    this.pump();
  }

  private pump(): void {
    if (this.running || this.stopped) return;
    const root = this.queue.shift();
    if (!root) return;
    this.running = (async () => {
      const t0 = Date.now();
      try {
        const r = await this.build(root);
        if (r.parsed) this.log(`${basename(root)}: ${r.parsed} file(s) indexed in ${Date.now() - t0} ms`);
      } catch (e) { this.log(`${basename(root)} not indexed: ${(e as Error).message}`); }
      await new Promise((r) => setImmediate(r));
    })().finally(() => { this.running = null; this.pump(); });
  }

  /** Brings one repo's index up to date (one build per repo at a time). */
  private build(root: string, budgetMs?: number, changes?: Changes): Promise<{ done: boolean; parsed: number }> {
    const busy = this.inflight.get(root);
    if (busy) return busy;
    const p = (async () => {
      const prev = this.load(root);
      const r = await updateRepo(root, prev, { ...(budgetMs !== undefined ? { budgetMs } : {}), ...(changes ? { changes } : {}), now: () => this.now() });
      if (r.changed) {
        writeIndex(this.indexFile(root), r.idx);
        writeFileSync(join(indexDir(this.dir, root), 'root'), root);
      }
      this.loaded.set(root, { idx: r.idx, usedAt: this.now(), checkedAt: r.done ? this.now() : 0 });
      if (!r.done) this.enqueue(root);
      return { done: r.done, parsed: r.parsed };
    })().finally(() => this.inflight.delete(root));
    this.inflight.set(root, p);
    return p;
  }

  /** The stored index of [root] (cached), or null. */
  private load(root: string): RepoIndex | null {
    const c = this.loaded.get(root);
    if (c) { c.usedAt = this.now(); return c.idx; }
    const idx = readIndex(this.indexFile(root));
    if (idx && idx.root === root) { this.loaded.set(root, { idx, usedAt: this.now(), checkedAt: 0 }); return idx; }
    return null;
  }

  /** Has [root] been indexed (on disk)? */
  indexed(root: string): boolean { return this.loaded.has(root) || existsSync(this.indexFile(root)); }

  /**
   * code_index: queues [dir]'s repos and waits up to [waitMs] for them. Returns the scope and how many are done.
   */
  async index(dir: string, waitMs = CODEMAP_INDEX_WAIT_MS): Promise<{ scope: Scope; done: number; ms: number }> {
    const t0 = Date.now();
    const s = this.touch(dir);
    if (!s) throw new Error('not a git repo or a folder of git repos inside your home folder');
    for (const r of s.repos) this.loaded.get(r) && (this.loaded.get(r)!.checkedAt = 0);
    const all = Promise.all(s.repos.map((r) => this.waitFor(r)));
    await Promise.race([all, new Promise((r) => { const t = setTimeout(r, waitMs); t.unref?.(); })]);
    const done = s.repos.filter((r) => this.indexed(r) && !this.queue.includes(r) && !this.inflight.has(r)).length;
    return { scope: s, done, ms: Date.now() - t0 };
  }

  /** Resolves when [root] is neither queued nor being built. */
  private async waitFor(root: string): Promise<void> {
    while (!this.stopped && (this.queue.includes(root) || this.inflight.has(root))) {
      const p = this.inflight.get(root) ?? this.running;
      if (p) await p.catch(() => {}); else await new Promise((r) => setImmediate(r));
    }
  }

  /** Resolves when nothing is queued or being built (tests). */
  async idle(): Promise<void> {
    while (this.running || this.queue.length || this.inflight.size) {
      await (this.running ?? [...this.inflight.values()][0] ?? Promise.resolve()).catch(() => {});
      await new Promise((r) => setImmediate(r));
    }
  }

  // ---- queries ----

  /**
   * Checks the scope's repos for changed files (each at most every CODEMAP_CHECK_EVERY_MS) and re-indexes them within
   * the query budget; what doesn't fit goes to the background and is reported stale.
   */
  async freshen(s: Scope, budgetMs = this.d.budgetMs ?? CODEMAP_QUERY_BUDGET_MS): Promise<Fresh> {
    const t0 = Date.now();
    const f: Fresh = { repos: s.repos.length, indexed: 0, reparsed: 0, stale: [], missing: [] };
    for (const root of s.repos) {
      const prev = this.load(root);
      const left = budgetMs - (Date.now() - t0);
      if (this.inflight.has(root) || (this.queue.includes(root) && prev)) { f.stale.push(root); if (prev) f.indexed++; continue; }
      if (!prev) {
        if (left > 0) {
          const r = await this.build(root, left);
          f.reparsed += r.parsed;
          if (r.done) { f.indexed++; continue; }
          f.stale.push(root);
          f.indexed++;
          continue;
        }
        this.enqueue(root);
        f.missing.push(root);
        continue;
      }
      f.indexed++;
      const c = this.loaded.get(root)!;
      if (this.now() - c.checkedAt < CODEMAP_CHECK_EVERY_MS) continue;
      if (left <= 0) { this.enqueue(root); f.stale.push(root); continue; }
      let ch: Changes;
      try { ch = await changesSince(root, prev); } catch { f.stale.push(root); continue; }
      if (!ch.changed.length && !ch.removed.length) { c.checkedAt = this.now(); continue; }
      const r = await this.build(root, Math.max(1, budgetMs - (Date.now() - t0)), ch);
      f.reparsed += r.parsed;
      if (!r.done) f.stale.push(root);
    }
    const built = s.repos.map((r) => this.loaded.get(r)?.idx.builtAt).filter((x): x is number => !!x);
    if (built.length) f.oldest = Math.min(...built);
    return f;
  }

  /** The model of a scope from whatever is indexed (cached until an index changes). */
  model(s: Scope): Model | null {
    const idxs = s.repos.map((r) => this.load(r)).filter((x): x is RepoIndex => !!x);
    if (!idxs.length) return null;
    const key = idxs.map((x) => `${x.root}@${x.builtAt}`).join('|');
    const c = this.models.get(s.root);
    if (c && c.key === key) { c.usedAt = this.now(); return c.model; }
    const model = new Model(idxs, s.root);
    this.models.set(s.root, { key, model, usedAt: this.now() });
    this.sweepLater();
    return model;
  }

  /** "Code map: 19 repos, up to date (…)" for the end of every answer. */
  freshLine(s: Scope, f: Fresh): string {
    const parts: string[] = [];
    const what = s.kind === 'workspace' ? `${f.indexed} of ${f.repos} repos indexed` : f.indexed ? 'repo indexed' : 'repo not indexed yet';
    if (!f.stale.length && !f.missing.length) parts.push(`${what}, up to date with the files on disk${f.reparsed ? ` (re-indexed ${f.reparsed} changed file(s) just now)` : ''}`);
    else {
      parts.push(what);
      if (f.reparsed) parts.push(`re-indexed ${f.reparsed} file(s) just now`);
      if (f.stale.length) parts.push(`still updating ${f.stale.map((r) => basename(r)).slice(0, 5).join(', ')}${f.stale.length > 5 ? ` and ${f.stale.length - 5} more` : ''} in the background, so recent changes there may be missing`);
      if (f.missing.length) parts.push(`not indexed yet: ${f.missing.map((r) => basename(r)).slice(0, 5).join(', ')}${f.missing.length > 5 ? ` and ${f.missing.length - 5} more` : ''} (building now; ask again in a minute or use Grep/Read there)`);
      if (f.oldest) parts.push(`oldest index built ${ago(this.now() - f.oldest)}`);
    }
    return `[Code map: ${parts.join('; ')}.]`;
  }

  // ---- steering and the phone ----

  /** One line for a new session's context, only when [dir] has a code map. */
  steering(dir: string): string {
    try {
      const s = this.scope(dir);
      if (!s) return '';
      const n = s.repos.filter((r) => this.indexed(r)).length;
      if (!n) return '';
      const what = s.kind === 'workspace' ? `${n} repo${n === 1 ? '' : 's'}` : 'this repo';
      return `This project has an rc code map (${what}). Use code_overview / code_find / code_symbol / code_file / code_endpoints first to find where things are, what calls what and how repos connect; fall back to Grep/Read when the map has no answer or says it is unsure.`;
    } catch { return ''; }
  }

  /**
   * Repo nodes and repo→repo edges for the Knowledge tab: one node per indexed repo of every project folder that has a
   * map ([project]: only that project). Never builds anything.
   */
  graph(folders: string[], project?: string): RepoGraph {
    const out: RepoGraph = { nodes: [], edges: [] };
    const seen = new Set<string>();
    for (const f of folders) {
      let s: Scope | null = null;
      try { s = this.scope(f); } catch { /* unreadable */ }
      if (!s || seen.has(s.root)) continue;
      seen.add(s.root);
      const proj = basename(s.root);
      if (project && proj !== project) continue;
      const m = this.model(s);
      if (!m) continue;
      const id = (r: number) => `repo:${m.repos[r]!.root}`;
      m.repos.forEach((x, r) => {
        if (out.nodes.some((n) => n.id === id(r))) return;
        const files = Object.keys(x.files).length;
        const eps = m.endpoints.filter((e) => e.r === r).length;
        const at = new Date(x.builtAt).toISOString();
        const purpose = x.meta.readme ?? x.meta.desc;
        out.nodes.push({
          id: id(r), type: 'repo', label: x.meta.name, project: proj, cwd: x.root, path: x.root, createdAt: at, updatedAt: at,
          summary: [purpose, x.meta.stack.slice(0, 4).join(', '), `${files} files${eps ? `, ${eps} endpoints` : ''}`].filter(Boolean).join(' · '),
        });
      });
      for (const e of m.repoEdges) out.edges.push({ from: id(e.from), to: id(e.to), kind: e.kind });
    }
    return out;
  }

  // ---- housekeeping ----

  /** Drops indexes of folders that no longer exist (removed worktrees, moved repos) and models unused for a while. */
  prune(): void {
    try {
      for (const e of readdirSync(this.dir, { withFileTypes: true })) {
        if (!e.isDirectory()) continue;
        let root = '';
        try { root = readFileSync(join(this.dir, e.name, 'root'), 'utf8'); } catch { /* no marker */ }
        if (root && !isGitDir(root)) rmSync(join(this.dir, e.name), { recursive: true, force: true });
      }
    } catch { /* no folder yet */ }
  }

  private sweepLater(): void {
    if (this.sweeper || this.stopped) return;
    this.sweeper = setInterval(() => {
      const cut = this.now() - CODEMAP_CACHE_MS;
      for (const [k, v] of this.models) if (v.usedAt < cut) this.models.delete(k);
      for (const [k, v] of this.loaded) if (v.usedAt < cut && !this.inflight.has(k)) this.loaded.delete(k);
      if (!this.models.size && !this.loaded.size) { clearInterval(this.sweeper); this.sweeper = undefined; }
    }, CODEMAP_CACHE_MS);
    this.sweeper.unref?.();
  }

  /** Starts housekeeping (prunes gone folders a little after start). */
  start(): void {
    const t = setTimeout(() => this.prune(), 30_000);
    t.unref?.();
  }

  stop(): void {
    this.stopped = true;
    this.queue.length = 0;
    clearInterval(this.sweeper);
    this.sweeper = undefined;
  }

  /** The path a tool argument names: absolute, `~/…`, or relative to the session folder [cwd]. */
  pathFor(p: string | undefined, cwd: string): string {
    const t = p?.trim();
    if (!t) return cwd;
    if (t === '~' || t.startsWith(`~${sep}`) || t.startsWith('~/')) return join(this.home, t.slice(1));
    return isAbsolute(t) ? t : join(cwd, t);
  }

  /** Name matching for repos ("releaseradar" → axis-automation-releaseradar-service). */
  static repoMatches(name: string, q: string): boolean {
    const a = squash(name), b = squash(q);
    return !!b && a.includes(b);
  }
}
