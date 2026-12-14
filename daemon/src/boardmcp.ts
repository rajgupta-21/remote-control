// Design-board tools for rc's sessions, served on the same MCP server as the note tools (see notesmcp.ts).
// They use the same Boards / artifacts code as the phone's board requests, and report every change through
// [BoardToolDeps.changed], so open Design tabs and client links refresh. A session reads boards in any folder
// rc knows, but writes only in its board home (its own folder; the main repo for rc worktrees).
import { writeFileSync } from 'node:fs';
import { basename, isAbsolute, join } from 'node:path';

import type { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { z } from 'zod';

import { dropVersion, newVersion } from './artifacts.ts';
import { Boards, type Frame } from './boards.ts';
import { DESIGN_HTML_MAX } from './constants/index.ts';

export type BoardToolDeps = {
  /** Every folder boards may be read from: known projects plus folders with boards (real paths). */
  folders(): string[];
  /** A board changed: tell phones and client links (the phone requests' `changedIn`). */
  changed(cwd: string, boardId: string, version?: number): void;
  /** A board was created in [cwd]: remember the folder (BoardFolders.add). */
  added(cwd: string): void;
  /** The CLI behind an rc session (recorded as the design's agent). */
  agentOf?(sessionKey: string): string | undefined;
};

type Reply = { content: { type: 'text'; text: string }[]; isError?: true };
const ok = (text: string): Reply => ({ content: [{ type: 'text', text }] });
const fail = (text: string): Reply => ({ content: [{ type: 'text', text }], isError: true });
const run = (fn: () => Reply): Reply => { try { return fn(); } catch (e) { return fail((e as Error).message); } };

/** Gap between frames placed by `design_add`, as on the phone (a 390 px phone frame every 520 px). */
const FRAME_GAP = 130;

const GUIDE = 'rc Design boards are canvases of screens the user reviews, comments on and approves in the rc app. '
  + 'When the user asks for a UI design, mockup or screens, put each screen on a board with design_add '
  + '(never write .rc/boards or .rc/artifacts files yourself).';

/** The folder [project] names: a full path, or a folder name that matches exactly one known folder; default [home]. */
export function resolveFolder(project: string | undefined, home: string, folders: string[]): string {
  const p = project?.trim();
  if (!p) return home;
  const all = [...new Set([home, ...folders])];
  if (isAbsolute(p)) {
    const hit = all.find((f) => f === p || f === p.replace(/[\\/]+$/, ''));
    if (!hit) throw new Error(`rc doesn't know a boards folder at ${p}. Use board_list with project "all" to see them.`);
    return hit;
  }
  const hits = all.filter((f) => basename(f) === p);
  if (hits.length === 1) return hits[0]!;
  if (!hits.length) throw new Error(`No boards folder called "${p}". Use board_list with project "all" to see them.`);
  throw new Error(`"${p}" matches more than one folder; pass the full path instead:\n${hits.map((h) => `- ${h}`).join('\n')}`);
}

/** Where a new frame goes: right of the right-most frame, on its row; the origin on an empty board. */
function nextSpot(frames: Frame[]): { x: number; y: number } {
  if (!frames.length) return { x: 0, y: 0 };
  const last = frames.reduce((a, f) => (f.x + f.w > a.x + a.w ? f : a));
  return { x: last.x + last.w + FRAME_GAP, y: last.y };
}

export function registerBoardTools(s: McpServer, caller: { home: string; sessionKey: string }, d: BoardToolDeps): void {
  const { home } = caller;
  const notHere = (boardId: string) => {
    try { new Boards(home).get(boardId); } catch {
      throw new Error(`No board "${boardId}" in this session's folder (${home}). Boards in other folders can be read with board_read but not changed from here.`);
    }
  };

  s.registerTool('board_list', {
    description: `Lists Design boards: id, title, number of screens, open comments and folder. ${GUIDE}`,
    inputSchema: { project: z.string().optional().describe(`"all" for every folder rc knows, a folder name or full path; default this session's folder (${home})`) },
  }, async (a) => run(() => {
    const folders = a.project?.trim() === 'all' ? [...new Set([home, ...d.folders()])] : [resolveFolder(a.project, home, d.folders())];
    const rows = folders.flatMap((f) => { try { return new Boards(f).list().map((b) => ({ ...b, f })); } catch { return []; } });
    if (!rows.length) return ok(`No boards${folders.length === 1 ? ` in ${folders[0]}` : ''}.`);
    return ok(rows.map((b) => `- ${b.title} (id: ${b.id}) · ${b.frames} screen(s) · ${b.openComments} open comment(s) · ${b.f}`).join('\n'));
  }));

  s.registerTool('board_create', {
    description: `Creates an empty Design board in this session's folder (${home}) and returns its id. ${GUIDE}`,
    inputSchema: { title: z.string().describe('Board name, e.g. "Checkout – design"') },
  }, async (a) => run(() => {
    const b = new Boards(home).create(a.title);
    d.added(home);
    d.changed(home, b.id, b.version);
    return ok(`Created board "${b.title}" (id: ${b.id}) in ${home}. Add screens with design_add.`);
  }));

  s.registerTool('design_add', {
    description: 'Adds one screen to a board in this session\'s folder: a complete, self-contained HTML page (inline CSS/JS; '
      + `at most ${DESIGN_HTML_MAX / 1024 / 1024} MB). With frameId it saves the next version of that screen instead, keeps its `
      + 'history, marks its open comments as handled and puts it back in review: use that to act on review comments. '
      + `New screens are placed to the right of the last one unless x/y are given. ${GUIDE}`,
    inputSchema: {
      boardId: z.string(),
      title: z.string().describe('Screen name, e.g. "2 Checkout"'),
      html: z.string().describe('The full HTML document'),
      device: z.enum(['phone', 'tablet', 'desktop']).optional().describe('Frame size; default phone (390×844)'),
      frameId: z.string().optional().describe('An existing screen to update'),
      x: z.number().optional(), y: z.number().optional(),
    },
  }, async (a) => run(() => {
    if (!a.html.trim()) return fail('The HTML is empty.');
    const bytes = Buffer.byteLength(a.html, 'utf8');
    if (bytes > DESIGN_HTML_MAX) return fail(`The HTML is ${Math.ceil(bytes / 1024)} KB; a design can be at most ${DESIGN_HTML_MAX / 1024 / 1024} MB. Move large images out or shrink them.`);
    notHere(a.boardId);
    const boards = new Boards(home);
    const { board } = boards.get(a.boardId);
    const frame = a.frameId !== undefined ? board.frames.find((f) => f.id === a.frameId) : undefined;
    if (a.frameId !== undefined) {
      if (!frame) return fail(`Board "${board.title}" has no screen with frameId "${a.frameId}". Use board_read to see its screens.`);
      if (frame.source.kind !== 'html') return fail(`Screen "${frame.title}" is a ${frame.source.kind}, not an HTML design, so it can't take a new version.`);
    }
    const agent = d.agentOf?.(caller.sessionKey);
    const v = newVersion(home, { id: frame?.source.kind === 'html' ? frame.source.artifactId : undefined, title: a.title, kind: 'screen', ...(agent ? { agent } : {}) });
    try {
      writeFileSync(join(v.dir, 'index.html'), a.html);
    } catch (e) {
      dropVersion(home, v.meta.id, v.version);
      throw e;
    }
    if (frame) {
      const b = boards.markSent(a.boardId, frame.id, v.version);
      d.changed(home, b.id, b.version);
      return ok(`Saved version ${v.version} of "${frame.title}" (frameId: ${frame.id}); its open comments are marked handled and it is back in review.`);
    }
    let b;
    try {
      const at = a.x !== undefined && a.y !== undefined ? { x: a.x, y: a.y } : { ...nextSpot(board.frames), ...(a.x !== undefined ? { x: a.x } : {}), ...(a.y !== undefined ? { y: a.y } : {}) };
      b = boards.apply(a.boardId, [{ op: 'addFrame', frame: { title: a.title, device: a.device ?? 'phone', status: 'in_review', ...at, source: { kind: 'html', artifactId: v.meta.id, version: v.version } } }]);
    } catch (e) {
      dropVersion(home, v.meta.id, v.version);
      throw e;
    }
    d.changed(home, b.id, b.version);
    const added = b.frames[b.frames.length - 1]!;
    return ok(`Added screen "${added.title}" (frameId: ${added.id}) to board "${b.title}".`);
  }));

  s.registerTool('board_link', {
    description: `Draws an arrow between two screens of a board in this session's folder, e.g. to show a tap leading to the next screen. ${GUIDE}`,
    inputSchema: { boardId: z.string(), from: z.string().describe('frameId'), to: z.string().describe('frameId'), label: z.string().optional().describe('e.g. "tap Pay"') },
  }, async (a) => run(() => {
    notHere(a.boardId);
    const b = new Boards(home).apply(a.boardId, [{ op: 'addLink', link: { from: a.from, to: a.to, ...(a.label ? { label: a.label } : {}) } }]);
    d.changed(home, b.id, b.version);
    return ok(`Linked ${a.from} → ${a.to}${a.label ? ` ("${a.label}")` : ''}.`);
  }));

  s.registerTool('board_read', {
    description: `Reads a board: its screens (frameId, title, status, design version), arrows, and the user's open review comments per screen. Act on comments with design_add and the screen's frameId. ${GUIDE}`,
    inputSchema: { boardId: z.string(), project: z.string().optional().describe(`Folder name or full path; default this session's folder (${home})`) },
  }, async (a) => run(() => {
    const folder = resolveFolder(a.project, home, d.folders());
    const { board, comments } = new Boards(folder).get(a.boardId);
    const out = [`# ${board.title} (id: ${board.id}) · ${folder}`, ''];
    for (const f of board.frames) {
      const src = f.source.kind === 'html' ? `design ${f.source.artifactId} v${f.source.version}` : f.source.kind;
      out.push(`## ${f.title} (frameId: ${f.id}) · ${f.status} · ${f.device} · ${src}`);
      const mine = comments.filter((c) => c.frameId === f.id && !c.resolved);
      const open = mine.filter((c) => !c.sentAt), handled = mine.filter((c) => c.sentAt);
      for (const c of open) out.push(`- Open comment from ${c.author.name}: ${c.text}${c.replies.length ? ` (replies: ${c.replies.map((r) => `${r.author.name}: ${r.text}`).join(' | ')})` : ''}`);
      if (handled.length) out.push(`- ${handled.length} comment(s) already handled, waiting for the user to resolve`);
      if (!mine.length) out.push('- No open comments');
    }
    if (!board.frames.length) out.push('No screens yet.');
    if (board.links.length) {
      const title = (id: string) => board.frames.find((f) => f.id === id)?.title ?? id;
      out.push('', 'Arrows:', ...board.links.map((l) => `- ${title(l.from)} → ${title(l.to)}${l.label ? ` ("${l.label}")` : ''}`));
    }
    return ok(out.join('\n'));
  }));
}
