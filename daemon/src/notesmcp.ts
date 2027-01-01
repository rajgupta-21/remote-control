// Note tools for rc's Claude sessions, served over MCP (Model Context Protocol) on the daemon's own http port at /mcp.
// Each session gets its own random bearer secret, passed to the agent in ACP `session/new` / `session/load`. The secret
// tells us which session (and so which project) is calling: the AI may read every project's notes, but writes only in
// its session's own project, and never in a personal one. The port can be reachable through the tunnel, so the secret
// is the only gate: anything without a known secret gets 401.
import { execFileSync } from 'node:child_process';
import { randomBytes, timingSafeEqual } from 'node:crypto';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { basename, dirname, sep } from 'node:path';

import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { StreamableHTTPServerTransport } from '@modelcontextprotocol/sdk/server/streamableHttp.js';
import { z } from 'zod';

import { DESIGN_HTML_MAX, KNOWLEDGE_NOTE_BYTES, LOCALHOST } from './constants/index.ts';
import { registerBoardTools, type BoardToolDeps } from './boardmcp.ts';
import type { CodeMap } from './codemap/index.ts';
import { registerCodeTools } from './codemap/tools.ts';
import type { BrowserManager } from './browser/manager.ts';
import { registerBrowserTools } from './browser/tools.ts';
import type { Knowledge } from './knowledge.ts';
import { isPersonal, parseNote } from './knowledgenotes.ts';
import { projectDir } from './knowledgenotewrite.ts';
import { daemonVersion } from './version.ts';

export const MCP_PATH = '/mcp';
const SERVER_NAME = 'rc-notes';
const GIT_TIMEOUT_MS = 5_000;
/**
 * The largest request body: the biggest note or design (`design_add` HTML), doubled because JSON escaping can grow it
 * (quotes, newlines, `\uXXXX`), plus room for the JSON-RPC envelope. Each tool checks its own limit with a clear message.
 */
export const MCP_MAX_BODY = 2 * Math.max(KNOWLEDGE_NOTE_BYTES, DESIGN_HTML_MAX) + 64 * 1024;

const GUIDE = "These are the user's own long-term Markdown notes (an Obsidian-style vault), one folder per project. "
  + 'Use when the user asks to note/remember something, or when you learn something worth keeping for future sessions.';

/**
 * The notes project of a session folder: its folder name, except for rc worktrees (`../.rc-worktrees/<repo>-<slug>`),
 * which map back to the main repo's folder name so their notes land with the real project.
 */
export function sessionProject(cwd: string): string {
  return basename(boardHome(cwd));
}

/** The folder a session's boards live in: its own folder, except rc worktrees, which use the main repo's folder. */
export function boardHome(cwd: string): string {
  if (!cwd.split(sep).includes('.rc-worktrees')) return cwd;
  try {
    const common = execFileSync('git', ['rev-parse', '--path-format=absolute', '--git-common-dir'], {
      cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: GIT_TIMEOUT_MS,
    }).trim();
    return (common && dirname(common)) || cwd;
  } catch { return cwd; }
}

type Caller = { key: string; project: string; cwd: string; home: string; boardTools: boolean };
type Reply = { content: { type: 'text'; text: string }[]; isError?: true };

const ok = (text: string): Reply => ({ content: [{ type: 'text', text }] });
const fail = (text: string): Reply => ({ content: [{ type: 'text', text }], isError: true });
const where = (x: { title: string; project?: string }) => (x.project ? `${x.title} (${x.project})` : x.title);
/** `written:<project>/…/<title>.md` → `<title> (<project>)`. */
const named = (id: string, project: string) => where({ title: id.slice(id.lastIndexOf('/') + 1).replace(/\.md$/i, ''), project });

export class NotesMcp {
  private readonly k: Knowledge;
  private readonly port: () => number;
  /** secret → the session it was given to; one secret per session (a new one replaces the old). */
  private readonly callers = new Map<string, Caller>();

  private readonly boards: BoardToolDeps | undefined;
  private readonly code: CodeMap | undefined;

  private readonly browser: BrowserManager | undefined;

  constructor(k: Knowledge, port: () => number, boards?: BoardToolDeps, code?: CodeMap, browser?: BrowserManager) {
    this.browser = browser;
    this.k = k;
    this.port = port;
    this.boards = boards;
    this.code = code;
  }

  /**
   * The `mcpServers` entries for a session's ACP `session/new` / `session/load`. The note tools appear only while the
   * knowledge graph is on, the board tools unless [o.boardTools] is false (rc's own design sessions), the code map
   * tools always (they're local and free, like Grep); none → no server.
   */
  serverFor(sessionKey: string, cwd: string, o: { boardTools?: boolean } = {}): object[] {
    this.forget(sessionKey);
    const boardTools = o.boardTools !== false && (!!this.boards || !!this.browser);
    if (!this.k.enabled && !boardTools && !this.code) return []; // no tools at all: an MCP server without tools can't even list them
    const secret = randomBytes(32).toString('hex');
    const home = boardHome(cwd);
    this.callers.set(secret, { key: sessionKey, project: basename(home), cwd, home, boardTools });
    return [{
      type: 'http', name: SERVER_NAME, url: `http://${LOCALHOST}:${this.port()}${MCP_PATH}`,
      headers: [{ name: 'authorization', value: `Bearer ${secret}` }],
    }];
  }

  /** The session ended: its secret stops working. */
  forget(sessionKey: string): void {
    for (const [secret, c] of this.callers) if (c.key === sessionKey) this.callers.delete(secret);
  }

  /** Handles `/mcp` (false for any other path). One stateless MCP server per request. */
  async handle(req: IncomingMessage, res: ServerResponse): Promise<boolean> {
    if (new URL(req.url ?? '/', 'http://x').pathname !== MCP_PATH) return false;
    const caller = this.callerOf(req.headers.authorization);
    if (!caller) {
      res.writeHead(401, { 'content-type': 'application/json' }).end('{"error":"unauthorized"}');
      return true;
    }
    if (req.method !== 'POST' && req.method !== 'GET' && req.method !== 'DELETE') {
      res.writeHead(405, { allow: 'GET, POST, DELETE' }).end();
      return true;
    }
    const server = this.server(caller);
    const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined, maxRequestBodySize: MCP_MAX_BODY });
    res.on('close', () => { void transport.close(); void server.close(); });
    await server.connect(transport);
    await transport.handleRequest(req, res);
    return true;
  }

  /** Compares the bearer secret with every known one in constant time (no early exit on a match). */
  private callerOf(header: string | undefined): Caller | undefined {
    const m = /^Bearer ([0-9a-f]{64})$/.exec(header ?? '');
    if (!m) return undefined;
    const got = Buffer.from(m[1]!, 'utf8');
    let found: Caller | undefined;
    for (const [secret, c] of this.callers) {
      if (timingSafeEqual(Buffer.from(secret, 'utf8'), got)) found = c;
    }
    return found;
  }

  /** Refuses a write anywhere but the session's own project; the personal check comes first so its message wins. */
  private writable(caller: Caller, project: string | undefined): string {
    const target = project ?? caller.project;
    if (target !== caller.project) {
      const vault = this.k.notesVault();
      if (vault) {
        projectDir(vault, target); // a plain folder name, inside the vault
        if (isPersonal(vault, target)) throw new Error(`"${target}" is the user's personal notes project; you can read it but not change it.`);
      }
      throw new Error(`You can only write notes in "${caller.project}" from this session.`);
    }
    return target;
  }

  /** The note called [title] in exactly [project], or null. */
  private noteIn(title: string, project: string) {
    const n = this.k.findNote(title, [project]);
    return n && n.project === project ? n : null;
  }

  private run(fn: () => Reply): Reply {
    if (!this.k.enabled) return fail('The knowledge graph is turned off in rc Settings, so the note tools are not available.');
    try { return fn(); } catch (e) { return fail((e as Error).message); }
  }

  private server(caller: Caller): McpServer {
    const s = new McpServer({ name: SERVER_NAME, version: daemonVersion().package });
    const project = z.string().optional();

    if (this.k.enabled) {
      s.registerTool('notes_search', {
        description: `Searches the user's notes (titles and text, in every project) and the knowledge graph's decisions and topics. Returns up to 20 matches with title, project and a snippet. ${GUIDE} Search before creating a note, to update an existing one instead.`,
        inputSchema: { query: z.string().describe('Words to look for'), project: project.describe(`Project to rank first (default: "${caller.project}")`) },
      }, async (a) => this.run(() => {
        const hits = this.k.searchForAi(a.query, a.project ?? caller.project, 20);
        if (!hits.length) return ok('No notes match.');
        return ok(hits.map((h) => `- ${where(h)}${h.type === 'note' ? '' : ` [${h.type}]`}: ${h.snippet}`).join('\n'));
      }));

      s.registerTool('note_read', {
        description: `Reads one of the user's notes in full (Markdown), with its links and backlinks. Works in every project, the user's personal ones too. ${GUIDE}`,
        inputSchema: { title: z.string().describe('Note title (any case)'), project: project.describe(`Project to look in first (then "${caller.project}", then any)`) },
      }, async (a) => this.run(() => {
        const n = this.k.findNote(a.title, [a.project, caller.project]);
        if (!n) return fail(`No note called "${a.title}".`);
        const r = this.k.notes.read(n.id);
        const l = this.k.noteLinks(n.id);
        const list = (xs: { title: string; project?: string }[]) => (xs.length ? xs.map(where).join(', ') : 'none');
        return ok([
          `# ${r.title} (${r.project}${r.personal ? ", the user's personal project: read only" : ''})`, '', r.body, '',
          `Links: ${list(l.links)}`, `Backlinks: ${list(l.backlinks)}`,
        ].join('\n'));
      }));

      s.registerTool('note_create', {
        description: `Creates a new note in this session's project ("${caller.project}"). ${GUIDE} Link other notes with [[Title]].`,
        inputSchema: { title: z.string().describe('Note title (also the file name)'), body: z.string().describe('Markdown text'), project: project.describe(`Must be "${caller.project}" (the default)`) },
      }, async (a) => this.run(() => {
        const p = this.writable(caller, a.project);
        const r = this.k.notes.save({ project: p, title: a.title, body: a.body }, 'ai');
        return ok(`Created ${named(r.id, p)}.`);
      }));

      s.registerTool('note_update', {
        description: `Replaces the text of an existing note in this session's project ("${caller.project}"); its front matter is kept. Read it first. If the note changed meanwhile, the other version is kept in the notes trash. ${GUIDE}`,
        inputSchema: { title: z.string().describe('Note title (any case)'), body: z.string().describe('The new Markdown text'), project: project.describe(`Must be "${caller.project}" (the default)`) },
      }, async (a) => this.run(() => {
        const p = this.writable(caller, a.project);
        const n = this.noteIn(a.title, p);
        if (!n) return fail(`No note called "${a.title}" in "${p}". Use note_create to make it.`);
        const cur = this.k.notes.read(n.id);
        const keep = parseNote(a.body).frontMatter ? '' : parseNote(cur.body).frontMatter;
        const r = this.k.notes.save({ project: p, title: cur.title, body: keep + a.body, id: n.id, baseHash: cur.hash }, 'ai');
        return ok(`Updated ${where(n)}.${r.conflict ? ' It had changed meanwhile; that version was moved to the notes trash.' : ''}`);
      }));

      s.registerTool('note_append', {
        description: `Adds text to the end of a note in this session's project ("${caller.project}"), creating the note if it does not exist. ${GUIDE}`,
        inputSchema: { title: z.string().describe('Note title (any case)'), text: z.string().describe('Markdown text to add'), project: project.describe(`Must be "${caller.project}" (the default)`) },
      }, async (a) => this.run(() => {
        if (!a.text.trim()) return fail('Nothing to append.');
        const p = this.writable(caller, a.project);
        const n = this.noteIn(a.title, p);
        if (!n) {
          const r = this.k.notes.save({ project: p, title: a.title, body: `${a.text.trim()}\n` }, 'ai');
          return ok(`Created ${named(r.id, p)}.`);
        }
        const cur = this.k.notes.read(n.id);
        const r = this.k.notes.save({ project: p, title: cur.title, body: `${cur.body.replace(/\s+$/, '')}\n\n${a.text.trim()}\n`, id: n.id, baseHash: cur.hash }, 'ai');
        return ok(`Added to ${where(n)}.${r.conflict ? ' It had changed meanwhile; that version was moved to the notes trash.' : ''}`);
      }));
    }
    if (caller.boardTools && this.boards) registerBoardTools(s, { home: caller.home, sessionKey: caller.key }, this.boards);
    if (caller.boardTools && this.browser) registerBrowserTools(s, caller.key, this.browser); // not for rc's own design sessions
    if (this.code) registerCodeTools(s, { cwd: caller.cwd }, this.code);

    return s;
  }
}
