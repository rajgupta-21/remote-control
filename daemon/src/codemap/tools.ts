// The code map's tools for rc's sessions (code_overview, code_find, code_symbol, code_file, code_endpoints,
// code_index), served on the same MCP server as the note and board tools (see notesmcp.ts). Every answer is short
// text that ends with how fresh the map is, and says plainly when the map has no answer so the AI falls back to
// Grep/Read.
import { readFileSync } from 'node:fs';
import { basename, join, relative } from 'node:path';

import type { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { z } from 'zod';

import { CODEMAP_OUT_MAX } from '../constants/index.ts';
import type { CodeMap, Scope } from './index.ts';
import type { Conf, Endpoint, Link, Model, SymRef } from './model.ts';
import { sharedPrefix, squash, symKey } from './model.ts';

type Reply = { content: { type: 'text'; text: string }[]; isError?: true };
const ok = (text: string): Reply => ({ content: [{ type: 'text', text }] });
const fail = (text: string): Reply => ({ content: [{ type: 'text', text }], isError: true });

export const NO_ANSWER = 'Not in the code map — use Grep/Read.';
const STEER = 'Start here before Grep/Read/Glob for finding where things are, what calls what and how repos connect; '
  + 'read files only to see or change actual code, or when this map has no or uncertain answer.';

/** Caps an answer at CODEMAP_OUT_MAX characters, cutting at a line. */
export function cap(text: string, max = CODEMAP_OUT_MAX): string {
  if (text.length <= max) return text;
  const cut = text.lastIndexOf('\n', max - 60);
  return `${text.slice(0, cut > 0 ? cut : max - 60)}\n… (cut to keep this short: narrow the query)`;
}

// ---- search ----

/** Words of a name: camelCase, PascalCase, kebab, snake, dots and slashes split; lower case. */
export function words(s: string): string[] {
  return s.replace(/([a-z0-9])([A-Z])/g, '$1 $2').replace(/([A-Z]+)([A-Z][a-z])/g, '$1 $2').toLowerCase().split(/[^a-z0-9]+/).filter(Boolean);
}

/** How well [name] fits [q] (0: not at all). Exact > prefix > every word > squashed substring. */
export function nameScore(name: string, q: string): number {
  const n = squash(name), s = squash(q);
  if (!s) return 0;
  if (n === s) return 100;
  const leaf = squash(name.split(/[.#/]/).pop() ?? name);
  if (leaf === s) return 95;
  if (leaf.startsWith(s)) return 70;
  const qw = words(q), nw = words(name);
  if (qw.length && qw.every((w) => nw.some((x) => x.startsWith(w)))) return 50 + Math.min(qw.length, 5) * 3 - Math.min(nw.length - qw.length, 10);
  if (n.includes(s)) return 35;
  const hit = qw.filter((w) => w.length >= 3 && nw.some((x) => x.startsWith(w))).length;
  return qw.length >= 2 && hit * 2 >= qw.length ? 10 + hit * 4 : 0;
}

const TEST = /(^|\/)(test|tests|__tests__|spec|e2e)\/|\.(spec|test|e2e-spec)\.\w+$/;
type Hit = { score: number; line: string };

// ---- formatting ----

const KIND_NAMES = ['class', 'interface', 'type', 'enum', 'function', 'method', 'const', 'k8s', 'compose', 'playbook', 'endpoint', 'file', 'repo'] as const;
const confTag = (c: Conf) => (c === 'exact' ? '' : ` [${c}]`);
const where = (m: Model, x: SymRef) => `${m.show(x.r, x.file)}:${x.s.l}`;
const symLine = (m: Model, x: SymRef) => `${x.s.k} ${x.s.n} · ${where(m, x)}${x.s.sig ? ` · ${x.s.sig}` : ''}`;
const fromName = (m: Model, l: Link) => (l.from ? `${l.from.s.n} (${m.show(l.from.r, l.from.file)}:${l.line})` : `${m.show(l.fromFile.r, l.fromFile.file)}:${l.line} (module level)`);
const epName = (m: Model, e: Endpoint) => `${e.m} ${e.path}`;
const handlerOf = (m: Model, e: Endpoint) => (e.handler ? `${e.handler.s.n} (${where(m, e.handler)})` : `${m.show(e.r, e.file)}:${e.l}`);

/** Repo names without the prefix they all share ("axis-automation-"), when that helps. */
function shortNames(m: Model): { name: (r: number) => string; note: string } {
  const names = m.repos.map((x) => x.meta.name);
  const pre = sharedPrefix(names);
  return { name: (r) => (pre ? names[r]!.slice(pre.length) || names[r]! : names[r]!), note: pre ? ` (repo names below drop the shared prefix "${pre}")` : '' };
}

/** A repo in the scope by name (exact, then unique partial), or undefined. */
function pickRepo(m: Model, q: string | undefined): number | undefined | 'none' {
  if (!q?.trim()) return undefined;
  const exact = m.repos.findIndex((x) => x.meta.name === q.trim() || x.root === q.trim());
  if (exact >= 0) return exact;
  const s = squash(q);
  const hits = m.repos.map((x, r) => ({ r, n: squash(x.meta.name) })).filter((x) => x.n.includes(s));
  if (hits.length === 1) return hits[0]!.r;
  if (hits.length > 1) return hits.sort((a, b) => a.n.length - b.n.length)[0]!.r;
  return 'none';
}

// ---- answers ----

const top = (counts: Map<string, number>, n: number) => [...counts].sort((a, b) => b[1] - a[1]).slice(0, n).map(([k, c]) => `${k}${c > 1 ? ` (${c})` : ''}`).join(', ');
const bump = (m: Map<string, number>, k: string) => m.set(k, (m.get(k) ?? 0) + 1);

/** One repo in depth: what it is, its folders and hub files, and how it connects to the other repos of its workspace. */
export function repoOverview(m: Model, s: Scope, r: number): string {
  const x = m.repos[r]!;
  const out: string[] = [];
  const files = Object.keys(x.files);
  const eps = m.endpoints.filter((e) => e.r === r && e.m !== 'MSG' && e.m !== 'EVENT');
  const purpose = x.meta.readme ?? x.meta.desc;
  out.push(`Repo ${x.meta.name} (${x.root})${purpose ? `: ${purpose}` : ''}`);
  out.push([x.meta.stack.join(', '), `${files.length} files, ${m.syms.filter((y) => y.r === r).length} symbols, ${eps.length} endpoints`, x.meta.branch ? `branch ${x.meta.branch}` : ''].filter(Boolean).join(' · '));
  if (x.meta.entries.length) out.push(`Entry points: ${x.meta.entries.join(', ')}`);
  const dirs = new Map<string, number>();
  for (const f of files) { const parts = f.split('/'); bump(dirs, parts.length === 1 ? '.' : parts.slice(0, parts[0] === 'src' && parts.length > 2 ? 2 : 1).join('/')); }
  out.push(`Folders: ${top(dirs, 12)}`);
  const hubs = new Map<string, number>();
  for (const [k, v] of m.importedBy) { const [rr, f] = k.split('\u0000'); if (Number(rr) === r) hubs.set(f!, new Set(v.filter((i) => i.r === r).map((i) => i.file)).size); }
  for (const [k, n] of hubs) if (!n) hubs.delete(k);
  if (hubs.size) out.push(`Most imported inside: ${top(hubs, 8)}`);
  if (eps.length) {
    const groups = new Map<string, number>();
    for (const e of eps) bump(groups, e.path.split('/').filter((p) => p && !p.startsWith(':')).slice(0, 4).join('/'));
    out.push(`Endpoints by path: ${top(groups, 10)} (code_endpoints lists them)`);
  }
  if (m.repos.length > 1) {
    const { name, note } = shortNames(m);
    const usesFrom = new Map<number, Map<string, number>>();
    const usedBy = new Map<number, number>();
    const usedSyms = new Map<string, number>();
    for (const l of m.links) {
      if (l.fromFile.r === r && l.to.r !== r) { const c = usesFrom.get(l.to.r) ?? new Map(); bump(c, l.to.s.n); usesFrom.set(l.to.r, c); }
      if (l.to.r === r && l.fromFile.r !== r) { usedBy.set(l.fromFile.r, (usedBy.get(l.fromFile.r) ?? 0) + 1); bump(usedSyms, l.to.s.n); }
    }
    out.push(`Connections${note}:`);
    for (const [t, c] of usesFrom) out.push(`- uses ${name(t)}: ${top(c, 10)}`);
    const callsOut = new Map<number, Map<string, number>>();
    for (const h of m.http) if (h.r === r) for (const e of h.to) { const c = callsOut.get(e.r) ?? new Map(); bump(c, `${e.m} ${e.path}`); callsOut.set(e.r, c); }
    for (const [t, c] of callsOut) out.push(`- calls ${name(t)} over HTTP [guess]: ${top(c, 6)}`);
    const unmatched = m.http.length ? Object.values(x.files).reduce((n, f) => n + (f.hc?.length ?? 0), 0) - m.http.filter((h) => h.r === r).length : 0;
    if (unmatched > 0) out.push(`- ${unmatched} more HTTP call(s) that match no route in these repos (external services, or URLs the map can't read)`);
    if (usedBy.size) out.push(`- used by ${usedBy.size} repo(s): ${[...usedBy].sort((a, b) => b[1] - a[1]).map(([f, n]) => `${name(f)} (${n})`).join(', ')}; most used: ${top(usedSyms, 8)}`);
    const callsIn = new Map<number, number>();
    for (const h of m.http) if (h.r !== r && h.to.some((e) => e.r === r)) callsIn.set(h.r, (callsIn.get(h.r) ?? 0) + 1);
    if (callsIn.size) out.push(`- called over HTTP by [guess]: ${[...callsIn].map(([f, n]) => `${name(f)} (${n})`).join(', ')}`);
    for (const e of m.repoEdges) if (e.kind === 'deploys' && e.to === r) out.push(`- deployed by ${name(e.from)} [guess]`);
    if (!usesFrom.size && !callsOut.size && !usedBy.size && !callsIn.size) out.push('- none found (no imports from sibling packages, matched HTTP calls or k8s references)');
    out.push(`Other repos here: ${m.repos.map((_, i) => i).filter((i) => i !== r).map(name).join(', ')}. code_overview with path "${s.root}" maps them all.`);
  }
  return out.join('\n');
}

export function overview(m: Model, s: Scope): string {
  const { name, note } = shortNames(m);
  const out: string[] = [];
  const endpointsOf = (r: number) => m.endpoints.filter((e) => e.r === r && e.m !== 'MSG' && e.m !== 'EVENT').length;
  const symsOf = (r: number) => m.syms.filter((x) => x.r === r).length;
  if (s.kind === 'workspace') out.push(`Workspace ${basename(s.root)} (${s.root}): ${m.repos.length} repos${note}.`);
  m.repos.forEach((x, r) => {
    const files = Object.keys(x.files).length;
    const eps = endpointsOf(r);
    const purpose = x.meta.readme ?? x.meta.desc;
    const bits = [
      purpose ? purpose.slice(0, 90) : '',
      x.meta.stack.slice(0, 4).join(', '),
      `${files} files, ${symsOf(r)} symbols${eps ? `, ${eps} endpoints` : ''}`,
      x.meta.entries.length ? `entry ${x.meta.entries.slice(0, 2).join(', ')}` : '',
      x.meta.branch ? `branch ${x.meta.branch}` : '',
    ].filter(Boolean);
    out.push(`- ${s.kind === 'workspace' ? name(r) : x.meta.name}${x.root === s.focus ? ' (this session)' : ''}: ${bits.join(' · ')}`);
  });
  const deps = m.repoEdges;
  if (deps.length) {
    out.push('Connections (A → B: A uses B; [guess] = matched by URL path or k8s name, check before relying on it):');
    // a repo many others depend on is listed once
    const used = new Map<number, number[]>();
    for (const e of deps) if (e.kind === 'depends') { const a = used.get(e.to) ?? []; a.push(e.from); used.set(e.to, a); }
    const popular = new Set([...used].filter(([, a]) => a.length >= 4).map(([t]) => t));
    for (const t of popular) out.push(`- ${used.get(t)!.length} repos → ${name(t)} (package): ${used.get(t)!.map(name).join(', ')}`);
    const byFrom = new Map<number, string[]>();
    const deploys = new Map<number, Set<string>>();
    for (const e of deps) {
      if (e.kind === 'depends' && popular.has(e.to)) continue;
      if (e.kind === 'deploys') { const a = deploys.get(e.from) ?? new Set(); a.add(name(e.to)); deploys.set(e.from, a); continue; }
      const a = byFrom.get(e.from) ?? [];
      const via = e.kind === 'depends' ? 'package' : e.via.map((v) => (v === 'HTTP' && e.n > 1 ? `HTTP ×${e.n}` : v)).join(', ');
      a.push(`${name(e.to)} (${via})${confTag(e.conf)}`);
      byFrom.set(e.from, a);
    }
    for (const [f, a] of byFrom) out.push(`- ${name(f)} → ${a.join(', ')}`);
    for (const [f, a] of deploys) out.push(`- ${name(f)} deploys [guess, by k8s/compose name]: ${[...a].join(', ')}`);
  } else if (m.repos.length > 1) out.push('No connections between these repos found (no shared packages, matched HTTP calls or k8s references).');
  const eps = m.endpoints.filter((e) => e.m !== 'MSG' && e.m !== 'EVENT').length;
  if (eps) out.push(`${eps} HTTP endpoints in all; code_endpoints lists them with their handlers and callers.`);
  return out.join('\n');
}

export function find(m: Model, q: string, kind?: string, repo?: number, focus?: number, limit = 20): string {
  const hits: Hit[] = [];
  const bonus = (r: number, file: string, exported?: boolean) => (r === focus ? 4 : 0) + (exported ? 5 : 0) - (TEST.test(file) ? 20 : 0);
  const want = (k: string) => !kind || kind === k;
  if (!kind || (kind !== 'endpoint' && kind !== 'file' && kind !== 'repo')) {
    const qw = words(q).filter((w) => w.length >= 3);
    const dirHit = new Map<string, boolean>();
    /** Weak matches: a folder of the file, or the doc comment, has the words. */
    const weak = (x: SymRef) => {
      const dir = x.file.slice(0, x.file.lastIndexOf('/') + 1);
      let d = dirHit.get(`${x.r}/${dir}`);
      if (d === undefined) { d = dir.split('/').some((seg) => seg && nameScore(seg, q) >= 50); dirHit.set(`${x.r}/${dir}`, d); }
      if (d && x.s.x) return 20;
      const doc = x.s.doc?.toLowerCase();
      return doc && qw.length && qw.every((w) => doc.includes(w)) ? 15 : 0;
    };
    for (const x of m.syms) {
      if ((repo !== undefined && x.r !== repo) || !want(x.s.k)) continue;
      const sc = nameScore(x.s.n, q) || weak(x);
      const kindBonus = x.s.k === 'class' || x.s.k === 'interface' ? 3 : x.s.k === 'k8s' || x.s.k === 'compose' || x.s.k === 'playbook' ? -8 : 0;
      if (sc) hits.push({ score: sc + bonus(x.r, x.file, !!x.s.x) + kindBonus, line: symLine(m, x) });
    }
  }
  if (want('endpoint')) {
    for (const e of m.endpoints) {
      if (repo !== undefined && e.r !== repo) continue;
      const qs = q.trim().toLowerCase();
      const sc = Math.max(e.path.toLowerCase() === qs ? 100 : 0, e.path.toLowerCase().includes(qs) ? 60 : 0, nameScore(e.path, q) * 0.8, e.handler ? nameScore(e.handler.s.n, q) * 0.7 : 0);
      if (sc) hits.push({ score: sc + bonus(e.r, e.file, true), line: `endpoint ${epName(m, e)} → ${handlerOf(m, e)}` });
    }
  }
  if (want('file')) {
    m.repos.forEach((x, r) => {
      if (repo !== undefined && r !== repo) return;
      for (const f of Object.keys(x.files)) {
        const sc = Math.max(nameScore(basename(f).replace(/\.\w+$/, ''), q), basename(f).toLowerCase() === q.trim().toLowerCase() ? 100 : 0);
        if (sc >= 50) hits.push({ score: sc * 0.9 + bonus(r, f), line: `file ${m.show(r, f)}${x.files[f]!.sy?.length ? ` (${x.files[f]!.sy!.length} symbols)` : ''}` });
      }
    });
  }
  if (want('repo')) {
    m.repos.forEach((x, r) => {
      if (repo !== undefined && r !== repo) return;
      const sc = Math.max(nameScore(x.meta.name, q), squash(q).length >= 4 && squash(x.meta.name).includes(squash(q)) ? 80 : 0);
      if (sc) hits.push({ score: sc + 10, line: `repo ${x.meta.name} · ${relative(m.base, x.root) || '.'}${x.meta.readme ? ` · ${x.meta.readme.slice(0, 80)}` : ''}` });
    });
  }
  if (!hits.length) return `Nothing in the code map is named like "${q}"${kind ? ` (kind ${kind})` : ''}. ${NO_ANSWER}`;
  hits.sort((a, b) => b.score - a.score || a.line.length - b.line.length);
  const top = hits.slice(0, limit);
  return [`${hits.length} match${hits.length === 1 ? '' : 'es'} for "${q}"${hits.length > limit ? ` (best ${limit})` : ''}:`, ...top.map((h) => `- ${h.line}`)].join('\n');
}

/** Symbols called [name] (full `Class.method` or last part), best first. */
function lookup(m: Model, name: string): SymRef[] {
  const q = name.trim();
  const lower = q.toLowerCase();
  let hits = m.syms.filter((x) => x.s.n === q);
  if (!hits.length) hits = m.syms.filter((x) => x.s.n.toLowerCase() === lower || x.s.n.split('.').pop()!.toLowerCase() === lower);
  const rank = (x: SymRef) => (x.s.x ? 0 : 2) + (TEST.test(x.file) ? 4 : 0) + (x.s.k === 'method' ? 1 : 0);
  return hits.sort((a, b) => rank(a) - rank(b) || a.file.length - b.file.length);
}

/** `path#Name` (as shown by the other tools) → the symbol. */
function byId(m: Model, id: string): SymRef | undefined {
  const at = id.lastIndexOf('#');
  if (at < 0) return undefined;
  const path = id.slice(0, at).replace(/:\d+$/, ''), name = id.slice(at + 1);
  return m.syms.find((x) => x.s.n === name && (m.show(x.r, x.file) === path || x.file === path));
}

function excerpt(m: Model, x: SymRef): string[] {
  const n = x.s.e - x.s.l + 1;
  if (n > 15 || x.s.k === 'k8s' || x.s.k === 'playbook') return [];
  try {
    const lines = readFileSync(join(m.repos[x.r]!.root, x.file), 'utf8').split('\n').slice(x.s.l - 1, x.s.e);
    if (lines.join('\n').length > 1_200) return [];
    return ['Code:', '```', ...lines, '```'];
  } catch { return []; }
}

const list = <T>(xs: T[], max: number, f: (x: T) => string) => [...xs.slice(0, max).map((x) => `- ${f(x)}`), ...(xs.length > max ? [`- … and ${xs.length - max} more`] : [])];

export function symbol(m: Model, o: { name?: string; id?: string }): string {
  const cands = o.id ? [byId(m, o.id)].filter((x): x is SymRef => !!x) : lookup(m, o.name ?? '');
  if (!cands.length) {
    const q = o.name ?? o.id?.split('#').pop() ?? '';
    const near = q ? find(m, q, undefined, undefined, undefined, 5) : '';
    return `No symbol called "${o.name ?? o.id}" in the code map.${near && !near.startsWith('Nothing') ? `\nClosest names:\n${near.split('\n').slice(1).join('\n')}` : ''}\n${NO_ANSWER}`;
  }
  const x = cands[0]!;
  const out = [`${x.s.k} ${x.s.n}${x.s.x ? ' (exported)' : ''} · ${m.show(x.r, x.file)}:${x.s.l}-${x.s.e} · repo ${m.repos[x.r]!.meta.name}`];
  if (x.s.sig) out.push(`Signature: ${x.s.sig}`);
  if (x.s.doc) out.push(`Doc: ${x.s.doc}`);
  const routes = m.endpoints.filter((e) => e.handler && symKey(e.handler) === symKey(x));
  if (routes.length) out.push(`Handles: ${routes.map((e) => epName(m, e)).join(', ')}`);
  if (x.s.k === 'class' || x.s.k === 'const') {
    const members = m.syms.filter((y) => y.r === x.r && y.file === x.file && y.s.n.startsWith(`${x.s.n}.`));
    if (members.length) out.push('Members:', ...list(members, 25, (y) => `${y.s.n.slice(x.s.n.length + 1)} (line ${y.s.l})${y.s.sig ? ` · ${y.s.sig}` : ''}`));
  }
  out.push(...excerpt(m, x));
  // callers: of the symbol itself and, for a class, of its members
  const own = (y: SymRef) => symKey(y) === symKey(x) || (y.r === x.r && y.file === x.file && y.s.n.startsWith(`${x.s.n}.`));
  const callers = m.links.filter((l) => own(l.to) && !(l.from && own(l.from)));
  const uniq = (ls: Link[], key: (l: Link) => string) => { const seen = new Set<string>(); return ls.filter((l) => { const k = key(l); if (seen.has(k)) return false; seen.add(k); return true; }); };
  const cs = uniq(callers, (l) => `${l.from ? symKey(l.from) : `${l.fromFile.r}/${l.fromFile.file}`}`).sort((a, b) => (a.k === 'c' ? 0 : 1) - (b.k === 'c' ? 0 : 1));
  out.push(cs.length ? `Used by (${cs.length}):` : 'Used by: nothing the map can see (dynamic use, DI tokens or string names are invisible to it).');
  out.push(...list(cs, 15, (l) => `${fromName(m, l)}${l.k === 'c' ? ' calls' : ' uses'} ${l.to.s.n === x.s.n ? 'it' : l.to.s.n}${confTag(l.conf)}`));
  const callees = uniq(m.callees(x), (l) => symKey(l.to));
  if (callees.length) out.push(`Uses (${callees.length}):`, ...list(callees, 15, (l) => `${l.to.s.n} (${where(m, l.to)})${confTag(l.conf)}`));
  const calls = m.http.filter((h) => h.from && symKey(h.from) === symKey(x));
  if (calls.length) out.push('HTTP calls:', ...list(calls, 8, (h) => `${h.call.m} ${h.call.u} → ${h.to.map((e) => `${m.repos[e.r]!.meta.name} ${handlerOf(m, e)}`).join(' | ')} [guess]`));
  const files = new Set(cs.map((l) => `${m.show(l.fromFile.r, l.fromFile.file)}`));
  if (files.size) out.push(`In ${files.size} file(s); ${[...new Set(cs.map((l) => l.fromFile.r))].length} repo(s).`);
  if (cands.length > 1) out.push(`Also called "${o.name}": ${cands.slice(1, 6).map((y) => `${y.s.k} ${where(m, y)}`).join(', ')}${cands.length > 6 ? ` and ${cands.length - 6} more` : ''} (pass id "path#Name" to pick one).`);
  out.push('Confidence: plain = followed through imports; [likely] = through constructor injection, a sibling package or an inherited member.');
  return out.join('\n');
}

/** A file the path names: as shown (`repo/src/x.ts`), repo-relative, or absolute. */
function fileOf(m: Model, p: string): { r: number; file: string } | undefined {
  const t = p.trim().replace(/^\.\//, '').replace(/:\d+$/, '');
  for (let r = 0; r < m.repos.length; r++) {
    const x = m.repos[r]!;
    const rel = t.startsWith('/') ? relative(x.root, t) : t;
    if (x.files[rel]) return { r, file: rel };
    const shown = Object.keys(x.files).find((f) => m.show(r, f) === t);
    if (shown) return { r, file: shown };
  }
  const tail = Object.entries(m.repos).flatMap(([r, x]) => Object.keys(x.files).filter((f) => f.endsWith(t)).map((f) => ({ r: Number(r), file: f })));
  return tail.length === 1 ? tail[0] : undefined;
}

export function file(m: Model, p: string): string {
  const f = fileOf(m, p);
  if (!f) return `No file "${p}" in the code map (it covers git-tracked source files, without vendored, generated, large or binary ones). ${NO_ANSWER}`;
  const rec = m.repos[f.r]!.files[f.file]!;
  const out = [`${m.show(f.r, f.file)} · ${rec.g === 'ts' ? 'TypeScript/JavaScript' : rec.g === 'py' ? 'Python' : rec.g === 'yaml' ? 'YAML' : 'not parsed (no outline for this kind of file)'}${rec.big ? ' · too large to parse' : ''}${rec.err ? ' · could not be parsed' : ''}`];
  const sy = rec.sy ?? [];
  const short = (t: string) => (t.length > 110 ? `${t.slice(0, 109)}…` : t);
  if (sy.length) out.push('Outline:', ...list(sy, 60, (s) => `${s.l}-${s.e} ${s.k} ${s.n}${s.x ? ' (exported)' : ''}${s.sig && s.k !== 'method' ? ` · ${short(s.sig)}` : ''}`));
  else if (rec.g !== 'other') out.push('No declarations found.');
  const eps = m.endpoints.filter((e) => e.r === f.r && e.file === f.file);
  if (eps.length) out.push('Routes:', ...list(eps, 30, (e) => `${epName(m, e)} → ${e.handler ? e.handler.s.n : `line ${e.l}`}`));
  const hc = (rec.hc ?? []);
  if (hc.length) {
    const matched = new Map(m.http.filter((h) => h.r === f.r && h.file === f.file).map((h) => [h.call, h]));
    out.push('HTTP calls:', ...list(hc, 20, (c) => `${c.m} ${c.u} (line ${c.l})${matched.get(c) ? ` → ${matched.get(c)!.to.map((e) => `${m.repos[e.r]!.meta.name} ${epName(m, e)}`).join(' | ')} [guess]` : ''}`));
  }
  const key = `${f.r}\u0000${f.file}`;
  const imps = m.imports.get(key) ?? [];
  const pkgs = [...new Set(m.packages.get(key) ?? [])];
  if (imps.length || pkgs.length) out.push(`Imports: ${[...new Set(imps.map((i) => m.show(i.r, i.file)))].join(', ') || 'no local files'}${pkgs.length ? `; packages: ${pkgs.join(', ')}` : ''}`);
  const by = [...new Set((m.importedBy.get(key) ?? []).map((i) => m.show(i.r, i.file)))];
  out.push(by.length ? `Imported by (${by.length}): ${by.slice(0, 20).join(', ')}${by.length > 20 ? ` and ${by.length - 20} more` : ''}` : 'Imported by: no file the map can see.');
  return out.join('\n');
}

export function endpoints(m: Model, o: { repo?: number; query?: string }): string {
  let eps = m.endpoints.filter((e) => o.repo === undefined || e.r === o.repo);
  if (o.query?.trim()) {
    const q = o.query.trim().toLowerCase();
    eps = eps.filter((e) => e.path.toLowerCase().includes(q) || `${e.m} ${e.path}`.toLowerCase().includes(q) || nameScore(e.path, q) >= 50 || (e.handler && nameScore(e.handler.s.n, q) >= 50) || squash(m.repos[e.r]!.meta.name).includes(squash(q)));
  }
  if (!eps.length) return `No HTTP endpoints${o.query ? ` matching "${o.query}"` : ''}${o.repo !== undefined ? ` in ${m.repos[o.repo]!.meta.name}` : ''} in the code map (it reads NestJS decorators, Express router.get/post/… and Flask/FastAPI decorators). ${NO_ANSWER}`;
  const callers = new Map<Endpoint, string[]>();
  for (const h of m.http) for (const e of h.to) {
    const a = callers.get(e) ?? [];
    a.push(`${h.from ? h.from.s.n : 'module'} (${m.show(h.r, h.file)}:${h.call.l})`);
    callers.set(e, a);
  }
  const out: string[] = [];
  const byRepo = new Map<number, Endpoint[]>();
  for (const e of eps) { const a = byRepo.get(e.r) ?? []; a.push(e); byRepo.set(e.r, a); }
  let shown = 0;
  for (const [r, list] of byRepo) {
    out.push(`${m.repos[r]!.meta.name} (${list.length} endpoints; paths below are inside ${relative(m.base, m.repos[r]!.root) || 'this repo'}):`);
    for (const e of list) {
      if (shown >= 60) break;
      shown++;
      const c = callers.get(e) ?? [];
      // under the repo's heading, files are repo-relative
      const h = e.handler ? `${e.handler.s.n} (${e.handler.file}:${e.handler.s.l})` : `${e.file}:${e.l}`;
      out.push(`- ${epName(m, e)} → ${h}${c.length ? `\n  called from: ${c.slice(0, 3).join('; ')}${c.length > 3 ? ` and ${c.length - 3} more` : ''} [guess]` : ''}`);
    }
  }
  if (eps.length > shown) out.push(`… ${eps.length - shown} more; narrow with repo or query.`);
  out.push('Callers are matched by URL path and service-name hints, so they are guesses; calls built from variables are not seen.');
  return out.join('\n');
}

// ---- the tools ----

export function registerCodeTools(s: McpServer, caller: { cwd: string }, map: CodeMap): void {
  /** Runs [fn] on the scope of [path] (default the session folder) after a bounded freshness check. */
  const query = async (path: string | undefined, fn: (m: Model, sc: Scope) => string): Promise<Reply> => {
    try {
      const target = map.pathFor(path, caller.cwd);
      const sc = map.scope(target);
      if (!sc) return ok(`No code map for ${target}: it is not a git repo or a folder of git repos inside the home folder. ${NO_ANSWER}`);
      const f = await map.freshen(sc);
      const m = map.model(sc);
      const line = map.freshLine(sc, f);
      if (!m) return ok(`The code map for ${sc.root} is still being built. ${NO_ANSWER}\n${line}`);
      return ok(`${cap(fn(m, sc))}\n${line}`);
    } catch (e) { return fail((e as Error).message); }
  };
  const repoArg = z.string().optional().describe('Repo name (or part of it) to limit to');
  const pathArg = z.string().optional().describe("A repo or workspace folder (absolute, ~/…, or relative to the session's folder); default the session's folder");

  s.registerTool('code_overview', {
    description: `Map of a workspace (each repo's purpose, stack, size, endpoints, entry points, and how repos depend on and call each other) or of one repo (folders, hub files, endpoints, what it uses from and gives to the other repos). ${STEER}`,
    inputSchema: { path: pathArg },
  }, async (a) => query(a.path, (m, sc) => {
    const focus = sc.kind === 'repo' ? 0 : sc.focus ? m.repos.findIndex((x) => x.root === sc.focus) : -1;
    return focus >= 0 ? repoOverview(m, sc, focus) : overview(m, sc);
  }));

  s.registerTool('code_find', {
    description: `Finds symbols (classes, functions, methods, types, consts), HTTP endpoints, files and repos by name; understands camelCase, kebab-case and partial words. Returns kind, name, file:line and signature. ${STEER}`,
    inputSchema: {
      query: z.string().describe('A name or words, e.g. "ReleaseRadar", "auth guard", "/api/v1/releases"'),
      kind: z.enum(KIND_NAMES).optional().describe('Only this kind'),
      repo: repoArg,
      path: pathArg,
    },
  }, async (a) => query(a.path, (m, sc) => {
    const r = pickRepo(m, a.repo);
    if (r === 'none') return `No repo called "${a.repo}" here. Repos: ${m.repos.map((x) => x.meta.name).join(', ')}`;
    const focus = sc.focus ? m.repos.findIndex((x) => x.root === sc.focus) : undefined;
    return find(m, a.query, a.kind, r, focus);
  }));

  s.registerTool('code_symbol', {
    description: `One symbol in depth: signature, doc comment, location, a short excerpt when small, members, what uses it (callers, across repos), what it uses, the routes it handles and the HTTP calls it makes, each with how sure the map is. ${STEER}`,
    inputSchema: {
      name: z.string().optional().describe('Symbol name: "AuthService", "AuthService.login" or "login"'),
      id: z.string().optional().describe('"path#Name" as shown by code_find / code_file, to pick one of several'),
      path: pathArg,
    },
  }, async (a) => {
    if (!a.name?.trim() && !a.id?.trim()) return fail('Give a name or an id.');
    return query(a.path, (m) => symbol(m, { ...(a.name ? { name: a.name } : {}), ...(a.id ? { id: a.id } : {}) }));
  });

  s.registerTool('code_file', {
    description: `Outline of one file: its symbols with line ranges, routes, HTTP calls, the files it imports and the files that import it. ${STEER}`,
    inputSchema: { file: z.string().describe('File path: as shown by the other code tools, repo-relative, or absolute'), path: pathArg },
  }, async (a) => query(a.path, (m) => file(m, a.file)));

  s.registerTool('code_endpoints', {
    description: `HTTP endpoints (NestJS, Express, Flask/FastAPI) with full paths, their handlers, and the code in other services that calls them. ${STEER}`,
    inputSchema: { repo: repoArg, query: z.string().optional().describe('Part of a path, handler or repo name, e.g. "releases"'), path: pathArg },
  }, async (a) => query(a.path, (m) => {
    const r = pickRepo(m, a.repo);
    if (r === 'none') return `No repo called "${a.repo}" here. Repos: ${m.repos.map((x) => x.meta.name).join(', ')}`;
    return endpoints(m, { ...(r !== undefined ? { repo: r } : {}), ...(a.query ? { query: a.query } : {}) });
  }));

  s.registerTool('code_index', {
    description: 'Builds or updates the code map of a folder inside the home folder: a git repo, or a folder of git repos (a workspace). '
      + 'Use it to get a map of a repo you have never worked in, then use code_overview. Local and quick; no AI involved. '
      + 'Folders where sessions run are indexed automatically.',
    inputSchema: { path: z.string().describe('The folder (absolute, ~/…, or relative to the session folder)') },
  }, async (a) => {
    try {
      const target = map.pathFor(a.path, caller.cwd);
      const r = await map.index(target);
      const m = map.model(r.scope);
      const files = m ? m.repos.reduce((n, x) => n + Object.keys(x.files).length, 0) : 0;
      const syms = m?.syms.length ?? 0;
      const pending = r.scope.repos.length - r.done;
      return ok(`${pending ? `Indexed ${r.done} of ${r.scope.repos.length} repos so far (the rest continue in the background)` : `Indexed ${r.scope.repos.length} repo${r.scope.repos.length === 1 ? '' : 's'}`} in ${r.scope.root}: ${files} files, ${syms} symbols, ${m?.endpoints.length ?? 0} endpoints (${(r.ms / 1000).toFixed(1)} s). Use code_overview next.`);
    } catch (e) { return fail(`Can't index ${a.path}: ${(e as Error).message}.`); }
  });
}
