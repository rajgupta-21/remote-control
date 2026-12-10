// Design boards: frames (screens) on a canvas, arrows between them, comments and approvals.
// Stored in the project under .rc/boards/<id>/. All changes go through here, so the owner's phone and
// client links (boardshare.ts) follow the same rules. Text from anyone is stored as text and never as HTML.
import { randomBytes } from 'node:crypto';
import { existsSync, mkdirSync, readdirSync, rmSync, statSync } from 'node:fs';
import { join } from 'node:path';

import { BadRequest, RcError } from './errors.ts';
import { readStore, writeStore } from './store.ts';
import { excludeFromGit } from './attachments.ts';
import { clip, clipText, escapeHtml } from './text.ts';
import {
  BOARD_COMMENT_MAX, BOARD_COMMENTS_MAX, BOARD_FRAMES_MAX, BOARD_IMAGE_MAX, BOARD_LINKS_MAX, BOARD_NODES_MAX,
  BOARD_OPS_MAX, BOARD_TITLE_MAX, BOARD_VERSIONS_KEEP, BOARD_NAME_MAX,
} from './constants/index.ts';

export type FrameStatus = 'draft' | 'in_review' | 'changes_requested' | 'approved';
export type Node = { id: string; type: string; x: number; y: number; w: number; h: number; props: Record<string, unknown>; children?: Node[] };
export type FrameSource = { kind: 'html'; artifactId: string; version: number } | { kind: 'wireframe'; nodes: Node[] } | { kind: 'image'; dataUrl: string };
export type Frame = {
  id: string; title: string; x: number; y: number; w: number; h: number; device: 'phone' | 'tablet' | 'desktop'; status: FrameStatus;
  source: FrameSource; missing?: true; pending?: true; task?: { sessionId?: string; pr?: string };
};
export type Link = { id: string; from: string; to: string; label?: string };
export type Component = { name: string; description?: string; w: number; h: number };
export type Board = { id: string; title: string; createdAt: string; updatedAt: string; version: number; frames: Frame[]; links: Link[]; tokens?: Record<string, string>; components?: Component[] };
export type Role = 'owner' | 'editor' | 'commenter' | 'reviewer';
export type Author = { name: string; role: Role };
export type Comment = {
  id: string; frameId: string; anchor: { selector?: string; x: number; y: number }; frameVersion?: number; author: Author; text: string;
  createdAt: string; resolved: boolean; replies: { id: string; author: Author; text: string; createdAt: string }[]; voice?: boolean; sentAt?: string;
  task?: { kind: 'issue' | 'session'; url?: string; sessionId?: string };
};
export type Approval = { id: string; frameId: string; version?: number; decision: 'approved' | 'changes_requested'; by: string; at: string; note?: string };
export type Suggestion = { id: string; by: string; at: string; ops: Op[] };
export type Op =
  | { op: 'addFrame'; frame: Partial<Frame> }
  | { op: 'updateFrame'; frameId: string; set: Partial<Frame> }
  | { op: 'removeFrame'; frameId: string }
  | { op: 'addLink'; link: { from: string; to: string; label?: string } }
  | { op: 'removeLink'; linkId: string }
  | { op: 'rename'; title: string }
  | { op: 'setTokens'; tokens: Record<string, string> }
  | { op: 'setComponents'; components: Component[] };

const S1 = <T>(empty: () => T) => ({ schema: 1, empty });
const ID = /^[a-z0-9][a-z0-9-]{0,63}$/;
const ART_ID = /^[a-z0-9][a-z0-9-]{0,80}$/;
const DEVICE = { phone: [390, 844], tablet: [820, 1180], desktop: [1440, 900] } as const;
const newId = (n = 6) => randomBytes(n).toString('hex');
const now = () => new Date().toISOString();
const num = (v: unknown, dflt: number) => (typeof v === 'number' && Number.isFinite(v) ? Math.round(v * 100) / 100 : dflt);
const clamp01 = (v: unknown) => Math.min(1, Math.max(0, num(v, 0)));

function countNodes(nodes: Node[]): number {
  return nodes.reduce((n, x) => n + 1 + countNodes(Array.isArray(x.children) ? x.children : []), 0);
}

function cleanNode(n: any): Node {
  if (!n || typeof n !== 'object') throw new BadRequest('wireframe node must be an object');
  return {
    id: clip(n.id || newId(4), 40, false), type: clip(n.type || 'rect', 20, false), x: num(n.x, 0), y: num(n.y, 0), w: num(n.w, 10), h: num(n.h, 10),
    props: n.props && typeof n.props === 'object' && !Array.isArray(n.props) ? JSON.parse(JSON.stringify(n.props)) : {},
    ...(Array.isArray(n.children) ? { children: n.children.map(cleanNode) } : {}),
  };
}

function cleanSource(s: any): FrameSource {
  if (!s || s.kind === 'wireframe') {
    const nodes = Array.isArray(s?.nodes) ? s.nodes.map(cleanNode) : [];
    if (countNodes(nodes) > BOARD_NODES_MAX) throw new BadRequest(`a wireframe can have at most ${BOARD_NODES_MAX} elements`);
    return { kind: 'wireframe', nodes };
  }
  if (s.kind === 'html') {
    const artifactId = String(s.artifactId ?? '');
    if (!ART_ID.test(artifactId)) throw new BadRequest('unknown design');
    return { kind: 'html', artifactId, version: Math.max(1, Math.floor(num(s.version, 1))) };
  }
  if (s.kind === 'image') {
    const dataUrl = String(s.dataUrl ?? '');
    if (!/^data:image\/(png|jpeg|webp|gif);base64,[A-Za-z0-9+/=]+$/.test(dataUrl)) throw new BadRequest('an image frame needs a PNG, JPEG, WebP or GIF image');
    if (dataUrl.length > BOARD_IMAGE_MAX) throw new BadRequest('the image is too large (max 2 MB)');
    return { kind: 'image', dataUrl };
  }
  throw new BadRequest('frame source must be html, wireframe or image');
}

const STATUSES: FrameStatus[] = ['draft', 'in_review', 'changes_requested', 'approved'];

function cleanFrame(f: any, base?: Frame): Frame {
  const device = (['phone', 'tablet', 'desktop'].includes(f.device) ? f.device : base?.device ?? 'phone') as Frame['device'];
  const [dw, dh] = DEVICE[device];
  return {
    id: base?.id ?? (typeof f.id === 'string' && ID.test(f.id) ? f.id : newId()),
    title: f.title !== undefined ? clip(f.title, BOARD_TITLE_MAX) || 'Untitled' : base?.title ?? 'Untitled',
    x: num(f.x, base?.x ?? 0), y: num(f.y, base?.y ?? 0),
    w: Math.max(40, num(f.w, base?.w ?? dw)), h: Math.max(40, num(f.h, base?.h ?? dh)),
    device,
    status: STATUSES.includes(f.status) ? f.status : base?.status ?? 'draft',
    source: f.source !== undefined ? cleanSource(f.source) : base?.source ?? { kind: 'wireframe', nodes: [] },
    ...(f.task !== undefined ? (f.task ? { task: { ...(f.task.sessionId ? { sessionId: String(f.task.sessionId) } : {}), ...(f.task.pr ? { pr: clip(f.task.pr, 300) } : {}) } } : {}) : base?.task ? { task: base.task } : {}),
  };
}

/** Plain notes for the design agent, one per open comment. */
export function commentsPrompt(comments: Pick<Comment, 'text' | 'anchor' | 'author'>[]): string[] {
  return comments.map((c) => {
    const who = `${c.author.name}${c.author.role === 'owner' ? '' : ' (client)'}`;
    const where = c.anchor.selector ? `about \`${c.anchor.selector}\`` : `at ${Math.round(c.anchor.x * 100)}% from the left, ${Math.round(c.anchor.y * 100)}% from the top`;
    return `${who} ${where}: ${c.text}`;
  });
}

export class Boards {
  readonly cwd: string;
  private readonly root: string;
  constructor(cwd: string) {
    this.cwd = cwd;
    this.root = join(cwd, '.rc', 'boards');
  }

  private dir(id: string): string {
    if (typeof id !== 'string' || !ID.test(id)) throw new BadRequest('bad board id');
    return join(this.root, id);
  }
  private file(id: string, name: string) { return join(this.dir(id), name); }
  private readBoard(id: string): Board {
    if (!existsSync(this.file(id, 'board.json'))) throw new RcError('not_found', 'board not found');
    return readStore<Board>(this.file(id, 'board.json'), S1(() => { throw new RcError('not_found', 'board not found'); }));
  }
  private readComments(id: string): Comment[] { return readStore(this.file(id, 'comments.json'), S1((): Comment[] => [])); }
  private readApprovals(id: string): Approval[] { return readStore(this.file(id, 'approvals.json'), S1((): Approval[] => [])); }

  private writeBoard(b: Board): void {
    b.updatedAt = now();
    writeStore(this.file(b.id, 'board.json'), 1, b);
    const vdir = join(this.dir(b.id), 'versions');
    writeStore(join(vdir, `${b.version}.json`), 1, b);
    const all = readdirSync(vdir).map((n) => Number.parseInt(n, 10)).filter(Number.isFinite).sort((a, c) => a - c);
    for (const v of all.slice(0, Math.max(0, all.length - BOARD_VERSIONS_KEEP))) rmSync(join(vdir, `${v}.json`), { force: true });
  }

  list() {
    if (!existsSync(this.root)) return [];
    const out: { id: string; title: string; updatedAt: string; frames: number; openComments: number }[] = [];
    for (const id of readdirSync(this.root)) {
      if (!ID.test(id)) continue;
      try {
        const b = this.readBoard(id);
        out.push({ id, title: b.title, updatedAt: b.updatedAt, frames: b.frames.length, openComments: this.readComments(id).filter((c) => !c.resolved).length });
      } catch { /* not a board */ }
    }
    return out.sort((a, b) => b.updatedAt.localeCompare(a.updatedAt));
  }

  create(title: string): Board {
    const t = clip(title, BOARD_TITLE_MAX);
    if (!t) throw new BadRequest('give the board a name');
    const id = `${t.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '').slice(0, 40) || 'board'}-${newId(3)}`;
    mkdirSync(this.dir(id), { recursive: true });
    excludeFromGit(this.cwd, '.rc/boards/'); // client names and comments stay out of commits unless the owner opts in
    const b: Board = { id, title: t, createdAt: now(), updatedAt: now(), version: 1, frames: [], links: [] };
    this.writeBoard(b);
    return b;
  }

  delete(id: string): void {
    this.readBoard(id);
    rmSync(this.dir(id), { recursive: true, force: true });
  }

  /** The board with `missing` set on frames whose design is gone, plus its comments and approvals. */
  get(id: string): { board: Board; comments: Comment[]; approvals: Approval[] } {
    const board = this.readBoard(id);
    for (const f of board.frames) {
      if (f.source.kind === 'html' && !existsSync(join(this.cwd, '.rc', 'artifacts', f.source.artifactId, `v${f.source.version}`, 'index.html'))) {
        if (existsSync(join(this.cwd, '.rc', 'artifacts', f.source.artifactId, `v${f.source.version}`))) f.pending = true; // the agent is still making it
        else f.missing = true;
      }
    }
    return { board, comments: this.readComments(id), approvals: this.readApprovals(id) };
  }

  apply(id: string, ops: Op[]): Board {
    if (!Array.isArray(ops) || !ops.length) throw new BadRequest('no changes');
    if (ops.length > BOARD_OPS_MAX) throw new BadRequest(`at most ${BOARD_OPS_MAX} changes at once`);
    const b = structuredClone(this.readBoard(id)); // all or nothing: work on a copy
    for (const o of ops as any[]) {
      const frame = (fid: unknown) => {
        const f = b.frames.find((x) => x.id === fid);
        if (!f) throw new BadRequest(`frame ${String(fid)} not found`);
        return f;
      };
      switch (o?.op) {
        case 'addFrame': {
          if (b.frames.length >= BOARD_FRAMES_MAX) throw new BadRequest(`a board can have at most ${BOARD_FRAMES_MAX} frames`);
          const f = cleanFrame(o.frame ?? {});
          if (b.frames.some((x) => x.id === f.id)) f.id = newId();
          b.frames.push(f);
          break;
        }
        case 'updateFrame': {
          const f = frame(o.frameId);
          b.frames[b.frames.indexOf(f)] = cleanFrame(o.set ?? {}, f);
          break;
        }
        case 'removeFrame': {
          const f = frame(o.frameId);
          b.frames = b.frames.filter((x) => x !== f);
          b.links = b.links.filter((l) => l.from !== f.id && l.to !== f.id);
          break;
        }
        case 'addLink': {
          if (b.links.length >= BOARD_LINKS_MAX) throw new BadRequest(`a board can have at most ${BOARD_LINKS_MAX} arrows`);
          frame(o.link?.from); frame(o.link?.to);
          const label = o.link.label ? clip(o.link.label, BOARD_TITLE_MAX) : '';
          b.links.push({ id: newId(), from: o.link.from, to: o.link.to, ...(label ? { label } : {}) });
          break;
        }
        case 'removeLink':
          b.links = b.links.filter((l) => l.id !== o.linkId);
          break;
        case 'rename':
          b.title = clip(o.title, BOARD_TITLE_MAX) || b.title;
          break;
        case 'setTokens': {
          const t: Record<string, string> = {};
          for (const [k, v] of Object.entries(o.tokens ?? {}).slice(0, 100)) t[clip(k, 60, false)] = clip(v, 200, false);
          b.tokens = t;
          break;
        }
        case 'setComponents': {
          if (!Array.isArray(o.components)) throw new BadRequest('components must be a list');
          b.components = o.components.slice(0, 100).map((c: any) => ({
            name: clip(c?.name, 60) || 'Component', ...(c?.description ? { description: clip(c.description, 300) } : {}),
            w: Math.min(2000, Math.max(20, num(c?.w, 200))), h: Math.min(2000, Math.max(20, num(c?.h, 60))),
          }));
          break;
        }
        default:
          throw new BadRequest(`unknown op ${String(o?.op)}`);
      }
    }
    b.version += 1;
    this.writeBoard(b);
    return b;
  }

  history(id: string): { version: number; at: string }[] {
    const vdir = join(this.dir(id), 'versions');
    if (!existsSync(vdir)) return [];
    return readdirSync(vdir).map((n) => Number.parseInt(n, 10)).filter(Number.isFinite).sort((a, b) => b - a)
      .map((v) => ({ version: v, at: statSync(join(vdir, `${v}.json`)).mtime.toISOString() }));
  }

  restore(id: string, version: number): Board {
    const cur = this.readBoard(id);
    const f = join(this.dir(id), 'versions', `${Math.floor(Number(version))}.json`);
    if (!existsSync(f)) throw new RcError('not_found', 'that version is no longer kept');
    const old = readStore<Board>(f, S1(() => cur));
    const b: Board = { ...old, id: cur.id, createdAt: cur.createdAt, version: cur.version + 1 };
    this.writeBoard(b);
    return b;
  }

  private writeComments(id: string, cs: Comment[]) { writeStore(this.file(id, 'comments.json'), 1, cs); }

  private author(a: any): Author {
    const role = (['owner', 'editor', 'commenter', 'reviewer'].includes(a?.role) ? a.role : 'commenter') as Role;
    return { name: clip(a?.name, BOARD_NAME_MAX) || (role === 'owner' ? 'Owner' : 'Guest'), role };
  }

  addComment(id: string, c: { frameId: string; anchor: any; text: string; author: any; voice?: boolean }): Comment {
    const b = this.readBoard(id);
    const f = b.frames.find((x) => x.id === c.frameId);
    if (!f) throw new BadRequest('frame not found');
    const text = clipText(c.text, BOARD_COMMENT_MAX);
    if (!text) throw new BadRequest('the comment is empty');
    const cs = this.readComments(id);
    if (cs.length >= BOARD_COMMENTS_MAX) throw new BadRequest(`a board can have at most ${BOARD_COMMENTS_MAX} comments`);
    const sel = c.anchor?.selector ? clip(c.anchor.selector, 300, false) : '';
    const comment: Comment = {
      id: newId(), frameId: f.id, anchor: { ...(sel ? { selector: sel } : {}), x: clamp01(c.anchor?.x), y: clamp01(c.anchor?.y) },
      ...(f.source.kind === 'html' ? { frameVersion: f.source.version } : {}),
      author: this.author(c.author), text, createdAt: now(), resolved: false, replies: [], ...(c.voice ? { voice: true } : {}),
    };
    cs.push(comment);
    this.writeComments(id, cs);
    return comment;
  }

  private withComment(id: string, commentId: string, fn: (c: Comment) => void): Comment {
    const cs = this.readComments(id);
    const c = cs.find((x) => x.id === commentId);
    if (!c) throw new RcError('not_found', 'comment not found');
    fn(c);
    this.writeComments(id, cs);
    return c;
  }

  reply(id: string, commentId: string, text: string, author: any): Comment {
    const t = clipText(text, BOARD_COMMENT_MAX);
    if (!t) throw new BadRequest('the reply is empty');
    return this.withComment(id, commentId, (c) => {
      if (c.replies.length >= 200) throw new BadRequest('too many replies');
      c.replies.push({ id: newId(), author: this.author(author), text: t, createdAt: now() });
    });
  }

  resolve(id: string, commentId: string, resolved: boolean): Comment {
    return this.withComment(id, commentId, (c) => { c.resolved = resolved === true; });
  }

  setTask(id: string, commentId: string, task: Comment['task']): Comment {
    return this.withComment(id, commentId, (c) => { c.task = task; });
  }

  openComments(id: string, frameId: string): Comment[] {
    return this.readComments(id).filter((c) => c.frameId === frameId && !c.resolved && !c.sentAt);
  }

  /** After comments went to the agent: the frame shows the new version, and those comments are marked sent. */
  markSent(id: string, frameId: string, version: number): Board {
    const b = this.readBoard(id);
    const f = b.frames.find((x) => x.id === frameId);
    if (!f || f.source.kind !== 'html') throw new BadRequest('only design frames can be sent to the agent');
    const at = now();
    const cs = this.readComments(id);
    for (const c of cs) if (c.frameId === frameId && !c.resolved && !c.sentAt) c.sentAt = at;
    this.writeComments(id, cs);
    return this.apply(id, [{ op: 'updateFrame', frameId, set: { source: { ...f.source, version }, status: 'in_review' } }]);
  }

  decide(id: string, frameId: string, decision: Approval['decision'], by: string, note?: string): { approval: Approval; board: Board } {
    if (decision !== 'approved' && decision !== 'changes_requested') throw new BadRequest('decision must be approved or changes_requested');
    const b = this.readBoard(id);
    const f = b.frames.find((x) => x.id === frameId);
    if (!f) throw new BadRequest('frame not found');
    const n = note ? clipText(note, 1000) : '';
    const approval: Approval = {
      id: newId(), frameId, ...(f.source.kind === 'html' ? { version: f.source.version } : {}), decision, by: clip(by, BOARD_NAME_MAX) || 'Guest', at: now(), ...(n ? { note: n } : {}),
    };
    const all = this.readApprovals(id);
    all.push(approval);
    writeStore(this.file(id, 'approvals.json'), 1, all);
    const board = this.apply(id, [{ op: 'updateFrame', frameId, set: { status: decision } }]);
    return { approval, board };
  }

  // ---- suggestions (client edits that wait for the owner) ----
  suggestions(id: string): Suggestion[] {
    this.readBoard(id);
    return readStore(this.file(id, 'suggestions.json'), S1((): Suggestion[] => []));
  }

  suggest(id: string, ops: Op[], by: string): Suggestion {
    if (!Array.isArray(ops) || !ops.length || ops.length > BOARD_OPS_MAX) throw new BadRequest(`1 to ${BOARD_OPS_MAX} changes`);
    structuredClone(this.readBoard(id)); // exists
    const all = this.suggestions(id);
    if (all.length >= 200) throw new BadRequest('too many suggestions are waiting');
    const sg: Suggestion = { id: newId(), by: clip(by, BOARD_NAME_MAX) || 'Guest', at: now(), ops: JSON.parse(JSON.stringify(ops)) };
    all.push(sg);
    writeStore(this.file(id, 'suggestions.json'), 1, all);
    return sg;
  }

  decideSuggestion(id: string, suggestionId: string, accept: boolean): Board | undefined {
    const all = this.suggestions(id);
    const sg = all.find((x) => x.id === suggestionId);
    if (!sg) throw new RcError('not_found', 'suggestion not found');
    const board = accept ? this.apply(id, sg.ops) : undefined; // throws (and keeps it) if it no longer fits the board
    writeStore(this.file(id, 'suggestions.json'), 1, all.filter((x) => x !== sg));
    return board;
  }

  /** A printable sign-off sheet: every frame, its current version and status, and the full approval history. */
  exportHtml(id: string): string {
    const { board, approvals } = this.get(id);
    const rows = board.frames.map((f) => {
      const ver = f.source.kind === 'html' ? `version ${f.source.version}` : f.source.kind;
      const hist = approvals.filter((a) => a.frameId === f.id).map((a) => `<li>${escapeHtml(a.decision.replace('_', ' '))} by ${escapeHtml(a.by)} on ${escapeHtml(a.at.slice(0, 16).replace('T', ' '))}${a.version ? ` (version ${a.version})` : ''}${a.note ? ` — ${escapeHtml(a.note)}` : ''}</li>`).join('');
      return `<tr><td>${escapeHtml(f.title)}</td><td>${escapeHtml(ver)}</td><td>${escapeHtml(f.status.replace('_', ' '))}</td><td><ul>${hist || '<li>No decisions yet</li>'}</ul></td></tr>`;
    }).join('\n');
    return `<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'"><title>${escapeHtml(board.title)} — sign-off</title>
<style>body{font:14px system-ui,sans-serif;margin:32px;color:#111}table{border-collapse:collapse;width:100%}td,th{border:1px solid #ccc;padding:8px;vertical-align:top;text-align:left}ul{margin:0;padding-left:18px}</style></head>
<body><h1>${escapeHtml(board.title)}</h1><p>Sign-off sheet · board version ${board.version} · exported ${escapeHtml(now().slice(0, 16).replace('T', ' '))}</p>
<table><thead><tr><th>Frame</th><th>Design</th><th>Status</th><th>Decisions</th></tr></thead><tbody>
${rows}
</tbody></table></body></html>`;
  }
}
