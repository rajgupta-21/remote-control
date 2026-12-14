// Written notes: the user's own Markdown files in the vault, read into the knowledge graph.
// Reading only: nothing here creates, changes or deletes a file (writes live in another file).
// The graph on disk never stores notes; they are scanned on each request and merged in when the graph is read.
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join } from 'node:path';

import {
  KNOWLEDGE_EXPORT_DIR, KNOWLEDGE_NODES_MAX, KNOWLEDGE_NOTE_BYTES, KNOWLEDGE_NOTE_SUMMARY, KNOWLEDGE_PROJECT_MARKER,
} from './constants/index.ts';
import { safeName } from './knowledgevault.ts';
import { filterGraph, type KEdge, type KGraph, type KNode } from './knowledge.ts';

export type WrittenNote = {
  id: string; title: string; project: string; rel: string; abs: string; body: string; mtimeMs: number; size: number;
  personal: boolean; links: string[]; summary: string; createdAt: string; updatedAt: string; frontMatter: string;
};

// ---- parsing ----

const FRONT = /^---[ \t]*\r?\n[\s\S]*?\r?\n---[ \t]*(?:\r?\n|$)/;
const WIKI = /(!?)\[\[([^\[\]|\n]*)(?:\|([^\[\]\n]*))?\]\]/g;

/** The note title a wiki link points at: no `#heading` or `^block` part and no `.md`. Empty for embeds of non-note files (`![[a.png]]`). */
function wikiTarget(embed: string, raw: string): string {
  if (embed && !/\.md(?:[#^]|$)/i.test(raw)) return '';
  return raw.split(/[#^]/)[0].trim().replace(/\.md$/i, '').trim();
}

function frontValue(fm: string, key: string): string | undefined {
  const m = new RegExp(`^${key}:[ \\t]*(.+?)[ \\t]*$`, 'm').exec(fm);
  if (!m) return undefined;
  const v = m[1].replace(/^(["'])(.*)\1$/, '$2').trim();
  return Number.isNaN(Date.parse(v)) ? undefined : v;
}

function plain(body: string): string {
  return body
    .replace(WIKI, (_m, embed: string, raw: string, alias?: string) => (alias?.trim() || wikiTarget(embed, raw)))
    .replace(/!?\[([^\]\n]*)\]\([^)\n]*\)/g, '$1')
    .replace(/^[ \t]*>+/gm, '')
    .replace(/[#*`]/g, '')
    .replace(/\s+/g, ' ')
    .trim();
}

/** Splits a note into its front matter (kept exactly as found, so frontMatter + body is the original text), body, links and summary. */
export function parseNote(text: string): { frontMatter: string; body: string; links: string[]; summary: string; created?: string; updated?: string } {
  const frontMatter = FRONT.exec(text)?.[0] ?? '';
  const body = text.slice(frontMatter.length);
  const links: string[] = [];
  for (const m of body.matchAll(WIKI)) {
    const t = wikiTarget(m[1], m[2]);
    if (t && !links.includes(t)) links.push(t);
  }
  return {
    frontMatter, body, links, summary: plain(body).slice(0, KNOWLEDGE_NOTE_SUMMARY),
    created: frontValue(frontMatter, 'created'), updated: frontValue(frontMatter, 'updated'),
  };
}

/** True when the project folder holds a marker file saying `"personal": true`. */
export function isPersonal(vault: string, project: string): boolean {
  try {
    return JSON.parse(readFileSync(join(vault, project, KNOWLEDGE_PROJECT_MARKER), 'utf8'))?.personal === true;
  } catch { return false; }
}

// ---- scanning ----

const isSkipped = (name: string) => name.startsWith('.') || name === KNOWLEDGE_EXPORT_DIR;

function walk(dir: string, rel: string, out: string[]): void {
  let entries;
  try { entries = readdirSync(dir, { withFileTypes: true }); } catch { return; }
  for (const e of entries) {
    if (e.isDirectory()) { if (!isSkipped(e.name)) walk(join(dir, e.name), `${rel}${e.name}/`, out); }
    else if (e.isFile() && /\.md$/i.test(e.name)) out.push(`${rel}${e.name}`);
  }
}

/** Reads the vault's written notes. Files whose modified time and size are unchanged are not read again. */
export class NoteScanner {
  private cache = new Map<string, WrittenNote>();

  private vaultDir: () => string | null;

  constructor(vaultDir: () => string | null) { this.vaultDir = vaultDir; }

  scan(): WrittenNote[] {
    let vault: string | null;
    try { vault = this.vaultDir(); } catch { vault = null; }
    if (!vault) return [];
    const rels: string[] = [];
    let top;
    try { top = readdirSync(vault, { withFileTypes: true }); } catch { this.cache.clear(); return []; }
    for (const d of top) if (d.isDirectory() && !isSkipped(d.name)) walk(join(vault, d.name), `${d.name}/`, rels);
    rels.sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));

    const next = new Map<string, WrittenNote>();
    const personal = new Map<string, boolean>();
    for (const rel of rels.slice(0, KNOWLEDGE_NODES_MAX)) {
      const abs = join(vault, rel);
      let st;
      try { st = statSync(abs); } catch { continue; }
      const project = rel.slice(0, rel.indexOf('/'));
      if (!personal.has(project)) personal.set(project, isPersonal(vault, project));
      const old = this.cache.get(rel);
      let n: WrittenNote | undefined;
      if (old && old.abs === abs && old.mtimeMs === st.mtimeMs && old.size === st.size) n = old;
      else {
        let text: string;
        try { text = readFileSync(abs, 'utf8'); } catch { continue; }
        const big = st.size > KNOWLEDGE_NOTE_BYTES;
        const p = parseNote(big ? text.slice(0, KNOWLEDGE_NOTE_BYTES) : text);
        const file = rel.slice(rel.lastIndexOf('/') + 1);
        n = {
          id: `written:${rel}`, title: file.replace(/\.md$/i, ''), project, rel, abs, body: p.body, mtimeMs: st.mtimeMs, size: st.size,
          personal: false, links: big ? [] : p.links, summary: p.summary,
          createdAt: p.created ?? (st.birthtimeMs > 0 ? st.birthtime : st.mtime).toISOString(), updatedAt: p.updated ?? st.mtime.toISOString(),
          frontMatter: p.frontMatter,
        };
      }
      n = { ...n, personal: personal.get(project) ?? false };
      next.set(rel, n);
    }
    this.cache = next;
    return [...next.values()];
  }
}

// ---- merging into the graph ----

const lower = (s: string) => s.trim().toLowerCase();
const edgeKey = (e: KEdge) => `${e.from}\u0000${e.to}\u0000${e.kind}`;

/** A copy of [g] with written notes, ghosts and their `links` edges added; the stored graph is never changed. */
export function mergeNotes(g: KGraph, notes: WrittenNote[]): KGraph {
  let nodes = g.nodes.slice();
  let edges = g.edges.map((e) => ({ ...e }));

  // 1. a note replaces a decision with the same title in the same project: hide it and move its edges to the note
  const replaced = new Map<string, string>();
  for (const n of notes) {
    for (const d of g.nodes) {
      if (d.type === 'decision' && d.project === n.project && lower(safeName(d.label)) === lower(safeName(n.title)) && !replaced.has(d.id)) replaced.set(d.id, n.id);
    }
  }
  if (replaced.size) {
    nodes = nodes.filter((n) => !replaced.has(n.id));
    const seen = new Set<string>();
    edges = edges.flatMap((e) => {
      const r = { from: replaced.get(e.from) ?? e.from, to: replaced.get(e.to) ?? e.to, kind: e.kind };
      const k = edgeKey(r);
      if (r.from === r.to || seen.has(k)) return [];
      seen.add(k);
      return [r];
    });
  }

  // 2. the notes themselves
  const noteNodes: KNode[] = notes.map((n) => ({
    id: n.id, type: 'note', label: n.title, summary: n.summary, project: n.project, path: n.abs, createdAt: n.createdAt, updatedAt: n.updatedAt,
    ...(n.personal ? { personal: true } : {}),
  }));
  const byTitle = new Map<string, WrittenNote[]>();
  for (const n of notes) { const k = lower(n.title); byTitle.set(k, [...(byTitle.get(k) ?? []), n]); }
  const extracted = new Map<string, KNode[]>();
  for (const n of nodes) { const k = lower(n.label); extracted.set(k, [...(extracted.get(k) ?? []), n]); }

  // 3. links: same project title, any project title, extracted label (same project first), else a ghost
  const have = new Set(edges.map(edgeKey));
  const ghosts = new Map<string, KNode>();
  const add = (from: string, to: string) => {
    const e: KEdge = { from, to, kind: 'links' };
    if (from === to || have.has(edgeKey(e))) return;
    have.add(edgeKey(e));
    edges.push(e);
  };
  for (const n of notes) {
    for (const title of n.links) {
      const k = lower(title);
      const found = byTitle.get(k);
      const target = found?.find((x) => x.project === n.project)?.id ?? found?.[0]?.id
        ?? (extracted.get(k)?.find((x) => x.project === n.project) ?? extracted.get(k)?.[0])?.id;
      if (target) { add(n.id, target); continue; }
      const id = `ghost:${n.project}/${k}`;
      if (!ghosts.has(id)) ghosts.set(id, { id, type: 'note', label: title, project: n.project, ghost: true, createdAt: n.createdAt, updatedAt: n.updatedAt });
      add(n.id, id);
    }
    // topics are global and never hidden: a note with a topic's title links to it
    for (const t of extracted.get(lower(n.title)) ?? []) if (t.type === 'topic') add(n.id, t.id);
  }

  return { ...g, nodes: [...nodes, ...noteNodes, ...ghosts.values()], edges };
}

/** `filterGraph` plus the project's notes (already kept, as they carry the project) and other projects' notes joined to the project's own nodes by any edge. */
export function filterWithNotes(g: KGraph, project?: string): KGraph {
  const f = filterGraph(g, project);
  if (!project) return f;
  const keep = new Set(f.nodes.map((n) => n.id));
  const own = new Set(g.nodes.filter((n) => n.project === project).map((n) => n.id)); // global topics and other projects' nodes do not pull notes in
  const extra = new Map(g.nodes.filter((n) => n.type === 'note' && !n.ghost && !keep.has(n.id)).map((n) => [n.id, n]));
  const add = new Set<string>();
  for (const e of g.edges) { // any edge kind: an overriding note inherits its decision's edges
    if (own.has(e.from) && extra.has(e.to)) add.add(e.to);
    else if (own.has(e.to) && extra.has(e.from)) add.add(e.from);
  }
  if (!add.size) return f;
  for (const id of add) keep.add(id);
  return { ...f, nodes: g.nodes.filter((n) => keep.has(n.id)), edges: g.edges.filter((e) => keep.has(e.from) && keep.has(e.to)) };
}
