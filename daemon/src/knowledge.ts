// The knowledge graph: chats, code, designs and project notes from every project, stored on this computer.
// The daemon owns the graph and the phone only draws it. Work runs as jobs, one at a time and off the request
// path. Claude is only asked (to find a chat's ideas) when the user turned the graph on and kept "chats" on.
import { createHash, randomBytes } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, rmSync, rmdirSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { basename, dirname, isAbsolute, join, relative, resolve, sep } from 'node:path';

import { listArtifacts } from './artifacts.ts';
import { Boards } from './boards.ts';
import { BadRequest, ConflictError, NotFound } from './errors.ts';
import { readStore, storePath, writeStore } from './store.ts';
import { clip } from './text.ts';
import { parseFile, resolveImports } from './knowledgecode.ts';
import {
  compactTranscript, extractionPrompt, findClaudeFile, messageCount, parseExtraction, readLogEvents, scanLogs, transcriptFromClaude, transcriptFromEvents,
  type Extraction, type LogInfo, type Transcript,
} from './knowledgechat.ts';
import { filterWithNotes, isPersonal, mergeNotes, NoteScanner, parseNote, type WrittenNote } from './knowledgenotes.ts';
import {
  assertWritable, createProject, deleteNote, listProjects, noteFile, pruneTrash, readNote, renameNote, saveNote,
} from './knowledgenotewrite.ts';
import { writeVault } from './knowledgevault.ts';
import type { SavedSession } from './types/index.ts';
import type { RepoGraph } from './codemap/index.ts';
import {
  KNOWLEDGE_AFTER_CHAT_GAP_MS, KNOWLEDGE_AFTER_CHAT_IDLE_MS, KNOWLEDGE_AI_TIMEOUT_MS, KNOWLEDGE_CODE_FILES_MAX, KNOWLEDGE_DAILY_CHECK_MS, KNOWLEDGE_DAILY_MS,
  KNOWLEDGE_DEFAULT_VAULT, KNOWLEDGE_DIRNAME, KNOWLEDGE_EXPORT_DIR, KNOWLEDGE_VAULT_MANIFEST, KNOWLEDGE_EDGES_MAX, KNOWLEDGE_JOB_KEEP_MS, KNOWLEDGE_LABEL_MAX, KNOWLEDGE_MEMORY_MAX, KNOWLEDGE_MEMORY_NOTES,
  KNOWLEDGE_NODES_MAX, KNOWLEDGE_NOTE_BYTES, KNOWLEDGE_NOTES_MAX, KNOWLEDGE_REBUILD_SESSIONS, KNOWLEDGE_SUMMARY_MAX,
} from './constants/index.ts';

// ---- types (the protocol contract) ----

/** `repo`: a git repo of a mapped project (code map); only sent when the app asks for `repos`. */
export type KType = 'chat' | 'code' | 'decision' | 'topic' | 'design' | 'note' | 'repo';
export type KNode = {
  id: string; type: KType; label: string; summary?: string; project?: string; cwd?: string; path?: string; symbols?: string[];
  sessionId?: string; artifactId?: string; boardId?: string; createdAt: string; updatedAt: string;
  personal?: boolean; ghost?: boolean;
};
/** depends (package.json), calls (HTTP or k8s env, a guess), deploys (k8s/compose, a guess): between repo nodes. */
export type EdgeKind = 'touched' | 'decided' | 'about' | 'imports' | 'made' | 'contains' | 'related' | 'links' | 'depends' | 'calls' | 'deploys';
export type KEdge = { from: string; to: string; kind: EdgeKind };
export type KGraph = { nodes: KNode[]; edges: KEdge[]; builtAt?: string };
/** One remembered thing for a new session (see memory.ts). */
export type MemoryNote = { title: string; text: string; from: 'note' | 'decision' };
export type KSettings = {
  enabled: boolean; chats: boolean; code: boolean; designs: boolean; projectNotes: boolean;
  update: 'manual' | 'after_chat' | 'daily'; memory: boolean; vault: { enabled: boolean; path: string };
};
export type JobState = 'running' | 'ready' | 'committed' | 'discarded' | 'failed';
export type Step = { label: string; state: 'done' | 'running' | 'skipped' | 'failed'; detail?: string };
export type Counts = { newNodes: number; newEdges: number; updatedNodes: number };
export type Proposal = { nodes: KNode[]; edges: KEdge[] } & Counts;
export type JobView = { state: JobState; steps: Step[]; proposal?: Proposal; error?: string };

export const DEFAULT_SETTINGS: KSettings = {
  enabled: false, chats: true, code: true, designs: true, projectNotes: false, update: 'manual', memory: false,
  vault: { enabled: false, path: KNOWLEDGE_DEFAULT_VAULT },
};
const UPDATES = ['manual', 'after_chat', 'daily'] as const;

// ---- settings ----

const insideDir = (root: string, p: string) => { const r = relative(root, p); return !!r && !r.startsWith('..') && !isAbsolute(r) && r.split(sep)[0] !== '..'; };

/** The vault folder for a settings path: `~` expanded, absolute, and inside [home] (also after following symlinks). */
export function vaultDir(path: string, home = homedir()): string {
  const p = path.trim();
  if (!p) throw new BadRequest('the vault folder is empty');
  if (!isAbsolute(p) && p !== '~' && !p.startsWith('~/')) throw new BadRequest('the vault folder must be a full path or start with ~/');
  const abs = resolve(p === '~' ? home : p.startsWith('~/') ? join(home, p.slice(2)) : p);
  if (!insideDir(home, abs)) throw new BadRequest('the vault folder must be inside your home folder');
  // the nearest folder that exists must also be inside home once symlinks are followed
  let existing = abs;
  while (!existsSync(existing) && dirname(existing) !== existing) existing = dirname(existing);
  let realHome = home;
  try { realHome = realpathSync(home); } catch { /* home missing: compare as given */ }
  try {
    const real = realpathSync(existing);
    if (real !== realHome && !insideDir(realHome, real)) throw new BadRequest('the vault folder must be inside your home folder');
    if (existing === abs && real === realHome) throw new BadRequest('the vault folder must be inside your home folder');
  } catch (e) { if (e instanceof BadRequest) throw e; }
  return abs;
}

/** Applies a patch to settings, checking every field. Unknown fields are ignored. */
export function applySettings(cur: KSettings, patch: unknown, home = homedir()): KSettings {
  if (!patch || typeof patch !== 'object' || Array.isArray(patch)) throw new BadRequest('patch must be an object');
  const p = patch as Record<string, unknown>;
  const next: KSettings = { ...cur, vault: { ...cur.vault } };
  for (const k of ['enabled', 'chats', 'code', 'designs', 'projectNotes', 'memory'] as const) {
    if (p[k] === undefined) continue;
    if (typeof p[k] !== 'boolean') throw new BadRequest(`${k} must be true or false`);
    next[k] = p[k];
  }
  if (p.update !== undefined) {
    if (!(UPDATES as readonly unknown[]).includes(p.update)) throw new BadRequest(`update must be one of ${UPDATES.join(', ')}`);
    next.update = p.update as KSettings['update'];
  }
  if (p.vault !== undefined) {
    if (!p.vault || typeof p.vault !== 'object' || Array.isArray(p.vault)) throw new BadRequest('vault must be an object');
    const v = p.vault as Record<string, unknown>;
    if (v.enabled !== undefined) { if (typeof v.enabled !== 'boolean') throw new BadRequest('vault.enabled must be true or false'); next.vault.enabled = v.enabled; }
    if (v.path !== undefined) { if (typeof v.path !== 'string') throw new BadRequest('vault.path must be text'); next.vault.path = v.path.trim(); }
    vaultDir(next.vault.path, home); // throws when outside home
  }
  return next;
}

function normalizeSettings(s: unknown, home: string): KSettings {
  try { return applySettings(DEFAULT_SETTINGS, s ?? {}, home); } catch { return structuredClone(DEFAULT_SETTINGS); }
}

// ---- ids ----

export const slug = (s: string) => s.toLowerCase().normalize('NFKD').replace(/[^\p{L}\p{N}]+/gu, '-').replace(/^-+|-+$/g, '').slice(0, 60) || 'topic';
const normText = (s: string) => s.toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
export const ids = {
  chat: (sessionId: string) => `chat:${sessionId}`,
  code: (abs: string) => `code:${abs}`,
  design: (cwd: string, artifactId: string) => `design:${cwd}#${artifactId}`,
  board: (cwd: string, boardId: string) => `board:${cwd}#${boardId}`,
  topic: (label: string) => `topic:${slug(label)}`,
  decision: (text: string) => `decision:${createHash('sha256').update(normText(text)).digest('hex').slice(0, 12)}`,
  note: (abs: string) => `note:${abs}`,
};

// ---- graph operations ----

const edgeKey = (e: KEdge) => { const [a, b] = e.from < e.to ? [e.from, e.to] : [e.to, e.from]; return `${a}\u0000${b}\u0000${e.kind}`; };
const FIELDS = ['label', 'summary', 'project', 'cwd', 'path', 'symbols', 'sessionId', 'artifactId', 'boardId'] as const;

function nodeChanged(old: KNode, n: KNode): boolean {
  return FIELDS.some((f) => n[f] !== undefined && JSON.stringify(n[f]) !== JSON.stringify(old[f]));
}

/** What merging [p] into [g] would add and change (no changes made). */
export function countChanges(g: KGraph, p: { nodes: KNode[]; edges: KEdge[] }): Counts {
  const byId = new Map(g.nodes.map((n) => [n.id, n]));
  const seen = new Set<string>();
  let newNodes = 0, updatedNodes = 0;
  for (const n of p.nodes) {
    if (seen.has(n.id)) continue;
    seen.add(n.id);
    const old = byId.get(n.id);
    if (!old) newNodes++;
    else if (nodeChanged(old, n)) updatedNodes++;
  }
  const have = new Set(g.edges.map(edgeKey));
  const ok = new Set([...byId.keys(), ...seen]);
  let newEdges = 0;
  for (const e of p.edges) {
    const k = edgeKey(e);
    if (e.from === e.to || !ok.has(e.from) || !ok.has(e.to) || have.has(k)) continue;
    have.add(k);
    newEdges++;
  }
  return { newNodes, newEdges, updatedNodes };
}

/** Merges [p] into [g] in place: same id = same node (fields updated, createdAt kept); no duplicate edges. */
export function mergeGraph(g: KGraph, p: { nodes: KNode[]; edges: KEdge[] }, now = new Date().toISOString()): Counts {
  const counts = countChanges(g, p);
  const byId = new Map(g.nodes.map((n) => [n.id, n]));
  for (const n of p.nodes) {
    const old = byId.get(n.id);
    if (!old) { const fresh = { ...n, createdAt: n.createdAt || now, updatedAt: n.updatedAt || now }; g.nodes.push(fresh); byId.set(n.id, fresh); continue; }
    if (!nodeChanged(old, n)) continue;
    for (const f of FIELDS) if (n[f] !== undefined) (old as any)[f] = n[f];
    old.updatedAt = now;
  }
  const have = new Set(g.edges.map(edgeKey));
  for (const e of p.edges) {
    const k = edgeKey(e);
    if (e.from === e.to || !byId.has(e.from) || !byId.has(e.to) || have.has(k)) continue;
    have.add(k);
    g.edges.push({ from: e.from, to: e.to, kind: e.kind });
  }
  trim(g);
  return counts;
}

/** Keeps the graph under its caps by dropping the least recently updated notes (and their links). */
function trim(g: KGraph): void {
  if (g.nodes.length > KNOWLEDGE_NODES_MAX) {
    g.nodes.sort((a, b) => b.updatedAt.localeCompare(a.updatedAt));
    g.nodes.length = KNOWLEDGE_NODES_MAX;
    const keep = new Set(g.nodes.map((n) => n.id));
    g.edges = g.edges.filter((e) => keep.has(e.from) && keep.has(e.to));
  }
  if (g.edges.length > KNOWLEDGE_EDGES_MAX) g.edges = g.edges.slice(-KNOWLEDGE_EDGES_MAX);
}

/** One project's notes plus the topics and decisions linked to them (all of it when [project] is empty). */
export function filterGraph(g: KGraph, project?: string): KGraph {
  if (!project) return g;
  const keep = new Set(g.nodes.filter((n) => n.project === project).map((n) => n.id));
  const shared = new Set(g.nodes.filter((n) => (n.type === 'topic' || n.type === 'decision') && !keep.has(n.id)).map((n) => n.id));
  for (const e of g.edges) {
    if (keep.has(e.from) && shared.has(e.to)) keep.add(e.to);
    else if (keep.has(e.to) && shared.has(e.from)) keep.add(e.from);
  }
  return { nodes: g.nodes.filter((n) => keep.has(n.id)), edges: g.edges.filter((e) => keep.has(e.from) && keep.has(e.to)), ...(g.builtAt ? { builtAt: g.builtAt } : {}) };
}

/**
 * [g] plus the code map's repo nodes and repo→repo edges, and a `contains` edge from each repo to the code notes
 * inside it. Repo nodes are computed on request, never stored in graph.json or exported to the vault.
 */
export function mergeRepos(g: KGraph, repos: RepoGraph): KGraph {
  if (!repos.nodes.length) return g;
  const have = new Set(g.nodes.map((n) => n.id));
  const nodes: KNode[] = [...g.nodes, ...repos.nodes.filter((n) => !have.has(n.id))];
  const edges: KEdge[] = [...g.edges, ...repos.edges];
  for (const r of repos.nodes) {
    for (const n of g.nodes) if (n.type === 'code' && n.path && insideDir(r.path, n.path)) edges.push({ from: r.id, to: n.id, kind: 'contains' });
  }
  return { ...g, nodes, edges };
}

// ---- memory for new sessions ----

const STOP = new Set('the and for with that this from have what when where which will would could should into about there their them they then than your you are was were been being can not but all any how why who use using make made also just like want need does did done get got let our out its it\'s add new fix please'.split(' '));
const words = (s: string) => new Set((s.toLowerCase().match(/[\p{L}\p{N}_]{3,}/gu) ?? []).filter((w) => !STOP.has(w)));

/**
 * The "Notes from earlier work" block for a new session's first prompt: up to KNOWLEDGE_MEMORY_NOTES notes that
 * share words with the prompt (same project counts more, decisions first), at most KNOWLEDGE_MEMORY_MAX characters.
 * [notes] are the user's written notes (never personal ones). Empty when nothing matches.
 */
export function memoryBlock(g: KGraph, prompt: string, cwd: string, notes: KNode[] = []): string {
  const lines = memoryLines(g, prompt, cwd, notes);
  return lines.length ? [MEMORY_HEAD, ...lines].join('\n') : '';
}

const MEMORY_HEAD = "Notes from earlier work (from the user's knowledge graph; may be out of date):";

/** memoryBlock's lines ("- Decision: …"), without the heading. */
export function memoryLines(g: KGraph, prompt: string, cwd: string, notes: KNode[] = []): string[] {
  const want = words(prompt);
  if (!want.size) return [];
  const project = basename(cwd);
  const chatTitle = new Map<string, string>();
  const byId = new Map(g.nodes.map((n) => [n.id, n]));
  for (const e of g.edges) {
    if (e.kind !== 'decided') continue;
    const [chat, dec] = byId.get(e.from)?.type === 'chat' ? [e.from, e.to] : [e.to, e.from];
    const c = byId.get(chat);
    if (c?.type === 'chat' && !chatTitle.has(dec)) chatTitle.set(dec, c.label);
  }
  const scored = [...g.nodes, ...notes.filter((n) => n.type === 'note' && !n.ghost && !n.personal)].flatMap((n) => {
    const have = words(`${n.label} ${n.summary ?? ''} ${n.symbols?.join(' ') ?? ''}`);
    let overlap = 0;
    for (const w of want) if (have.has(w)) overlap++;
    if (!overlap) return [];
    return [{ n, score: overlap * (n.project === project ? 2 : 1) }];
  });
  const rank = (t: KType) => (t === 'decision' ? 0 : 1);
  scored.sort((a, b) => rank(a.n.type) - rank(b.n.type) || b.score - a.score || b.n.updatedAt.localeCompare(a.n.updatedAt));
  const lines: string[] = [];
  let size = MEMORY_HEAD.length;
  for (const { n } of scored) {
    if (lines.length >= KNOWLEDGE_MEMORY_NOTES) break;
    const text = clip(n.type === 'decision' ? (n.summary || n.label) : n.summary ? `${n.label} — ${n.summary}` : n.label, 300);
    const where = n.type === 'decision' && chatTitle.has(n.id) ? ` (chat "${clip(chatTitle.get(n.id), 60)}")` : n.project && n.project !== project ? ` (project ${n.project})` : '';
    const kind = { decision: 'Decision', topic: 'Topic', chat: 'Chat', code: 'Code', design: 'Design', note: 'Note' }[n.type];
    const line = `- ${kind}: ${text}${where}`;
    if (size + 1 + line.length > KNOWLEDGE_MEMORY_MAX) continue;
    lines.push(line);
    size += 1 + line.length;
  }
  return lines;
}

// ---- sources: code, designs, project notes ----

const projectOf = (cwd: string) => basename(cwd);

/** Code nodes for files a chat touched plus their direct in-project imports, with "imports" edges between them. */
export async function codeProposal(cwd: string, touched: string[], now: string): Promise<{ nodes: KNode[]; edges: KEdge[]; parsed: number }> {
  const within = (p: string) => insideDir(cwd, p) && !p.split(sep).includes('node_modules') && !p.split(sep).includes('.git');
  const isFile = (p: string) => { try { return statSync(p).isFile(); } catch { return false; } };
  const files = [...new Set(touched)].filter((p) => within(p) && isFile(p)).slice(0, KNOWLEDGE_CODE_FILES_MAX);
  const infos = new Map<string, Awaited<ReturnType<typeof parseFile>>>();
  const edges: KEdge[] = [];
  const all = new Set(files);
  for (const f of files) {
    const info = await parseFile(f);
    infos.set(f, info);
    if (!info) continue;
    for (const dep of resolveImports(cwd, f, info)) {
      if (!within(dep)) continue;
      if (!all.has(dep) && all.size >= KNOWLEDGE_CODE_FILES_MAX) continue;
      all.add(dep);
      edges.push({ from: ids.code(f), to: ids.code(dep), kind: 'imports' });
    }
  }
  for (const f of all) if (!infos.has(f)) infos.set(f, await parseFile(f));
  let parsed = 0;
  const nodes: KNode[] = [...all].map((f) => {
    const info = infos.get(f);
    if (info) parsed++;
    return { id: ids.code(f), type: 'code', label: relative(cwd, f), path: f, project: projectOf(cwd), cwd, ...(info?.symbols.length ? { symbols: info.symbols } : {}), createdAt: now, updatedAt: now };
  });
  return { nodes, edges, parsed };
}

/** Design nodes for a project's designs and boards. [chatOf] maps an rc session id to its chat node id. */
export function designProposal(cwd: string, now: string, chatOf: (rcId: string) => string | undefined, only?: Set<string>): { nodes: KNode[]; edges: KEdge[] } {
  const nodes: KNode[] = [];
  const edges: KEdge[] = [];
  const project = projectOf(cwd);
  let arts: ReturnType<typeof listArtifacts> = [];
  try { arts = listArtifacts(cwd); } catch { /* unreadable */ }
  for (const a of arts) {
    if (only && !(a.sessionId && only.has(a.sessionId))) continue;
    const id = ids.design(cwd, a.id);
    nodes.push({ id, type: 'design', label: clip(a.title, KNOWLEDGE_LABEL_MAX) || a.id, summary: `A ${a.kind} design with ${a.versions.length} version(s).`, project, cwd, artifactId: a.id, createdAt: a.createdAt || now, updatedAt: now });
    const chat = a.sessionId ? chatOf(a.sessionId) : undefined;
    if (chat) edges.push({ from: chat, to: id, kind: 'made' });
  }
  if (only) return { nodes, edges };
  const boards = new Boards(cwd);
  let list: ReturnType<Boards['list']> = [];
  try { list = boards.list(); } catch { /* unreadable */ }
  for (const b of list) {
    const id = ids.board(cwd, b.id);
    nodes.push({ id, type: 'design', label: clip(b.title, KNOWLEDGE_LABEL_MAX) || b.id, summary: `A design board with ${b.frames} frame(s).`, project, cwd, boardId: b.id, createdAt: now, updatedAt: now });
    try {
      for (const f of boards.get(b.id).board.frames) if (f.source.kind === 'html') edges.push({ from: id, to: ids.design(cwd, f.source.artifactId), kind: 'contains' });
    } catch { /* gone */ }
  }
  return { nodes, edges };
}

/** CLAUDE.md, README.md and docs/**\/*.md of a project (at most KNOWLEDGE_NOTES_MAX). */
export function projectNoteFiles(cwd: string): string[] {
  const out: string[] = [];
  for (const f of ['CLAUDE.md', 'README.md']) { const p = join(cwd, f); try { if (statSync(p).isFile()) out.push(p); } catch { /* none */ } }
  const walk = (d: string, depth: number) => {
    if (out.length >= KNOWLEDGE_NOTES_MAX || depth > 6) return;
    let ents: import('node:fs').Dirent[] = [];
    try { ents = readdirSync(d, { withFileTypes: true }); } catch { return; }
    ents.sort((a, b) => a.name.localeCompare(b.name));
    for (const e of ents) {
      if (out.length >= KNOWLEDGE_NOTES_MAX) return;
      if (e.name.startsWith('.') || e.name === 'node_modules') continue;
      const p = join(d, e.name);
      if (e.isDirectory()) walk(p, depth + 1);
      else if (e.isFile() && e.name.toLowerCase().endsWith('.md')) out.push(p);
    }
  };
  walk(join(cwd, 'docs'), 0);
  return out.slice(0, KNOWLEDGE_NOTES_MAX);
}

const escapeRe = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
/** True when [text] mentions [label] as a whole word or path (case-insensitive). */
export function mentions(text: string, label: string): boolean {
  if (label.length < 4) return false;
  return new RegExp(`(^|[^\\p{L}\\p{N}_/.-])${escapeRe(label)}($|[^\\p{L}\\p{N}_])`, 'iu').test(text);
}

/** Note nodes for a project's Markdown notes, linked to code and topic nodes ([targets]) they mention. */
export function notesProposal(cwd: string, now: string, targets: KNode[]): { nodes: KNode[]; edges: KEdge[] } {
  const nodes: KNode[] = [];
  const edges: KEdge[] = [];
  const project = projectOf(cwd);
  const code = targets.filter((n) => n.type === 'code' && n.cwd === cwd);
  const topics = targets.filter((n) => n.type === 'topic');
  for (const f of projectNoteFiles(cwd)) {
    let text: string;
    try { if (statSync(f).size > KNOWLEDGE_NOTE_BYTES) continue; text = readFileSync(f, 'utf8'); } catch { continue; }
    const heading = /^#\s+(.+)$/m.exec(text)?.[1]?.trim();
    const para = text.replace(/^---[\s\S]*?\n---\n/, '').split(/\n\s*\n/).map((x) => x.trim()).find((x) => x && !x.startsWith('#') && !x.startsWith('```') && !x.startsWith('|'));
    const id = ids.note(f);
    nodes.push({ id, type: 'topic', label: clip(heading || relative(cwd, f), KNOWLEDGE_LABEL_MAX), ...(para ? { summary: clip(para, KNOWLEDGE_SUMMARY_MAX) } : {}), project, cwd, path: f, createdAt: now, updatedAt: now });
    for (const c of code) if (mentions(text, c.label) || (basename(c.label).includes('.') && mentions(text, basename(c.label)))) edges.push({ from: id, to: c.id, kind: 'related' });
    for (const t of topics) if (mentions(text, t.label)) edges.push({ from: id, to: t.id, kind: 'related' });
  }
  return { nodes, edges };
}

/** The proposal for one chat (code and AI result already gathered). */
export function chatProposal(t: Transcript, o: { now: string; code?: { nodes: KNode[]; edges: KEdge[] }; ai?: Extraction; existing: KGraph }): { nodes: KNode[]; edges: KEdge[] } {
  const { now, existing } = o;
  const project = projectOf(t.cwd);
  const chatId = ids.chat(t.sessionId);
  const firstAsk = t.turns[0]?.user ?? '';
  const nodes: KNode[] = [{
    id: chatId, type: 'chat', label: clip(t.title, KNOWLEDGE_LABEL_MAX) || 'Chat', ...(o.ai?.summary || firstAsk ? { summary: o.ai?.summary || clip(firstAsk, 300) } : {}),
    project, cwd: t.cwd, sessionId: t.sessionId, createdAt: now, updatedAt: now,
  }];
  const edges: KEdge[] = [];
  for (const c of o.code?.nodes ?? []) { nodes.push(c); if (t.touched.includes(c.path!)) edges.push({ from: chatId, to: c.id, kind: 'touched' }); }
  edges.push(...(o.code?.edges ?? []));
  const known = new Map(existing.nodes.filter((n) => n.type === 'topic').map((n) => [n.id, n]));
  const topicIds = new Map<string, string>();
  const topic = (label: string, summary?: string) => {
    const id = ids.topic(label);
    if (!topicIds.has(id)) {
      topicIds.set(id, label);
      const old = known.get(id);
      nodes.push({ id, type: 'topic', label: old?.label ?? label, ...(summary ? { summary } : {}), createdAt: now, updatedAt: now });
    }
    return id;
  };
  for (const x of o.ai?.topics ?? []) edges.push({ from: chatId, to: topic(x.label, x.summary), kind: 'about' });
  for (const d of o.ai?.decisions ?? []) {
    const id = ids.decision(d.text);
    nodes.push({ id, type: 'decision', label: clip(d.text, KNOWLEDGE_LABEL_MAX), summary: d.text, project, cwd: t.cwd, createdAt: now, updatedAt: now });
    edges.push({ from: chatId, to: id, kind: 'decided' });
    for (const tl of d.topics) edges.push({ from: id, to: topic(tl), kind: 'about' });
  }
  return { nodes, edges };
}

/** "Linking to your N existing notes": new decisions, topics and chats that mention existing topics or code. */
export function linkExisting(p: { nodes: KNode[]; edges: KEdge[] }, g: KGraph): KEdge[] {
  const mine = new Set(p.nodes.map((n) => n.id));
  const targets = g.nodes.filter((n) => !mine.has(n.id) && (n.type === 'topic' || n.type === 'code'));
  const out: KEdge[] = [];
  for (const n of p.nodes) {
    if (n.type !== 'decision' && n.type !== 'chat' && n.type !== 'topic') continue;
    const text = `${n.label}\n${n.summary ?? ''}`;
    for (const t of targets) {
      if (t.type === 'code' && t.cwd !== n.cwd && n.type !== 'topic') continue;
      if (mentions(text, t.label)) out.push({ from: n.id, to: t.id, kind: 'related' });
    }
  }
  return out;
}

// ---- the service ----

export type KnowledgeDeps = {
  /** Folder of graph.json, settings.json and state.json; default ~/.remote-control/knowledge. */
  dir?: string;
  /** The user's home folder (the vault must be inside it). */
  home?: string;
  /** rc's session event logs. */
  sessionsDir: string;
  /** Live sessions (id, saved id, title, folder, state). */
  live: () => { id: string; savedId?: string; title: string; cwd: string; updatedAt: string; state: string }[];
  /** Saved sessions of every coding tool. */
  listSaved?: () => Promise<SavedSession[]>;
  /** Every known project folder. */
  projects: () => string[];
  /** Asks Claude one question with no tools; null when Claude Code is not available. */
  ai?: ((prompt: string, cwd: string) => Promise<string>) | null;
  /** Claude Code's sessions folder (~/.claude/projects). */
  claudeRoot?: string;
  aiTimeoutMs?: number;
  afterChatIdleMs?: number;
  dailyCheckMs?: number;
  now?: () => number;
  log?: (m: string) => void;
};

type Job = {
  id: string; state: JobState; steps: Step[]; proposal?: Proposal; error?: string; commit: boolean;
  sessionId?: string; discarded?: boolean; finishedAt?: number;
};
type State = { lastDailyAt?: string };

const GRAPH = { schema: 1, empty: (): KGraph => ({ nodes: [], edges: [] }) };
const SETTINGS = { schema: 1, empty: (): KSettings => structuredClone(DEFAULT_SETTINGS) };
const STATE = { schema: 1, empty: (): State => ({}) };

export class Knowledge {
  private readonly d: KnowledgeDeps;
  private readonly dir: string;
  private readonly home: string;
  private g: KGraph | undefined;
  private s: KSettings;
  private readonly jobs = new Map<string, Job>();
  private readonly queue: { job: Job; work: (j: Job) => Promise<void> }[] = [];
  private running: Promise<void> | null = null;
  private readonly idleTimers = new Map<string, NodeJS.Timeout>();
  private readonly lastAuto = new Map<string, number>();
  private dailyTimer: NodeJS.Timeout | undefined;
  private readonly scanner = new NoteScanner(() => this.notesVault());

  constructor(d: KnowledgeDeps) {
    this.d = d;
    this.dir = d.dir ?? storePath(KNOWLEDGE_DIRNAME);
    this.home = d.home ?? homedir();
    this.s = normalizeSettings(readStore(join(this.dir, 'settings.json'), SETTINGS), this.home);
  }

  private now(): number { return this.d.now?.() ?? Date.now(); }
  private iso(): string { return new Date(this.now()).toISOString(); }
  private log(m: string): void { (this.d.log ?? ((x: string) => console.error(x)))(`[rc] knowledge: ${m}`); }

  // ---- settings ----

  settings(): KSettings { return structuredClone(this.s); }

  setSettings(patch: unknown): KSettings {
    const before = this.s;
    const next = applySettings(this.s, patch, this.home);
    writeStore(join(this.dir, 'settings.json'), 1, next);
    this.s = next;
    if (next.enabled && next.vault.enabled && (!before.vault.enabled || before.vault.path !== next.vault.path || !before.enabled)) this.exportVault();
    if (!next.enabled || next.update !== 'after_chat') { for (const t of this.idleTimers.values()) clearTimeout(t); this.idleTimers.clear(); }
    return this.settings();
  }

  // ---- graph ----

  private graphNow(): KGraph {
    this.g ??= readStore(join(this.dir, 'graph.json'), GRAPH);
    return this.g;
  }

  /** [notes] adds the user's written notes, ghosts and `links` edges (scanned now; never stored in graph.json). */
  graph(project?: string, notes = false): KGraph {
    const p = project ? String(project) : undefined;
    if (notes && this.s.enabled) return structuredClone(filterWithNotes(mergeNotes(this.graphNow(), this.scanner.scan()), p));
    return structuredClone(filterGraph(this.graphNow(), p));
  }

  get enabled(): boolean { return this.s.enabled; }

  private save(): void {
    const g = this.graphNow();
    g.builtAt = this.iso();
    writeStore(join(this.dir, 'graph.json'), 1, g);
  }

  private exportVault(): void {
    if (!this.s.enabled || !this.s.vault.enabled) return;
    try {
      const vault = vaultDir(this.s.vault.path, this.home);
      writeVault(join(vault, KNOWLEDGE_EXPORT_DIR), this.graphNow()); // extracted nodes only: never the merged graph
      this.removeOldExport(vault);
    } catch (e) { this.log(`vault not written: ${(e as Error).message}`); }
  }

  /** The first version wrote the export into the vault root: delete the files its manifest lists (inside the vault only), then the manifest. */
  private removeOldExport(vault: string): void {
    const manifest = join(vault, KNOWLEDGE_VAULT_MANIFEST);
    if (!existsSync(manifest)) return;
    let files: unknown[] = [];
    try { const m = JSON.parse(readFileSync(manifest, 'utf8')); if (Array.isArray(m?.files)) files = m.files; } catch { /* unreadable: just remove it */ }
    for (const f of files) {
      if (typeof f !== 'string' || !f) continue;
      const abs = resolve(vault, f);
      if (!insideDir(vault, abs)) continue;
      rmSync(abs, { force: true });
      try { rmdirSync(dirname(abs)); } catch { /* not empty: keep */ }
    }
    rmSync(manifest, { force: true });
  }

  private commitNodes(p: { nodes: KNode[]; edges: KEdge[] }): Counts {
    const counts = mergeGraph(this.graphNow(), p, this.iso());
    this.save();
    this.exportVault();
    return counts;
  }

  /** Removes the graph (vault files stay). */
  deleteGraph(): void {
    this.g = { nodes: [], edges: [] };
    rmSync(join(this.dir, 'graph.json'), { force: true });
  }

  /**
   * Free, local memory for a new session in [project] (no model call): the project's written notes and decisions,
   * best match for [prompt] first, then newest. With the `memory` setting on, also notes from other projects that
   * match the prompt. Nothing while the graph is off: the notes folder belongs to it.
   */
  memoryItems(prompt: string, project: string): MemoryNote[] {
    if (!this.s.enabled) return [];
    try {
      const want = words(prompt);
      const overlap = (s: string) => { const have = words(s); let n = 0; for (const w of want) if (have.has(w)) n++; return n; };
      const g = this.graphNow();
      const mine = [
        ...g.nodes.filter((n) => n.type === 'decision' && n.project === project).map((n) => ({ title: clip(n.label, 80), text: n.summary || n.label, from: 'decision' as const, at: n.updatedAt })),
        ...this.scanner.scan().filter((n) => !n.personal && n.project === project).map((n) => ({ title: n.title, text: n.summary || n.title, from: 'note' as const, at: n.updatedAt })),
      ].map((x) => ({ x, score: overlap(`${x.title} ${x.text}`) }))
        .sort((a, b) => b.score - a.score || b.x.at.localeCompare(a.x.at))
        .map(({ x }) => ({ title: x.title, text: x.text, from: x.from }));
      if (!this.s.memory || !want.size) return mine;
      const others = memoryLines({ nodes: g.nodes.filter((n) => n.project !== project), edges: g.edges }, prompt, join(sep, project), this.noteNodes().filter((n) => n.project !== project));
      return [...mine, ...others.map((l) => {
        const [, kind, text] = /^- (\w+): ([\s\S]*)$/.exec(l) ?? [, 'Note', l];
        return { title: clip(text, 80), text: text!, from: kind === 'Decision' ? 'decision' as const : 'note' as const };
      })];
    } catch (e) {
      this.log(`memory skipped: ${(e as Error).message}`);
      return [];
    }
  }

  // ---- written notes ----

  /** The notes folder (the vault path), or null while the knowledge graph is off. Never creates it. */
  notesVault(): string | null {
    if (!this.s.enabled) return null;
    try { return vaultDir(this.s.vault.path, this.home); } catch { return null; }
  }

  /**
   * Personal project folders in the vault, each as the configured path and its real path (they differ when the vault
   * sits behind a symlink); empty while the graph is off or the folder is missing.
   */
  personalDirs(): string[] {
    const v = this.notesVault();
    if (!v) return [];
    try {
      const root = realpathSync(v);
      const out = new Set<string>();
      for (const e of readdirSync(root, { withFileTypes: true })) {
        if (!(e.isDirectory() || e.isSymbolicLink()) || e.name.startsWith('.') || !isPersonal(root, e.name)) continue;
        out.add(join(v, e.name));
        out.add(realpathSync(join(root, e.name)));
      }
      return [...out];
    } catch { return []; }
  }

  /** The notes folder for a request that writes: refused while off, created when missing. */
  private writableVault(): string {
    const v = this.notesVault();
    if (!v) throw new BadRequest('Turn on the knowledge graph in Settings first');
    mkdirSync(v, { recursive: true });
    return v;
  }

  private readableVault(): string {
    const v = this.notesVault();
    if (!v) throw new BadRequest('Turn on the knowledge graph in Settings first');
    return v;
  }

  private noteNodes(): KNode[] {
    return this.scanner.scan().filter((n) => !n.personal).map((n) => ({
      id: n.id, type: 'note' as const, label: n.title, summary: n.summary, project: n.project, createdAt: n.createdAt, updatedAt: n.updatedAt,
    }));
  }

  /** Written notes whose title or text share words with [query] (all projects, personal ones too: the AI may read them), best first. */
  searchNotes(query: string, project?: string, limit = 20): { title: string; project: string; id: string; snippet: string }[] {
    if (!this.notesVault()) return [];
    const want = words(String(query ?? ''));
    if (!want.size) return [];
    const scored: { n: WrittenNote; score: number }[] = [];
    for (const n of this.scanner.scan()) {
      const have = words(`${n.title} ${n.title} ${n.body}`);
      let overlap = 0;
      for (const w of want) if (have.has(w)) overlap++;
      if (overlap) scored.push({ n, score: overlap * (project && n.project === project ? 2 : 1) });
    }
    scored.sort((a, b) => b.score - a.score || b.n.updatedAt.localeCompare(a.n.updatedAt) || (a.n.id < b.n.id ? -1 : 1));
    return scored.slice(0, Math.max(0, limit)).map(({ n }) => ({ title: n.title, project: n.project, id: n.id, snippet: clip(n.summary || n.body.trim(), 200) }));
  }

  /** Written notes plus extracted decisions, topics, designs and chats (label and summary), best first: the AI's `notes_search`. */
  searchForAi(query: string, project?: string, limit = 20): { title: string; project?: string; type: KType; snippet: string }[] {
    if (!this.notesVault()) return [];
    const want = words(String(query ?? ''));
    if (!want.size) return [];
    const score = (text: string, p?: string) => {
      const have = words(text);
      let overlap = 0;
      for (const w of want) if (have.has(w)) overlap++;
      return overlap * (project && p === project ? 2 : 1);
    };
    const hits: { title: string; project?: string; type: KType; snippet: string; score: number; at: string }[] = [];
    for (const n of this.scanner.scan()) {
      const s = score(`${n.title} ${n.title} ${n.body}`, n.project);
      if (s) hits.push({ title: n.title, project: n.project, type: 'note', snippet: clip(n.summary || n.body.trim(), 200), score: s, at: n.updatedAt });
    }
    for (const n of this.graphNow().nodes) {
      if (n.type === 'code' || n.type === 'note') continue;
      const s = score(`${n.label} ${n.label} ${n.summary ?? ''}`, n.project);
      if (s) hits.push({ title: n.label, ...(n.project ? { project: n.project } : {}), type: n.type, snippet: clip(n.summary ?? '', 200), score: s, at: n.updatedAt });
    }
    hits.sort((a, b) => b.score - a.score || (a.type === 'note' ? 0 : 1) - (b.type === 'note' ? 0 : 1) || b.at.localeCompare(a.at));
    return hits.slice(0, Math.max(0, limit)).map(({ score: _s, at: _a, ...h }) => h);
  }

  /** The written note called [title] (any case), resolved like a link: in the first of [prefer] that has one, else in any project. Null when none. */
  findNote(title: string, prefer: (string | undefined)[] = []): { id: string; title: string; project: string; personal: boolean } | null {
    if (!this.notesVault()) return null;
    const want = String(title ?? '').trim().toLowerCase();
    if (!want) return null;
    const found = this.scanner.scan().filter((n) => n.title.toLowerCase() === want);
    const n = prefer.flatMap((p) => (p ? found.filter((x) => x.project === p) : []))[0] ?? found[0];
    return n ? { id: n.id, title: n.title, project: n.project, personal: n.personal } : null;
  }

  /** What a written note links to (notes, extracted nodes, missing notes) and the notes that link to it. */
  noteLinks(id: string): { links: { title: string; project?: string }[]; backlinks: { title: string; project?: string }[] } {
    const g = this.graph(undefined, true);
    const byId = new Map(g.nodes.map((n) => [n.id, n]));
    const view = (nid: string) => { const n = byId.get(nid); return n ? { title: n.label, ...(n.project ? { project: n.project } : {}) } : null; };
    const links = g.edges.filter((e) => e.kind === 'links' && e.from === id).map((e) => view(e.to)).filter((x) => x !== null);
    const backlinks = g.edges.filter((e) => e.kind === 'links' && e.to === id).map((e) => view(e.from)).filter((x) => x !== null);
    return { links, backlinks };
  }

  /** Written notes. [by] is who asks: the AI may not change a personal project (checked before every change). */
  readonly notes = {
    projects: () => {
      const v = this.readableVault();
      return { projects: listProjects(v, this.d.projects()) };
    },
    createProject: (name: string) => {
      const v = this.writableVault();
      return { name: createProject(v, String(name ?? '')) };
    },
    read: (id: string) => readNote(this.readableVault(), String(id ?? '')),
    save: (o: { project: string; title: string; body: string; id?: string; baseMtime?: number; baseHash?: string }, by: 'user' | 'ai' = 'user') => {
      const v = this.writableVault();
      const project = o.id ? this.projectOfId(v, o.id) : String(o.project ?? '');
      assertWritable(v, project, by);
      return saveNote(v, { ...o, project }, new Date(this.now()));
    },
    rename: (id: string, title: string, by: 'user' | 'ai' = 'user') => {
      const v = this.writableVault();
      assertWritable(v, this.projectOfId(v, id), by);
      return renameNote(v, String(id ?? ''), title);
    },
    delete: (id: string, by: 'user' | 'ai' = 'user') => {
      const v = this.writableVault();
      assertWritable(v, this.projectOfId(v, id), by);
      deleteNote(v, String(id ?? ''), new Date(this.now()));
      return {};
    },
    /** "Keep as my note": a decision uses its project, a topic the given [project]. The body is the summary and a `## Links` list of its neighbours. */
    keep: (nodeId: string, project?: string, by: 'user' | 'ai' = 'user') => {
      const v = this.writableVault();
      const g = this.graphNow();
      const n = g.nodes.find((x) => x.id === String(nodeId ?? ''));
      if (!n || (n.type !== 'decision' && n.type !== 'topic')) throw new BadRequest('Only a decision or a topic can be kept as a note');
      // a decision keeps its own project; a topic (or a decision without one) takes the project the user chose
      const target = (n.type === 'decision' && n.project) || (typeof project === 'string' ? project : '');
      if (!target) throw new BadRequest('Choose a project for this note');
      assertWritable(v, target, by);
      const byId = new Map(g.nodes.map((x) => [x.id, x]));
      const near = new Set<string>();
      for (const e of g.edges) {
        const other = e.from === n.id ? e.to : e.to === n.id ? e.from : '';
        const o = other ? byId.get(other) : undefined;
        if (o && o.label) near.add(o.label);
      }
      const body = `${n.summary ?? ''}\n\n## Links\n\n${[...near].map((l) => `- [[${l}]]`).join('\n')}`;
      return { id: saveNote(v, { project: target, title: n.label, body }, new Date(this.now())).id };
    },
    /** Asks Claude (no tools) for a new body for a note. */
    draft: async (o: { project: string; title: string; body: string; prompt: string }): Promise<{ body: string }> => {
      const v = this.readableVault();
      if (!this.d.ai) throw new BadRequest('Claude Code is not available on this computer');
      const { frontMatter } = parseNote(o.body ?? ''); // the AI only sees and rewrites the text below the front matter
      const current = (o.body ?? '').slice(frontMatter.length);
      const hits = this.searchNotes(`${o.title} ${o.prompt}`, o.project, 10);
      const prompt = [
        "You help the user write a note in their notes folder. Reply with only the note's new Markdown text (no code fences, no explanations).",
        `Project: ${o.project}`, `Title: ${o.title}`,
        `Current note text:\n${current.trim() ? current : '(empty)'}`,
        `The user's request: ${o.prompt}`,
        hits.length ? `Related notes:\n${hits.map((h) => `- ${h.title} (${h.project}): ${h.snippet}`).join('\n')}` : '',
      ].filter(Boolean).join('\n\n');
      const text = await this.d.ai(prompt, v); // the injected ai has its own time limit
      const out = text.trim();
      return { body: frontMatter && !parseNote(out).frontMatter ? frontMatter + out : out }; // keep the original front matter unless the AI sent its own
    },
  };

  private projectOfId(vault: string, id: string): string {
    noteFile(vault, String(id ?? '')); // validates the id
    return String(id).slice('written:'.length).split('/')[0];
  }

  // ---- jobs ----

  job(jobId: string): JobView {
    this.sweep();
    const j = this.jobs.get(jobId);
    if (!j) throw new NotFound('job not found (finished jobs are kept for 30 minutes)');
    return structuredClone({ state: j.state, steps: j.steps, ...(j.proposal ? { proposal: j.proposal } : {}), ...(j.error ? { error: j.error } : {}) });
  }

  commit(jobId: string): Counts {
    const j = this.jobs.get(jobId);
    if (!j) throw new NotFound('job not found');
    if (j.state !== 'ready' || !j.proposal) throw new ConflictError(j.state === 'running' ? 'still reading the chat' : `this job is ${j.state}`);
    const counts = this.commitNodes(j.proposal);
    j.state = 'committed';
    j.finishedAt = this.now();
    return counts;
  }

  discard(jobId: string): void {
    const j = this.jobs.get(jobId);
    if (!j) return; // already gone: nothing to discard
    if (j.state === 'committed') throw new ConflictError('already added to the graph');
    const q = this.queue.findIndex((x) => x.job === j);
    if (q >= 0) this.queue.splice(q, 1);
    j.discarded = true;
    j.state = 'discarded';
    delete j.proposal;
    j.finishedAt = this.now();
  }

  /** Resolves when no job is running or queued (tests). */
  async idle(): Promise<void> {
    while (this.running) await this.running;
  }

  private sweep(): void {
    const cut = this.now() - KNOWLEDGE_JOB_KEEP_MS;
    for (const [id, j] of this.jobs) if (j.finishedAt !== undefined && j.finishedAt < cut) this.jobs.delete(id);
  }

  private enqueue(o: { commit: boolean; sessionId?: string; steps?: Step[] }, work: (j: Job) => Promise<void>): string {
    this.sweep();
    const job: Job = { id: randomBytes(8).toString('hex'), state: 'running', steps: o.steps ?? [], commit: o.commit, ...(o.sessionId ? { sessionId: o.sessionId } : {}) };
    this.jobs.set(job.id, job);
    this.queue.push({ job, work });
    this.pump();
    return job.id;
  }

  private pump(): void {
    if (this.running) return;
    const next = this.queue.shift();
    if (!next) return;
    const { job, work } = next;
    this.running = (async () => {
      try {
        await work(job);
      } catch (e) {
        if (!job.discarded) {
          job.state = 'failed';
          job.error = (e as Error).message || String(e);
          for (const s of job.steps) if (s.state === 'running') s.state = 'failed';
        }
      }
      if (job.state !== 'ready') job.finishedAt ??= this.now();
      else job.finishedAt = this.now(); // a proposal waits for "Add to graph" this long
    })().finally(() => { this.running = null; this.pump(); });
  }

  // ---- sessions → proposals ----

  /** Checks a session id exists (live, rc log, or saved) before a job is queued. */
  private async sessionExists(sessionId: string): Promise<boolean> {
    if (!/^[\w.-]+$/.test(sessionId)) return false;
    if (this.d.live().some((s) => s.id === sessionId || s.savedId === sessionId)) return true;
    if (existsSync(join(this.d.sessionsDir, `${sessionId}.jsonl`))) return true;
    if (findClaudeFile(this.claudeRoot(), sessionId)) return true;
    const saved = await this.saved();
    if (saved.some((x) => x.id === sessionId)) return true;
    return (await scanLogs(this.d.sessionsDir)).some((l) => l.savedId === sessionId);
  }

  private claudeRoot(): string { return this.d.claudeRoot ?? join(this.home, '.claude', 'projects'); }

  private async saved(): Promise<SavedSession[]> {
    if (!this.d.listSaved) return [];
    return Promise.race([this.d.listSaved().catch(() => []), new Promise<SavedSession[]>((r) => { const t = setTimeout(() => r([]), 5_000); t.unref?.(); })]);
  }

  /** The whole chat for an rc session id or a saved id, from rc's logs and Claude Code's own file. */
  async transcript(sessionId: string, logs?: LogInfo[]): Promise<Transcript> {
    logs ??= await scanLogs(this.d.sessionsDir);
    const live = this.d.live().find((s) => s.id === sessionId);
    const own = join(this.d.sessionsDir, `${sessionId}.jsonl`);
    let key = sessionId;
    let fromLog: Transcript | undefined;
    if (live || existsSync(own)) {
      fromLog = transcriptFromEvents(sessionId, readLogEvents(own), live ? { title: live.title, cwd: live.cwd, updatedAt: live.updatedAt } : {});
      key = fromLog.sessionId; // the saved id when the log knows it
    }
    const related = logs.filter((l) => l.savedId === key || l.rcId === sessionId);
    const rcIds = [...new Set([...(fromLog?.rcIds ?? []), ...related.map((l) => l.rcId)])];
    const claudeFile = findClaudeFile(this.claudeRoot(), key);
    let t: Transcript | undefined;
    if (claudeFile) {
      const saved = (await this.saved()).find((x) => x.id === key);
      let raw = '';
      try { raw = readFileSync(claudeFile, 'utf8'); } catch { /* unreadable */ }
      const fb = { title: fromLog?.title ?? saved?.title, cwd: fromLog?.cwd || saved?.cwd, updatedAt: fromLog?.updatedAt || saved?.updatedAt || new Date(statSync(claudeFile).mtimeMs).toISOString() };
      t = transcriptFromClaude(key, raw, fb);
      if (fromLog?.title) t.title = fromLog.title; // a rename in rc wins
    }
    if (!t || !t.turns.length) {
      // rc logs only (other tools, or Claude Code's file is gone): oldest first, joined
      const parts = related.filter((l) => l.rcId !== sessionId).sort((a, b) => a.mtime - b.mtime).map((l) => transcriptFromEvents(l.rcId, readLogEvents(l.file)));
      if (fromLog) parts.push(fromLog);
      if (!parts.length && !t) throw new NotFound('session not found');
      if (parts.length) {
        const last = parts.at(-1)!;
        t = { ...last, sessionId: key, turns: parts.flatMap((p) => p.turns), touched: [...new Set(parts.flatMap((p) => p.touched))] };
      }
    }
    const extraTouched = fromLog ? fromLog.touched : [];
    return { ...t!, sessionId: key, rcIds, touched: [...new Set([...t!.touched, ...extraTouched])] };
  }

  /** Builds one chat's proposal, updating [steps] as it goes (the four steps the phone shows). */
  private async proposeChat(t: Transcript, steps: Step[], g: KGraph): Promise<{ nodes: KNode[]; edges: KEdge[] }> {
    const now = this.iso();
    const step = (label: string, state: Step['state'], detail?: string) => { const s: Step = { label, state, ...(detail ? { detail } : {}) }; steps.push(s); return s; };
    step(`Read ${messageCount(t)} messages`, 'done', t.title);

    let code: { nodes: KNode[]; edges: KEdge[]; parsed: number } | undefined;
    if (this.s.code && t.cwd) {
      const s = step('Parsing code files (AST)', 'running');
      code = await codeProposal(t.cwd, t.touched, now);
      Object.assign(s, { label: `Parsed ${code.parsed} code files (AST)`, state: 'done' });
    } else step('Parsed 0 code files (AST)', 'skipped', 'Code is turned off in Settings');

    let ai: Extraction | undefined;
    const s = step('Finding ideas', 'running');
    const why = !this.s.enabled ? 'the knowledge graph is off' : !this.s.chats ? 'chats are turned off in Settings' : !this.d.ai ? 'Claude Code is not available' : !t.turns.length ? 'the chat is empty' : '';
    if (why) Object.assign(s, { label: `Skipped ideas: ${why}`, state: 'skipped' });
    else {
      try {
        const topics = g.nodes.filter((n) => n.type === 'topic' && !n.id.startsWith('note:')).sort((a, b) => b.updatedAt.localeCompare(a.updatedAt)).map((n) => n.label);
        const reply = await this.askClaude(extractionPrompt(compactTranscript(t), topics), t.cwd);
        ai = parseExtraction(reply);
        Object.assign(s, { label: `Found ${ai.topics.length + ai.decisions.length} ideas`, state: 'done' });
      } catch (e) {
        Object.assign(s, { label: `Skipped ideas: ${clip((e as Error).message, 120)}`, state: 'failed' });
      }
    }

    const p = chatProposal(t, { now, code, ai, existing: g });
    if (this.s.designs && t.cwd) {
      const chatId = ids.chat(t.sessionId);
      const mine = new Set(t.rcIds);
      const d = designProposal(t.cwd, now, (rc) => (mine.has(rc) ? chatId : undefined), mine);
      p.nodes.push(...d.nodes); p.edges.push(...d.edges);
    }
    const l = step(`Linking to your ${g.nodes.length} existing notes`, 'running');
    p.edges.push(...linkExisting(p, g));
    if (this.s.projectNotes && t.cwd) {
      const n = notesProposal(t.cwd, now, [...p.nodes, ...g.nodes]);
      p.nodes.push(...n.nodes); p.edges.push(...n.edges);
    }
    l.state = 'done';
    return p;
  }

  private askClaude(prompt: string, cwd: string): Promise<string> {
    // the caller has checked enabled + chats; checked again here so nothing can reach Claude otherwise
    if (!this.s.enabled || !this.s.chats || !this.d.ai) return Promise.reject(new Error('turned off'));
    const ms = this.d.aiTimeoutMs ?? KNOWLEDGE_AI_TIMEOUT_MS;
    return new Promise((resolve, reject) => {
      const t = setTimeout(() => reject(new Error(`Claude took too long (over ${Math.round(ms / 1000)} s)`)), ms);
      t.unref?.();
      this.d.ai!(prompt, cwd).then((r) => { clearTimeout(t); resolve(r); }, (e) => { clearTimeout(t); reject(e); });
    });
  }

  /** knowledgeAddSession: reads a live or saved session and proposes notes (or adds them when [commit]). */
  async addSession(sessionId: string, commit = false): Promise<string> {
    if (!this.s.enabled) throw new BadRequest('Turn on the knowledge graph in Settings first');
    const id = String(sessionId ?? '').trim();
    if (!id) throw new BadRequest('sessionId is required');
    if (!(await this.sessionExists(id))) throw new NotFound('session not found');
    return this.enqueue({ commit, sessionId: id }, (j) => this.runChat(j, id));
  }

  private async runChat(j: Job, sessionId: string): Promise<void> {
    if (!this.s.enabled) throw new Error('the knowledge graph was turned off');
    const t = await this.transcript(sessionId);
    const g = this.graphNow();
    const p = await this.proposeChat(t, j.steps, g);
    if (j.discarded) return;
    j.proposal = { ...p, ...countChanges(g, p) };
    if (j.commit) {
      const counts = this.commitNodes(p);
      j.proposal = { ...j.proposal, ...counts };
      j.state = 'committed';
    } else j.state = 'ready';
  }

  /** Every chat rc can read, one per conversation, newest first. */
  private async allChats(since = 0): Promise<{ id: string; updatedAt: number }[]> {
    const logs = await scanLogs(this.d.sessionsDir);
    const seen = new Map<string, { id: string; updatedAt: number }>();
    const add = (key: string, id: string, at: number) => { const old = seen.get(key); if (!old || old.updatedAt < at) seen.set(key, { id, updatedAt: at }); };
    for (const l of logs) add(l.savedId ?? l.rcId, l.rcId, l.mtime);
    for (const s of this.d.live()) add(s.savedId ?? s.id, s.id, Date.parse(s.updatedAt) || 0);
    for (const s of await this.saved()) if (!seen.has(s.id)) add(s.id, s.id, Date.parse(s.updatedAt) || 0);
    return [...seen.values()].filter((x) => x.updatedAt > since).sort((a, b) => b.updatedAt - a.updatedAt).slice(0, KNOWLEDGE_REBUILD_SESSIONS);
  }

  /** knowledgeRebuild: designs, project notes and the newest chats; adds as it goes. */
  rebuild(): string {
    if (!this.s.enabled) throw new BadRequest('Turn on the knowledge graph in Settings first');
    return this.enqueue({ commit: true }, (j) => this.runMany(j, { full: true }));
  }

  private async runMany(j: Job, o: { full: boolean; since?: number }): Promise<void> {
    const total: Counts = { newNodes: 0, newEdges: 0, updatedNodes: 0 };
    const add = (c: Counts) => { total.newNodes += c.newNodes; total.newEdges += c.newEdges; total.updatedNodes += c.updatedNodes; };
    const now = this.iso();
    const logs = await scanLogs(this.d.sessionsDir);
    const chatOf = (rc: string) => { const l = logs.find((x) => x.rcId === rc); const id = ids.chat(l?.savedId ?? rc); return this.graphNow().nodes.some((n) => n.id === id) ? id : undefined; };
    if (o.full) {
      const projects = [...new Set(this.d.projects())];
      if (this.s.designs) {
        const s: Step = { label: 'Reading designs and boards', state: 'running' }; j.steps.push(s);
        const p = { nodes: [] as KNode[], edges: [] as KEdge[] };
        for (const cwd of projects) { const d = designProposal(cwd, now, chatOf); p.nodes.push(...d.nodes); p.edges.push(...d.edges); }
        add(this.commitNodes(p));
        Object.assign(s, { label: `Found ${p.nodes.length} designs and boards`, state: 'done' });
      } else j.steps.push({ label: 'Skipped designs: turned off in Settings', state: 'skipped' });
      if (this.s.projectNotes) {
        const s: Step = { label: 'Reading project notes', state: 'running' }; j.steps.push(s);
        let n = 0;
        for (const cwd of projects) { const p = notesProposal(cwd, now, this.graphNow().nodes); n += p.nodes.length; add(this.commitNodes(p)); }
        Object.assign(s, { label: `Read ${n} project notes`, state: 'done' });
      } else j.steps.push({ label: 'Skipped project notes: turned off in Settings', state: 'skipped' });
    }
    const chats = await this.allChats(o.since);
    const s: Step = { label: `Reading ${chats.length} chats`, state: 'running', detail: `0 of ${chats.length}` }; j.steps.push(s);
    let done = 0, ideas = 0;
    for (const c of chats) {
      if (j.discarded || !this.s.enabled) break;
      try {
        const t = await this.transcript(c.id, logs);
        if (!t.turns.length) { done++; continue; }
        const steps: Step[] = [];
        const p = await this.proposeChat(t, steps, this.graphNow());
        if (steps.some((x) => x.label.startsWith('Found '))) ideas += p.nodes.filter((n) => n.type === 'decision' || (n.type === 'topic' && n.id.startsWith('topic:'))).length;
        add(this.commitNodes(p));
      } catch (e) { this.log(`skipped chat ${c.id}: ${(e as Error).message}`); }
      done++;
      s.detail = `${done} of ${chats.length}`;
    }
    Object.assign(s, { label: `Added ${done} chats (${ideas} ideas)`, state: 'done' });
    j.proposal = { nodes: [], edges: [], ...total };
    if (!j.discarded) j.state = 'committed';
  }

  // ---- automatic updates ----

  /** Session events from the daemon, for "after each chat". */
  onSessionEvent(sessionId: string, ev: any): void {
    if (!this.s.enabled || this.s.update !== 'after_chat') return;
    if (ev?.kind === 'user') { clearTimeout(this.idleTimers.get(sessionId)); this.idleTimers.delete(sessionId); return; }
    if (ev?.kind !== 'turn_end') return;
    clearTimeout(this.idleTimers.get(sessionId));
    const t = setTimeout(() => { this.idleTimers.delete(sessionId); this.afterChat(sessionId); }, this.d.afterChatIdleMs ?? KNOWLEDGE_AFTER_CHAT_IDLE_MS);
    t.unref?.();
    this.idleTimers.set(sessionId, t);
  }

  private afterChat(sessionId: string): void {
    if (!this.s.enabled || this.s.update !== 'after_chat') return;
    const live = this.d.live().find((s) => s.id === sessionId);
    if (live && (live.state === 'working' || live.state === 'needs_you')) return;
    const last = this.lastAuto.get(sessionId);
    if (last !== undefined && this.now() - last < KNOWLEDGE_AFTER_CHAT_GAP_MS) return;
    if ([...this.jobs.values()].some((j) => j.sessionId === sessionId && j.state === 'running')) return;
    this.lastAuto.set(sessionId, this.now());
    this.enqueue({ commit: true, sessionId }, (j) => this.runChat(j, sessionId));
  }

  /** Starts the daily check (once an hour: has a day passed since the last daily update?). */
  start(): void {
    if (this.dailyTimer) return;
    try { const v = this.notesVault(); if (v) { this.removeOldExport(v); pruneTrash(v, new Date(this.now())); } } catch (e) { this.log(`vault not cleaned: ${(e as Error).message}`); }
    this.dailyTimer = setInterval(() => this.dailyTick(), this.d.dailyCheckMs ?? KNOWLEDGE_DAILY_CHECK_MS);
    this.dailyTimer.unref?.();
  }

  stop(): void {
    clearInterval(this.dailyTimer);
    this.dailyTimer = undefined;
    for (const t of this.idleTimers.values()) clearTimeout(t);
    this.idleTimers.clear();
  }

  /** One daily check; returns the job id when it queued one. */
  dailyTick(): string | undefined {
    if (!this.s.enabled || this.s.update !== 'daily') return undefined;
    const file = join(this.dir, 'state.json');
    const st = readStore(file, STATE);
    const last = st.lastDailyAt ? Date.parse(st.lastDailyAt) : NaN;
    if (Number.isNaN(last)) { writeStore(file, 1, { ...st, lastDailyAt: this.iso() }); return undefined; } // first day starts now
    if (this.now() - last < KNOWLEDGE_DAILY_MS) return undefined;
    if (this.running || this.queue.length) return undefined; // busy: try again next hour
    writeStore(file, 1, { ...st, lastDailyAt: this.iso() });
    return this.enqueue({ commit: true }, (j) => this.runMany(j, { full: false, since: last }));
  }
}
