// The code map in memory: the indexes of one repo or of every repo of a workspace, with imports resolved to files,
// references resolved to symbols (callers and callees), HTTP routes with their full paths, outgoing HTTP calls
// matched to routes in sibling repos, and repo→repo edges. Built from the stored indexes on first use and cached
// until one of them changes. Resolution is best effort and says how sure it is:
// exact (an import followed to a declaration), likely (through constructor injection, a sibling package or a
// class whose member wasn't found), guess (an HTTP call matched to a route by its path; a k8s value naming a host).
import { join, posix, relative } from 'node:path';

import type { Ep, HttpCall, Ref, Sym } from './extract.ts';
import { joinPath } from './extract.ts';
import type { FileRec, RepoIndex } from './repo.ts';

export type Conf = 'exact' | 'likely' | 'guess';
/** A symbol of repo [r] (its index in Model.repos), in [file]. */
export type SymRef = { r: number; file: string; s: Sym };
export type Link = { from: SymRef | null; fromFile: { r: number; file: string }; to: SymRef; k: 'c' | 'u'; conf: Conf; line: number };
export type Endpoint = { r: number; file: string; m: string; path: string; l: number; handler?: SymRef };
export type HttpUse = { r: number; file: string; call: HttpCall; from?: SymRef; to: Endpoint[] };
/** [via]: the kinds of evidence (package.json, HTTP, k8s env, …); [n]: HTTP call sites. */
export type RepoEdge = { from: number; to: number; kind: 'depends' | 'calls' | 'deploys'; n: number; conf: Conf; via: string[] };

const k2 = (r: number, file: string) => `${r}\u0000${file}`;
const k3 = (r: number, file: string, name: string) => `${r}\u0000${file}\u0000${name}`;
export const symKey = (x: SymRef) => k3(x.r, x.file, x.s.n);

const TS_EXT = ['.ts', '.tsx', '.mts', '.cts', '.js', '.jsx', '.mjs', '.cjs', '.d.ts'];
const TS_INDEX = ['index.ts', 'index.tsx', 'index.js', 'index.jsx', 'index.mjs'];
const isParam = (s: string) => s.startsWith(':') || s.startsWith('{') || s === '*';
const segs = (p: string) => p.split('/').filter(Boolean);
/** Lower-case letters and digits only. */
export const squash = (s: string) => s.toLowerCase().replace(/[^a-z0-9]/g, '');
const GENERIC = new Set(['process', 'env', 'url', 'uri', 'base', 'host', 'api', 'http', 'https', 'config', 'configservice', 'get', 'this', 'service', 'svc', 'endpoint', 'server', 'client', 'proxy', 'v1', 'v2', 'internal', 'external', 'path', 'prefix', 'root', 'domain', 'origin', 'localhost']);
/** A k8s/compose/image name or URL host → its key for matching repo names ("axis-x-service:1.2" → "axisx"). */
const nameKey = (s: string) => {
  const last = s.toLowerCase().replace(/[:@].*$/, '').split('/').pop() ?? '';
  return squash(last).replace(/(service|svc|deployment|deploy|server|app)$/, '');
};

/** The leading text every name shares, cut at a "-" ("axis-automation-"); '' when there's none worth dropping. */
export function sharedPrefix(names: string[]): string {
  if (names.length < 3) return '';
  let pre = names[0]!;
  for (const n of names) while (pre && !n.startsWith(pre)) pre = pre.slice(0, -1);
  pre = pre.slice(0, pre.lastIndexOf('-') + 1);
  return pre.length >= 4 ? pre : '';
}

/** Short forms of a repo name, as k8s manifests often use them: "scd-orchestrator-service" → scdo, so; "compliance-manager" → cm. */
export function abbreviations(name: string): string[] {
  const w = name.toLowerCase().split(/[^a-z0-9]+/).filter(Boolean);
  while (w.length > 1 && /^(service|svc|app|api|server)$/.test(w[w.length - 1]!)) w.pop();
  if (w.length < 2) return [];
  const init = (xs: string[]) => xs.map((x) => x[0]).join('');
  return [...new Set([init(w), w[0] + init(w.slice(1))])].filter((a) => a.length >= 2);
}

export class Model {
  readonly repos: RepoIndex[];
  /** The folder paths are shown relative to: the workspace, or the repo. */
  readonly base: string;
  readonly syms: SymRef[] = [];
  readonly links: Link[] = [];
  readonly endpoints: Endpoint[] = [];
  readonly http: HttpUse[] = [];
  readonly repoEdges: RepoEdge[] = [];
  private readonly fileSets: Set<string>[];
  private readonly symAt = new Map<string, SymRef>();
  private readonly byPkg = new Map<string, number>();
  /** repo + name → its exported top-level symbol with the shortest path. */
  private readonly exportedByName = new Map<string, SymRef>();
  private readonly exportMemo = new Map<string, SymRef | { r: number; ns: string } | undefined>();
  private readonly resolved = new Map<string, { file?: string; r?: number; pkg?: string } | null>();
  private readonly out = new Map<string, Link[]>();
  private readonly into = new Map<string, Link[]>();
  /** file key → files it imports (resolved, any repo) and packages. */
  readonly imports = new Map<string, { r: number; file: string }[]>();
  readonly packages = new Map<string, string[]>();
  readonly importedBy = new Map<string, { r: number; file: string }[]>();

  constructor(repos: RepoIndex[], base: string) {
    this.repos = repos;
    this.base = base;
    this.fileSets = repos.map((x) => new Set(Object.keys(x.files)));
    repos.forEach((x, r) => { if (x.meta.pkg) this.byPkg.set(x.meta.pkg, r); });
    repos.forEach((x, r) => {
      for (const [file, rec] of Object.entries(x.files)) for (const s of rec.sy ?? []) {
        const ref = { r, file, s };
        this.syms.push(ref);
        this.symAt.set(k3(r, file, s.n), ref);
        if (s.x && !s.n.includes('.')) { const k = k2(r, s.n); const old = this.exportedByName.get(k); if (!old || file.length < old.file.length) this.exportedByName.set(k, ref); }
      }
    });
    repos.forEach((x, r) => { for (const [file, rec] of Object.entries(x.files)) this.linkFile(r, file, rec); });
    for (const l of this.links) {
      if (l.from) push(this.out, symKey(l.from), l);
      push(this.into, symKey(l.to), l);
    }
    this.buildEndpoints();
    this.matchHttp();
    this.buildRepoEdges();
  }

  /** Where [p] is shown: relative to the workspace (`repo/src/x.ts`) or the repo (`src/x.ts`). */
  show(r: number, file: string): string {
    return relative(this.base, join(this.repos[r]!.root, file)).split('\\').join('/') || file;
  }

  sym(r: number, file: string, name: string): SymRef | undefined { return this.symAt.get(k3(r, file, name)); }
  callees(x: SymRef): Link[] { return this.out.get(symKey(x)) ?? []; }
  callers(x: SymRef): Link[] { return this.into.get(symKey(x)) ?? []; }

  // ---- imports ----

  /** A specifier imported from [file] → a file in some repo, or a package name. Memoised. */
  resolve(r: number, file: string, spec: string): { file?: string; r?: number; pkg?: string } | null {
    const dir = posix.dirname(file);
    const key = `${r}\u0000${dir}\u0000${spec}`;
    if (this.resolved.has(key)) return this.resolved.get(key)!;
    const v = this.resolveNow(r, file, dir, spec);
    this.resolved.set(key, v);
    return v;
  }

  private findFile(r: number, base: string): string | undefined {
    const set = this.fileSets[r]!;
    const b = posix.normalize(base).replace(/^\.\//, '').replace(/\/$/, '');
    if (b.startsWith('..')) return undefined;
    if (set.has(b) && /\.\w+$/.test(b)) return b;
    const stem = b.replace(/\.(m|c)?jsx?$/, '');
    for (const e of TS_EXT) if (set.has(stem + e)) return stem + e;
    for (const i of TS_INDEX) if (set.has(`${b}/${i}`)) return `${b}/${i}`;
    return undefined;
  }

  private resolveNow(r: number, file: string, dir: string, spec: string): { file?: string; r?: number; pkg?: string } | null {
    const repo = this.repos[r]!;
    const rec = repo.files[file];
    if (rec?.g === 'py') {
      let base: string;
      if (spec.startsWith('.')) {
        const dots = /^\.+/.exec(spec)![0].length;
        let d = dir;
        for (let k = 1; k < dots; k++) d = posix.dirname(d);
        base = posix.join(d, ...spec.slice(dots).split('.').filter(Boolean));
      } else base = spec.split('.').join('/');
      for (const cand of [`${base}.py`, `${base}/__init__.py`, `src/${base}.py`, `src/${base}/__init__.py`]) {
        const c = posix.normalize(cand).replace(/^\.\//, '');
        if (this.fileSets[r]!.has(c)) return { file: c, r };
      }
      return spec.startsWith('.') ? null : { pkg: spec.split('.')[0]! };
    }
    if (spec.startsWith('.')) { const f = this.findFile(r, posix.join(dir, spec)); return f ? { file: f, r } : null; }
    const paths = repo.meta.paths;
    const baseUrl = repo.meta.baseUrl ?? '';
    if (paths) {
      for (const [pat, targets] of Object.entries(paths)) {
        const star = pat.indexOf('*');
        let rest: string | undefined;
        if (star < 0) { if (spec === pat) rest = ''; } else if (spec.startsWith(pat.slice(0, star)) && spec.endsWith(pat.slice(star + 1))) rest = spec.slice(star, spec.length - (pat.length - star - 1));
        if (rest === undefined) continue;
        for (const t of targets) { const f = this.findFile(r, posix.join(baseUrl, t.replace('*', rest))); if (f) return { file: f, r }; }
      }
    }
    if (repo.meta.baseUrl !== undefined) { const f = this.findFile(r, posix.join(baseUrl, spec)); if (f) return { file: f, r }; }
    const pkg = spec.startsWith('@') ? spec.split('/').slice(0, 2).join('/') : spec.split('/')[0]!;
    const sib = this.byPkg.get(pkg);
    if (sib !== undefined && sib !== r) {
      const sub = spec.slice(pkg.length).replace(/^\//, '');
      const f = sub ? this.findFile(sib, sub) ?? this.findFile(sib, `src/${sub}`) : this.entryOf(sib);
      return { pkg, r: sib, ...(f ? { file: f } : {}) };
    }
    return { pkg };
  }

  /** The source file a sibling package's `main` stands for (src/index.ts for dist/index.js). */
  private entryOf(r: number): string | undefined {
    const m = this.repos[r]!.meta;
    for (const e of m.entries) if (/(^|\/)index\.(ts|tsx|js)$/.test(e)) return e;
    return this.findFile(r, 'src/index') ?? this.findFile(r, 'index') ?? m.entries[0];
  }

  // ---- symbols across files ----

  /**
   * What [name] exported from [file] is: a symbol, or a whole module (`*` / `export * as x`). Follows re-exports
   * (barrels) a few levels deep.
   */
  exported(r: number, file: string, name: string, depth = 0): SymRef | { r: number; ns: string } | undefined {
    if (name === '*') return { r, ns: file };
    const key = k3(r, file, name);
    if (depth === 0 && this.exportMemo.has(key)) return this.exportMemo.get(key);
    const v = this.exportedNow(r, file, name, depth);
    if (depth === 0) this.exportMemo.set(key, v);
    return v;
  }

  private exportedNow(r: number, file: string, name: string, depth: number): SymRef | { r: number; ns: string } | undefined {
    const own = this.sym(r, file, name);
    if (own) return own;
    if (depth > 6) return undefined;
    const rec = this.repos[r]?.files[file];
    for (const x of rec?.rx ?? []) {
      if (x.s === '') { const hit = x.n?.find(([, b]) => b === name); if (hit) return this.exported(r, file, hit[0], depth + 1); continue; }
      const t = this.resolve(r, file, x.s);
      if (!t?.file || t.r === undefined) continue;
      if (x.n) { const hit = x.n.find(([, b]) => b === name); if (hit) return this.exported(t.r, t.file, hit[0], depth + 1); continue; }
      const v = this.exported(t.r, t.file, name, depth + 1);
      if (v) return v;
    }
    return undefined;
  }

  /** An exported top-level symbol called [name] anywhere in repo [r] (sibling packages whose barrel wasn't found). */
  private anyExported(r: number, name: string): SymRef | undefined {
    return this.exportedByName.get(k2(r, name));
  }

  /** The local name [b] used in [file]: an import binding followed to its declaration, or a symbol of the file. */
  private target(r: number, file: string, rec: FileRec, b: string): { to?: SymRef | { r: number; ns: string }; cross: boolean } {
    const own = this.sym(r, file, b);
    if (own) return { to: own, cross: false };
    for (const i of rec.im ?? []) {
      const hit = i.b?.find(([l]) => l === b);
      if (!hit) continue;
      const t = this.resolve(r, file, i.s);
      if (!t || t.r === undefined) return { cross: false };
      const cross = t.r !== r;
      if (t.file) { const v = this.exported(t.r, t.file, hit[1]); if (v) return { to: v, cross }; }
      if (cross && hit[1] !== '*' && hit[1] !== 'default') { const v = this.anyExported(t.r, hit[1]); if (v) return { to: v, cross }; }
      return { cross };
    }
    return { cross: false };
  }

  private member(to: SymRef | { r: number; ns: string }, m: string | undefined): { s?: SymRef; exact: boolean } {
    if ('ns' in to) {
      const v = m ? this.exported(to.r, to.ns, m) : undefined;
      return { ...(v && !('ns' in v) ? { s: v } : {}), exact: true }; // a module of a module (`export * as x`): not followed
    }
    if (!m) return { s: to, exact: true };
    const hit = this.sym(to.r, to.file, `${to.s.n}.${m}`);
    if (hit) return { s: hit, exact: true };
    return { s: to, exact: false }; // inherited or dynamic: the class itself, less sure
  }

  private linkFile(r: number, file: string, rec: FileRec): void {
    const fk = k2(r, file);
    for (const i of rec.im ?? []) {
      const t = this.resolve(r, file, i.s);
      if (t?.file && t.r !== undefined) {
        push(this.imports, fk, { r: t.r, file: t.file });
        push(this.importedBy, k2(t.r, t.file), { r, file });
      } else if (t?.pkg) push(this.packages, fk, t.pkg);
    }
    for (const ref of rec.rf ?? []) this.linkRef(r, file, rec, ref);
  }

  private linkRef(r: number, file: string, rec: FileRec, ref: Ref): void {
    const from = ref.f ? this.sym(r, file, ref.f) ?? null : null;
    const t = this.target(r, file, rec, ref.b);
    if (!t.to) return;
    const m = this.member(t.to, ref.m);
    if (!m.s) return;
    if (from && symKey(from) === symKey(m.s)) return;
    const conf: Conf = ref.d || t.cross || !m.exact ? 'likely' : 'exact';
    this.links.push({ from, fromFile: { r, file }, to: m.s, k: ref.k, conf, line: ref.l });
  }

  // ---- routes ----

  private buildEndpoints(): void {
    this.repos.forEach((repo, r) => {
      const gp = Object.values(repo.files).find((f) => f.gp !== undefined)?.gp ?? '';
      // Express: which files mount which router files, under which path
      const mountedBy = new Map<string, { file: string; p: string }[]>();
      for (const [file, rec] of Object.entries(repo.files)) {
        for (const mt of rec.mt ?? []) {
          const imp = rec.im?.find((i) => i.b?.some(([l]) => l === mt.b));
          const t = imp ? this.resolve(r, file, imp.s) : null;
          if (t?.file && t.r === r) push(mountedBy, t.file, { file, p: mt.p });
        }
      }
      const memo = new Map<string, string[]>();
      const prefixes = (file: string, stack: Set<string>): string[] => {
        if (memo.has(file)) return memo.get(file)!;
        const ms = mountedBy.get(file);
        if (!ms || stack.has(file)) return [''];
        stack.add(file);
        const out = [...new Set(ms.flatMap((m) => prefixes(m.file, stack).map((p) => joinPath(p, m.p))))].slice(0, 4);
        stack.delete(file);
        memo.set(file, out);
        return out;
      };
      for (const [file, rec] of Object.entries(repo.files)) {
        for (const ep of rec.ep ?? []) {
          const handler = this.handlerOf(r, file, rec, ep);
          const paths = ep.m === 'MSG' || ep.m === 'EVENT' ? [ep.p] : ep.x ? [joinPath(gp, ep.p)] : prefixes(file, new Set()).map((p) => joinPath(p, ep.p));
          for (const path of paths) this.endpoints.push({ r, file, m: ep.m, path, l: ep.l, ...(handler ? { handler } : {}) });
        }
      }
    });
  }

  private handlerOf(r: number, file: string, rec: FileRec, ep: Ep): SymRef | undefined {
    if (ep.h) return this.sym(r, file, ep.h);
    if (!ep.hb) return undefined;
    const t = this.target(r, file, rec, ep.hb);
    return t.to ? this.member(t.to, ep.hm).s : undefined;
  }

  // ---- HTTP calls → routes ----

  /** Repos whose name a hint (host, env var, leading path segments) points at. */
  private hinted(texts: string[]): Set<number> {
    const words = texts.flatMap((t) => t.split(/[^A-Za-z0-9]+|(?<=[a-z])(?=[A-Z])/)).map((w) => w.toLowerCase()).filter((w) => w && !GENERIC.has(w));
    const keys = new Set<string>([...words.filter((w) => w.length >= 4), ...texts.map((t) => nameKey(t)).filter((k) => k.length >= 4)]);
    // adjacent words joined ("compliance" + "manager" → "compliancemanager")
    for (let i = 0; i + 1 < words.length; i++) keys.add(words[i]! + words[i + 1]!);
    const out = new Set<number>();
    this.repos.forEach((x, r) => {
      const rk = squash(x.meta.name);
      for (const k of keys) if (k.length >= 4 && rk.includes(k) && !GENERIC.has(k)) { out.add(r); break; }
    });
    return out;
  }

  private matchHttp(): void {
    const eps = this.endpoints.filter((e) => e.m !== 'MSG' && e.m !== 'EVENT').map((e) => ({ e, s: segs(e.path) }));
    this.repos.forEach((repo, r) => {
      for (const [file, rec] of Object.entries(repo.files)) {
        for (const call of rec.hc ?? []) {
          const c = segs(call.u);
          let best = -1;
          let hits: { e: Endpoint; score: number }[] = [];
          for (const { e, s } of eps) {
            if (e.r === r) continue;
            if (call.m !== '*' && e.m !== 'ALL' && e.m !== call.m) continue;
            if (!s.length || c.length < s.length) continue;
            const off = c.length - s.length;
            let stat = 0;
            let ok = true;
            for (let i = 0; i < s.length; i++) {
              const a = c[off + i]!, b = s[i]!;
              if (isParam(a) || isParam(b)) continue;
              if (a.toLowerCase() !== b.toLowerCase()) { ok = false; break; }
              stat++;
            }
            if (!ok || !stat || (off > 0 && stat < 2)) continue;
            const hint = this.hinted([call.h ?? '', ...c.slice(0, off)]);
            const score = stat * 2 - off * 0.25 + (hint.has(e.r) ? 5 : 0) + (off === 0 ? 1 : 0);
            if (score > best) { best = score; hits = [{ e, score }]; } else if (score === best) hits.push({ e, score });
          }
          if (!hits.length) continue;
          if (hits.length > 3) continue; // too many equally good routes: not even a guess
          const from = call.f ? this.sym(r, file, call.f) : undefined;
          this.http.push({ r, file, call, ...(from ? { from } : {}), to: hits.map((h) => h.e) });
        }
      }
    });
  }

  // ---- repo → repo ----

  /** The repo a k8s/compose name, image or host stands for, if exactly one fits. */
  repoByName(name: string): number | undefined {
    const k = nameKey(name);
    if (k.length < 3) return undefined;
    const keys = this.repos.map((x) => nameKey(x.meta.name));
    const exact = keys.findIndex((rk) => rk === k);
    if (exact >= 0) return exact;
    const near = keys.map((rk, r) => ({ rk, r })).filter(({ rk }) => (k.length >= 6 && rk.endsWith(k)) || (rk.length >= 6 && k.endsWith(rk)));
    if (near.length) return near.length === 1 ? near[0]!.r : undefined;
    // "scdo" for scd-orchestrator-service, also as an image tag ("…/services:scdo-1.0.0")
    const pre = sharedPrefix(this.repos.map((x) => x.meta.name));
    const short = [k, ...name.toLowerCase().split(/[:/]/).slice(1).map((t) => t.replace(/[-_.]?\d.*$/, ''))].filter((x) => x.length >= 2);
    const hits = new Set<number>();
    this.repos.forEach((x, r) => { const ab = abbreviations(x.meta.name.slice(pre.length)); if (short.some((s) => ab.includes(s))) hits.add(r); });
    return hits.size === 1 ? [...hits][0] : undefined;
  }

  private buildRepoEdges(): void {
    const add = (from: number, to: number, kind: RepoEdge['kind'], conf: Conf, via: string) => {
      if (from === to) return;
      const n = via === 'HTTP' ? 1 : 0;
      const e = this.repoEdges.find((x) => x.from === from && x.to === to && x.kind === kind);
      if (e) { e.n += n; if (!e.via.includes(via)) e.via.push(via); return; }
      this.repoEdges.push({ from, to, kind, n, conf, via: [via] });
    };
    this.repos.forEach((repo, r) => { for (const d of repo.meta.deps ?? []) { const t = this.byPkg.get(d); if (t !== undefined) add(r, t, 'depends', 'exact', 'package.json'); } });
    for (const h of this.http) for (const r of new Set(h.to.map((e) => e.r))) add(h.r, r, 'calls', 'guess', 'HTTP');
    this.repos.forEach((repo, r) => {
      for (const rec of Object.values(repo.files)) for (const y of rec.ya ?? []) {
        const owner = this.repoByName(y.n) ?? y.img?.map((i) => this.repoByName(i)).find((x) => x !== undefined);
        if (owner !== undefined && (y.k === 'Deployment' || y.k === 'StatefulSet' || y.k === 'CronJob' || y.k === 'Job' || y.k === 'DaemonSet' || y.k === 'compose')) add(r, owner, 'deploys', 'guess', y.k === 'compose' ? 'compose' : 'k8s');
        for (const host of y.hosts ?? []) { const t = this.repoByName(host); if (t !== undefined && owner !== undefined) add(owner, t, 'calls', 'guess', y.k === 'compose' ? 'compose env' : 'k8s env'); }
      }
    });
  }
}

function push<K, V>(m: Map<K, V[]>, k: K, v: V): void {
  const a = m.get(k);
  if (a) a.push(v); else m.set(k, [v]);
}
