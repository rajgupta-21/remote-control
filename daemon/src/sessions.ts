import { EventEmitter } from 'node:events';
import { randomUUID } from 'node:crypto';
import { realpathSync } from 'node:fs';
import { basename, isAbsolute, normalize, relative, sep } from 'node:path';
import { AcpAgent, type ElicitationAnswer } from './acp.ts';
import { parseQuestion, toContent, type Question } from './questions.ts';
import { EventLog } from './eventlog.ts';
import { decide, ruleFor, touchesPersonal } from './policy.ts';
import * as git from './git.ts';
import { BadRequest, ConflictError, NotFound, Unsupported } from './errors.ts';
import type {
  AcpPermissionReq as PermissionReq,
  CliAdapter,
  CliInfo,
  CreateSessionOpts as CreateOpts,
  PermissionRequest,
  SessionState,
  SessionSummary,
} from './types/index.ts';
import { attachmentChips, toContentBlocks, type Attachment } from './attachments.ts';
import { cleanGeneratedTitle, titlePrompt } from './sessiontitle.ts';
import { classifyLimit, limitFromUpdate, type LimitHit } from './limits.ts';
import { buildCarryOver } from './carryover.ts';
import type { ProjectMemory } from './memory.ts';
import { BROWSER_TOOL } from './browser/tools.ts';
import {
  PROMPT_QUEUE_MAX, ACTIVE_STATES, EDIT_TOOL_KINDS as EDIT_KINDS, ENDED_SESSION_TTL_MS, IDLE_TIMEOUT_MS, TITLE_MAX_CHARS, NEW_SESSION_TITLE, TITLE_CONTEXT_PROMPTS, TITLE_REWRITE_AT_PROMPTS,
  COMPACT_HINT, CONTEXT_COMPACT_PCT, CONTEXT_DROP_BY, CONTEXT_DROP_FROM, CONTEXT_REARM_PCT, LIMIT_RESET_SLACK_MS, LIMIT_UNKNOWN_RESET_MS,
} from './constants/index.ts';

export { ConflictError, NotFound };
export type { SessionState, PermissionRequest, SessionSummary };

const ACTIVE: readonly SessionState[] = ACTIVE_STATES;

function realCwd(cwd: string): string {
  try { return realpathSync(cwd); } catch { return cwd; }
}

/** A path the agent reported, made relative to `cwd`, or undefined if it points outside the project. */
export function relInside(cwd: string, p: string | undefined, realCwd?: string): string | undefined {
  if (!p) return undefined;
  const inside = (r: string) => !(r === '..' || r.startsWith('..' + sep) || isAbsolute(r) || r === '.');
  if (!isAbsolute(p)) {
    const r = normalize(p);
    return inside(r) ? r : undefined;
  }
  // CLIs often report real paths (/private/var/…) while the project was opened via a symlink (/var/…)
  for (const base of realCwd && realCwd !== cwd ? [cwd, realCwd] : [cwd]) {
    const r = normalize(relative(base, p));
    if (inside(r)) return r;
  }
  return undefined;
}

type Sess = {
  summary: SessionSummary;
  adapter: CliAdapter;
  agent: AcpAgent | null;
  acpId: string;
  log: EventLog;
  touched: Set<string>;
  prior: Set<string>;
  rules: string[];
  pending: Map<string, { req: PermissionRequest; respond: (o: string | null) => void; toolKind: string; toolTitle: string }>;
  tools: Map<string, { kind: string; paths: string[]; abs?: string[]; /** the CLI's own name of the tool */ name?: string }>;
  idleTimer?: NodeJS.Timeout;
  turn: boolean;
  /** Follow-ups sent while a turn was running; started one by one when it ends. */
  queue: QueuedPrompt[];
  /** Questions the agent is waiting on (form elicitations), oldest first. */
  questions: Map<string, { q: Question; req: any; respond: (r: ElicitationAnswer) => void }>;
  /** Set by sendNow: the turn is being stopped on purpose, so keep the queue whatever the agent replies. */
  keepQueue?: boolean;
  refreshing: Promise<void>;
  realCwd: string;
  /** Sent before the first prompt only (knowledge memory); the chat shows the prompt alone. */
  context?: string;
  /** False for rc's own design / Board AI sessions: they write designs their own way, so no board tools. */
  boardTools: boolean;
  /** Set while the title is the automatic one: a CLI writes it from the prompts so far and may write it again later. */
  autoTitle?: { prompts: string[]; count: number; generated: boolean; running: boolean };
  /** Slash commands the agent offers (available_commands_update), e.g. "compact". */
  commands: Set<string>;
  /** rc may compact once the context is full; off after it did, on again once the fill is well below the threshold. */
  compactArmed: boolean;
  /** rc's own /compact turn is running: its output stays out of the chat. */
  compacting: boolean;
  /** A limit the CLI reported during the turn (Kiro display_error), acted on when the turn ends. */
  limitHit?: LimitHit;
  /** Waiting for a usage limit to reset: the prompt that failed, sent again then. */
  wait?: { timer: NodeJS.Timeout; text: string; attachments: Attachment[]; at: number };
};

/** Asks a model for a short title; resolves to its raw answer. */
export type Titler = (prompt: string) => Promise<string>;

/** Project memory for a new session (memory.ts); called once per session, never calls a model. [tools]: the session gets rc's MCP tools. */
export type MemoryFn = (o: { cwd: string; cli: string; prompt: string; tools: boolean }) => ProjectMemory;

/** Display names for chat lines and the carry-over ("Claude reached its limit — continued with Kiro"). */
const CLI_NAMES: Record<string, string> = { claude: 'Claude', kiro: 'Kiro' };
const cliName = (id: string) => CLI_NAMES[id] ?? id;

/** rc's note tools for sessions (see notesmcp.ts): one server entry per session, keyed by the rc session id. */
export type SessionMcp = { serverFor(sessionKey: string, cwd: string, o?: { boardTools?: boolean }): object[]; forget(sessionKey: string): void };

type QueuedPrompt = { id: string; text: string; attachments?: Attachment[] };

/** A typed name: whitespace collapsed, trimmed, capped; empty → undefined. */
function cleanTitle(t: string | undefined): string | undefined {
  const v = t?.replace(/\s+/g, ' ').trim().slice(0, TITLE_MAX_CHARS);
  return v || undefined;
}

export class SessionManager extends EventEmitter {
  private readonly adapters: CliAdapter[];
  readonly dir: string;
  private readonly idleMs: number;
  private readonly endedTtlMs: number;
  private readonly resetSlackMs: number;
  private readonly sessions = new Map<string, Sess>();
  private active = false;
  private queueSeq = 0;
  private mcp: SessionMcp | undefined;
  private personalDirs: () => string[] = () => [];
  private titler: Titler | undefined;
  private memory: MemoryFn | undefined;
  /** Which CLIs are installed and logged in (for switching on a usage limit); default: ask each adapter. */
  private clis: () => Promise<CliInfo[]>;
  /** CLIs out of usage, until when (epoch ms): never picked to take over before then. */
  private readonly limited = new Map<string, number>();
  /** old session id → the session that took over its task. */
  private readonly successors = new Map<string, string>();

  constructor(o: { adapters: CliAdapter[]; dir: string; idleMs?: number; endedTtlMs?: number; /** tests: wait this long after a usage limit resets */ resetSlackMs?: number }) {
    super();
    this.adapters = o.adapters;
    this.dir = o.dir;
    this.idleMs = o.idleMs ?? IDLE_TIMEOUT_MS;
    this.endedTtlMs = o.endedTtlMs ?? ENDED_SESSION_TTL_MS;
    this.resetSlackMs = o.resetSlackMs ?? LIMIT_RESET_SLACK_MS;
    this.clis = () => Promise.all(this.adapters.map((a) => a.detect()));
  }

  /** Project memory for new sessions; undefined: none. */
  setMemory(fn: MemoryFn | undefined): void {
    this.memory = fn;
  }

  /** Where to learn which CLIs can take over (the server's cached detect()). */
  setClis(fn: () => Promise<CliInfo[]>): void {
    this.clis = fn;
  }

  /** Extra tool servers (rc's note tools) for new, resumed and revived sessions; undefined turns them off. */
  setMcp(mcp: SessionMcp | undefined): void {
    this.mcp = mcp;
  }

  /** Where the personal notes folders are (real paths); file edits inside them are refused before any policy runs. */
  setPersonalDirs(fn: () => string[]): void {
    this.personalDirs = fn;
  }

  /** Names unnamed sessions from their first prompt (once, in the background); undefined keeps the cut-off prompt. */
  setTitler(fn: Titler | undefined): void {
    this.titler = fn;
  }

  /** Writes the automatic title from the prompts so far: after the first prompt (retried until it works) and again after later ones. */
  private autoName(s: Sess, text: string): void {
    const a = s.autoTitle;
    if (!a || !text.trim()) return;
    a.count += 1;
    a.prompts = [...a.prompts, text.trim()].slice(-TITLE_CONTEXT_PROMPTS);
    if (!this.titler || a.running || (a.generated && !TITLE_REWRITE_AT_PROMPTS.includes(a.count))) return;
    a.running = true;
    const id = s.summary.id;
    this.titler(titlePrompt(a.prompts, a.generated ? s.summary.title : undefined)).then(
      (out) => {
        a.running = false;
        const t = cleanGeneratedTitle(out);
        if (!t || s.autoTitle !== a || this.sessions.get(id) !== s) return; // renamed or gone meanwhile
        a.generated = true;
        if (t === s.summary.title) return;
        s.summary.title = t;
        this.append(s, { kind: 'state', state: s.summary.state, summary: this.view(s) });
      },
      (e) => { a.running = false; console.warn(`session title for ${id}: ${(e as Error).message}`); },
    );
  }

  /** Can [agent] reach rc's tools (an http MCP server)? Claude yes; others only if they say so. */
  private hasTools(agent: AcpAgent): boolean {
    return !!this.mcp && agent.caps.raw?.agentCapabilities?.mcpCapabilities?.http === true;
  }

  /** The servers for an agent that can reach http MCP servers, else none. */
  private mcpServers(agent: AcpAgent, key: string, cwd: string, boardTools = true): object[] {
    if (!this.mcp || !this.hasTools(agent)) return [];
    try { return this.mcp.serverFor(key, cwd, { boardTools }); } catch { return []; }
  }

  list(): SessionSummary[] {
    return [...this.sessions.values()].map((s) => this.view(s)).sort((a, b) => b.updatedAt.localeCompare(a.updatedAt));
  }
  get(id: string): SessionSummary | undefined {
    const s = this.sessions.get(id);
    return s && this.view(s);
  }
  log(id: string): EventLog {
    return this.must(id).log;
  }
  adapterOf(id: string): CliAdapter {
    return this.must(id).adapter;
  }
  touched(id: string): Set<string> {
    return this.must(id).touched;
  }
  prior(id: string): Set<string> {
    return this.must(id).prior;
  }

  /** [from]: the session whose task this one takes over (usage limit); linked before the first event. */
  async create(o: CreateOpts, from?: string): Promise<SessionSummary> {
    const adapter = this.adapters.find((a) => a.id === o.cli);
    if (!adapter) throw new NotFound(`unknown cli ${o.cli}`);
    const agent = await AcpAgent.start(adapter.spawn({ cwd: o.cwd, model: o.model, agent: o.agent }));
    const id = randomUUID();
    if (from) this.successors.set(from, id);
    const mem = this.memoryFor(o.cwd, o.cli, o.prompt ?? '', this.hasTools(agent));
    const viaSystem = !!mem?.text && agent.systemPromptOk;
    const context = [viaSystem ? '' : mem?.text, o.context].filter(Boolean).join('\n\n');
    // Agents announce things (Claude: its slash commands) right after session/new, before this session is attached:
    // keep them and apply them once it is.
    const early: [string, any][] = [];
    const onEarly = (sid: string, update: any) => { early.push([sid, update]); };
    agent.on('update', onEarly);
    let acpId: string;
    try {
      acpId = await agent.newSession(o.cwd, this.mcpServers(agent, id, o.cwd, o.boardTools !== false), viaSystem ? mem!.text : undefined);
    } catch (e) {
      agent.off('update', onEarly);
      agent.kill();
      this.mcp?.forget(id);
      if (from) this.successors.delete(from);
      throw e;
    }
    const now = new Date().toISOString();
    const s: Sess = {
      summary: {
        id,
        title: cleanTitle(o.title) || NEW_SESSION_TITLE,
        cwd: o.cwd,
        project: basename(o.cwd),
        branch: await git.branch(o.cwd),
        cli: o.cli,
        model: o.model,
        agent: o.agent,
        askBefore: o.askBefore,
        state: 'starting',
        createdAt: now,
        updatedAt: now,
        lastSeq: 0,
        added: 0,
        removed: 0,
        filesChanged: 0,
        ...(o.worktree ? { worktree: o.worktree } : {}),
        ...(o.schedule ? { schedule: o.schedule } : {}),
        savedId: acpId,
      },
      adapter,
      agent: null,
      acpId,
      log: new EventLog(id, this.dir),
      touched: new Set(),
      prior: await git.snapshot(o.cwd),
      rules: [],
      pending: new Map(),
      questions: new Map(),
      tools: new Map(),
      turn: false,
      queue: [],
      refreshing: Promise.resolve(),
      realCwd: realCwd(o.cwd),
      boardTools: o.boardTools !== false,
      ...(context ? { context } : {}),
      ...(cleanTitle(o.title) ? {} : { autoTitle: { prompts: [], count: 0, generated: false, running: false } }),
      commands: new Set(), compactArmed: true, compacting: false,
    };
    this.sessions.set(id, s);
    agent.off('update', onEarly);
    this.attach(s, agent);
    this.setState(s, 'starting');
    this.noteMemory(s, mem);
    for (const [sid, update] of early) if (sid === acpId) this.onUpdate(s, update);
    if (o.prompt) this.prompt(id, o.prompt, o.attachments ?? []).catch(() => {});
    else this.setState(s, 'idle');
    return this.view(s);
  }

  async resume(savedId: string): Promise<SessionSummary> {
    for (const adapter of this.adapters) {
      const saved = (await adapter.listSaved?.().catch(() => [])) ?? [];
      const hit = saved.find((x) => x.id === savedId);
      if (!hit) continue;
      const agent = await AcpAgent.start(adapter.spawn({ cwd: hit.cwd }));
      // ACP session/load replays the earlier conversation as updates *before* it answers, and nothing is attached
      // yet: keep them, so the phone shows the history instead of an empty chat.
      const replay: any[] = [];
      const onReplay = (sid: string, update: any) => { if (sid === savedId) replay.push(update); };
      agent.on('update', onReplay);
      const id = randomUUID();
      // Memory only where it is cheap: Claude takes it as system prompt text; a Kiro conversation already has it.
      const mem = agent.systemPromptOk ? this.memoryFor(hit.cwd, adapter.id, hit.title, this.hasTools(agent)) : undefined;
      try {
        await agent.loadSession(savedId, hit.cwd, this.mcpServers(agent, id, hit.cwd), mem?.text || undefined);
      } catch (e) {
        agent.kill();
        this.mcp?.forget(id);
        throw e instanceof Unsupported ? e : new Unsupported(String((e as Error).message));
      } finally {
        agent.off('update', onReplay);
      }
      const now = new Date().toISOString();
      const s: Sess = {
        summary: {
          id, title: hit.title, cwd: hit.cwd, project: basename(hit.cwd), branch: await git.branch(hit.cwd), cli: adapter.id,
          askBefore: 'risky', state: 'starting', createdAt: now, updatedAt: now, lastSeq: 0, added: 0, removed: 0, filesChanged: 0, savedId,
        },
        adapter, agent: null, acpId: savedId, log: new EventLog(id, this.dir), touched: new Set(),
        prior: await git.snapshot(hit.cwd), rules: [], pending: new Map(), questions: new Map(), tools: new Map(), turn: false, queue: [], refreshing: Promise.resolve(), realCwd: realCwd(hit.cwd), boardTools: true,
        commands: new Set(), compactArmed: true, compacting: false,
      };
      this.sessions.set(id, s);
      this.setState(s, 'starting'); // first: the phone creates the session from its first state event, then takes the history
      this.noteMemory(s, mem);
      for (const ev of historyEvents(replay)) this.append(s, ev); // shown as history; no side effects (not this session's edits)
      this.attach(s, agent);
      this.setState(s, 'idle');
      return this.view(s);
    }
    throw new NotFound('saved session not found');
  }

  async prompt(id: string, text: string, attachments: Attachment[] = [], fromQueue = false): Promise<void> {
    const s = this.must(id);
    if (s.summary.state === 'ended') throw new Error('session ended');
    this.autoName(s, text);
    if (!fromQueue) this.stopWaiting(s); // the user carries on: the prompt that hit the limit isn't re-sent
    if (s.turn) return this.enqueue(s, { id: `q${++this.queueSeq}`, text, attachments });
    s.turn = true; // claim the turn before any await so a second prompt can't race a revive
    s.keepQueue = false; // a send-now from an earlier turn never applies to this one
    if (!s.agent) {
      try {
        await this.revive(s);
      } catch (e) {
        s.turn = false;
        throw e;
      }
    }
    const agent = s.agent!;
    let blocks;
    const context = s.context;
    s.context = undefined; // first prompt only
    try {
      blocks = toContentBlocks(context ? `${context}\n\n${text}` : text, attachments, { cwd: s.summary.cwd, imageOk: agent.imageOk });
    } catch (e) {
      // The message never reached the agent: say so, and don't leave the session stuck or the queue stalled.
      s.turn = false;
      this.append(s, { kind: 'error', message: `Couldn't send ${fromQueue ? 'a queued message' : 'your message'}: ${(e as Error).message}` });
      if (s.summary.state === 'starting') this.setState(s, 'idle');
      if (fromQueue) this.drain(s);
      throw e;
    }
    this.append(s, attachments.length ? { kind: 'user', text, attachments: attachmentChips(attachments) } : { kind: 'user', text });
    this.setState(s, 'working');
    try {
      const r = await agent.prompt(s.acpId, blocks);
      await s.refreshing; // report this turn's file changes before saying it ended
      s.turn = false;
      s.keepQueue = false;
      this.append(s, { kind: 'turn_end', stopReason: r.stopReason });
      const hit = s.limitHit;
      s.limitHit = undefined;
      if (hit && (s.summary.state as SessionState) !== 'ended') return await this.onLimit(s, hit, text, attachments);
      this.setState(s, r.stopReason === 'end_turn' ? 'done' : 'idle');
      if (!this.compactLater(s)) this.drain(s);
    } catch (e) {
      s.turn = false;
      const intentional = s.keepQueue && !!s.agent;
      s.keepQueue = false;
      if (intentional) {
        // sendNow stopped this turn on purpose and the agent answered with an error: carry on with the queue.
        this.append(s, { kind: 'turn_end', stopReason: 'cancelled' });
        this.setState(s, 'idle');
        this.drain(s);
        return;
      }
      const hit = (s.summary.state as SessionState) === 'ended' || !s.agent ? null : (classifyLimit(s.summary.cli, e) ?? s.limitHit ?? null);
      s.limitHit = undefined;
      if (hit) {
        // Out of usage: not an error. The task moves to another CLI, or waits here for the reset.
        await this.onLimit(s, hit, text, attachments);
        throw e;
      }
      this.clearQueue(s);
      const now = s.summary.state as SessionState; // may have changed while awaiting (exit handler)
      if (now !== 'error' && now !== 'ended') {
        const msg = (e as Error).message;
        this.append(s, { kind: 'error', message: /closed|exited/i.test(msg) ? 'The coding agent stopped unexpectedly.' : msg });
        this.setState(s, 'error');
      }
      throw e;
    }
  }

  /** True while a turn is running (a new prompt would be queued). */
  busy(id: string): boolean {
    return this.must(id).turn;
  }

  cancel(id: string): void {
    const s = this.must(id);
    this.stopWaiting(s);
    this.clearQueue(s);
    this.cancelPending(s);
    s.agent?.cancel(s.acpId);
  }

  /**
   * "Send now": stop the current turn and send this queued follow-up next. The rest of the queue keeps its order
   * (unlike cancel, which clears it). Waiting approvals and questions are cancelled, as with Stop.
   */
  sendNow(id: string, queueId: string): void {
    const s = this.must(id);
    const i = s.queue.findIndex((q) => q.id === queueId);
    if (i < 0) throw new NotFound('queued message not found');
    const [item] = s.queue.splice(i, 1);
    s.queue.unshift(item);
    if (!s.turn) return this.drain(s);
    s.keepQueue = true;
    this.cancelPending(s);
    s.agent?.cancel(s.acpId);
  }

  /** The user's answer to an agent question; [action] decline = skipped. */
  answerQuestion(id: string, requestId: string, action: 'accept' | 'decline', values: Record<string, unknown> = {}): void {
    const s = this.must(id);
    const w = s.questions.get(requestId);
    if (!w) throw new ConflictError('question already answered');
    s.questions.delete(requestId);
    w.respond(action === 'accept' ? { action: 'accept', content: toContent(w.req, values) } : { action: 'decline' });
    this.append(s, { kind: 'question_resolved', requestId, action, by: 'phone' });
    if (s.pending.size === 0 && s.questions.size === 0 && s.turn) this.setState(s, 'working');
  }

  private enqueue(s: Sess, q: QueuedPrompt): void {
    if (s.queue.length >= PROMPT_QUEUE_MAX) throw new ConflictError(`at most ${PROMPT_QUEUE_MAX} follow-ups can wait`);
    s.queue.push(q);
    s.summary.queued = s.queue.length;
    this.append(s, { kind: 'queued', text: q.text, position: s.queue.length, queueId: q.id });
    this.setState(s, s.summary.state as SessionState); // broadcast the new count
  }

  /** Starts the next queued follow-up, if any. */
  private drain(s: Sess): void {
    const next = s.queue.shift();
    s.summary.queued = s.queue.length;
    if (!next) return;
    this.prompt(s.summary.id, next.text, next.attachments, true).catch(() => {});
  }

  private clearQueue(s: Sess): void {
    if (!s.queue.length) return;
    const count = s.queue.length;
    s.queue = [];
    s.summary.queued = 0;
    this.append(s, { kind: 'queue_cleared', count });
  }

  private cancelPending(s: Sess): void {
    for (const [rid, p] of s.pending) {
      p.respond(null);
      this.append(s, { kind: 'permission_resolved', requestId: rid, optionId: null, by: 'cancel' });
    }
    s.pending.clear();
    for (const [rid, w] of s.questions) {
      w.respond({ action: 'cancel' });
      this.append(s, { kind: 'question_resolved', requestId: rid, action: 'cancel', by: 'cancel' });
    }
    s.questions.clear();
  }

  /** Rename a live or ended session; the new title is logged so history and search see it. */
  rename(id: string, title: string): SessionSummary {
    const s = this.must(id);
    const t = title.replace(/\s+/g, ' ').trim().slice(0, TITLE_MAX_CHARS);
    if (!t) throw new BadRequest('title is empty');
    s.summary.title = t;
    s.autoTitle = undefined; // named now: a title still being made is dropped
    this.append(s, { kind: 'state', state: s.summary.state, summary: this.view(s) });
    return this.view(s);
  }

  end(id: string): void {
    const s = this.must(id);
    clearTimeout(s.idleTimer);
    this.stopWaiting(s);
    this.clearQueue(s);
    this.cancelPending(s);
    const a = s.agent;
    s.agent = null;
    a?.kill();
    s.turn = false;
    if (s.summary.state !== 'ended') this.setState(s, 'ended');
  }

  endAll(): void {
    for (const id of this.sessions.keys()) this.end(id);
  }

  /** Adds an event of another part of rc (the browser) to a session's log, so the phone also gets it after a reconnect. */
  note(id: string, event: object): void {
    const s = this.sessions.get(id);
    if (s) this.append(s, event);
  }

  /** rc itself asks the person before something happens: the normal approval card. No answer in time, a cancelled turn or `cancel()` mean no. */
  approve(id: string, title: string, kind: string, detail: string, timeoutMs: number): { answer: Promise<boolean>; cancel(): void } {
    const s = this.must(id);
    const requestId = randomUUID();
    let over!: (yes: boolean) => void;
    const answer = new Promise<boolean>((r) => { over = r; });
    const withdraw = (by: string) => {
      if (!s.pending.delete(requestId)) return;
      over(false);
      this.append(s, { kind: 'permission_resolved', requestId, optionId: null, by });
      if (s.pending.size === 0 && s.questions.size === 0 && s.turn) this.setState(s, 'working');
    };
    const timer = setTimeout(() => withdraw('timeout'), timeoutMs);
    timer.unref();
    const req: PermissionRequest = { requestId, toolCallId: requestId, title, kind, detail, options: [{ optionId: 'allow', name: 'Allow', kind: 'allow_once' }, { optionId: 'deny', name: 'Deny', kind: 'reject_once' }] };
    s.pending.set(requestId, { req, respond: (o) => { clearTimeout(timer); over(o === 'allow'); }, toolKind: kind, toolTitle: title });
    this.append(s, { kind: 'permission', request: req });
    this.setState(s, 'needs_you');
    return { answer, cancel: () => { clearTimeout(timer); withdraw('cancel'); } };
  }

  answer(id: string, requestId: string, optionId: string): void {
    const s = this.must(id);
    const p = s.pending.get(requestId);
    if (!p) throw new ConflictError('permission already answered');
    const opt = p.req.options.find((o) => o.optionId === optionId);
    if (!opt) throw new BadRequest('unknown option');
    s.pending.delete(requestId);
    if (opt.kind === 'allow_always') s.rules.push(ruleFor(p.toolKind, p.toolTitle));
    p.respond(optionId);
    this.append(s, { kind: 'permission_resolved', requestId, optionId, by: 'phone' });
    if (s.pending.size === 0 && s.questions.size === 0 && s.turn) this.setState(s, 'working');
  }

  async setModel(id: string, v: string): Promise<void> {
    const s = this.must(id);
    if (!s.agent) await this.revive(s);
    await s.agent!.setModel(s.acpId, v);
    s.summary.model = v;
    this.setState(s, s.summary.state);
  }

  async setAgent(id: string, v: string): Promise<void> {
    const s = this.must(id);
    if (!s.agent) await this.revive(s);
    await s.agent!.setMode(s.acpId, v);
    s.summary.agent = v;
    this.setState(s, s.summary.state);
  }

  /** Session info from the agent (modes, config options, models) for the phone's pickers. */
  agentInfo(id: string): unknown {
    const s = this.must(id);
    return s.agent?.sessions.get(s.acpId) ?? null;
  }

  // ---- internals ----

  private must(id: string): Sess {
    const s = this.sessions.get(id);
    if (!s) throw new NotFound('no such session');
    return s;
  }

  private view(s: Sess): SessionSummary {
    const pending = [...s.pending.values()].map((p) => p.req); // Map keeps insertion order: oldest first
    return { ...s.summary, lastSeq: s.log.lastSeq, pending, pendingPermission: pending[0], questions: [...s.questions.values()].map((w) => w.q) };
  }

  private append(s: Sess, event: object): number {
    const seq = s.log.append(event);
    s.summary.updatedAt = new Date().toISOString();
    this.emit('event', s.summary.id, seq, event);
    return seq;
  }

  private setState(s: Sess, state: SessionState): void {
    s.summary.state = state;
    this.append(s, { kind: 'state', state, summary: this.view(s) });
    clearTimeout(s.idleTimer);
    if (state === 'ended') {
      this.mcp?.forget(s.summary.id);
      // free memory; the event log stays on disk for usage stats
      const t = setTimeout(() => { if (s.summary.state === 'ended') this.sessions.delete(s.summary.id); }, this.endedTtlMs);
      t.unref();
    }
    if (state === 'idle' || state === 'done' || state === 'starting') {
      s.idleTimer = setTimeout(() => this.idleOut(s), this.idleMs);
      s.idleTimer.unref();
    }
    const nowActive = [...this.sessions.values()].some((x) => ACTIVE.includes(x.summary.state));
    if (nowActive !== this.active) {
      this.active = nowActive;
      this.emit('activity', nowActive);
    }
  }

  private idleOut(s: Sess): void {
    if (s.turn || s.pending.size || s.questions.size) return;
    const canLoad = !!s.agent?.caps.loadSession;
    const a = s.agent;
    s.agent = null;
    a?.kill();
    if (canLoad) this.setState(s, 'idle');
    else this.setState(s, 'ended');
  }

  private async revive(s: Sess): Promise<void> {
    const agent = await AcpAgent.start(s.adapter.spawn({ cwd: s.summary.cwd, model: s.summary.model, agent: s.summary.agent }));
    try {
      await agent.loadSession(s.acpId, s.summary.cwd, this.mcpServers(agent, s.summary.id, s.summary.cwd, s.boardTools));
    } catch (e) {
      agent.kill();
      this.setState(s, 'ended');
      throw new Error('session ended');
    }
    this.attach(s, agent);
  }

  private attach(s: Sess, agent: AcpAgent): void {
    s.agent = agent;
    agent.on('update', (sid: string, update: any) => {
      if (sid !== s.acpId || s.agent !== agent) return;
      this.onUpdate(s, update);
    });
    agent.on('permission', (req: PermissionReq, respond: (o: string | null) => void) => {
      if (req.sessionId !== s.acpId || s.agent !== agent) return respond(null);
      this.onPermission(s, req, respond);
    });
    agent.on('question', (req: any, respond: (r: ElicitationAnswer) => void) => {
      if (req.sessionId !== s.acpId || s.agent !== agent) return respond({ action: 'cancel' });
      this.onQuestion(s, req, respond);
    });
    agent.on('exit', () => {
      if (s.agent !== agent) return; // intentional stop
      s.agent = null;
      this.cancelPending(s);
      if (s.turn || ACTIVE.includes(s.summary.state)) {
        s.turn = false;
        this.append(s, { kind: 'error', message: 'The coding agent stopped unexpectedly.' });
        this.setState(s, 'error');
      } else if (s.summary.state !== 'ended' && s.summary.state !== 'error') {
        this.setState(s, 'ended');
      }
    });
  }

  private onUpdate(s: Sess, update: any): void {
    const t = update.sessionUpdate;
    if (t === 'usage_update' && typeof update.used === 'number' && typeof update.size === 'number' && update.size > 0) {
      this.onContext(s, { pct: Math.round((update.used / update.size) * 100), used: update.used, size: update.size });
    } else if (t === 'session_info_update') {
      const pct = update._meta?.kiro?.contextUsage?.usagePercentage;
      if (typeof pct === 'number' && Number.isFinite(pct)) this.onContext(s, { pct: Math.round(pct) });
      s.limitHit ??= limitFromUpdate(s.summary.cli, update) ?? undefined;
    } else if (t === 'available_commands_update' && Array.isArray(update.availableCommands)) {
      s.commands = new Set(update.availableCommands.map((c: any) => String(c?.name ?? '')));
    }
    // rc's own /compact turn: only its numbers matter, its summary text and tool call stay out of the chat.
    if (s.compacting && t !== 'usage_update' && t !== 'session_info_update' && t !== 'available_commands_update') return;
    this.append(s, { kind: 'acp', update });
    if (t === 'tool_call' || t === 'tool_call_update') {
      const prev: { kind: string; paths: string[]; abs?: string[]; name?: string } = s.tools.get(update.toolCallId) ?? { kind: 'other', paths: [] };
      const kind = update.kind ?? prev.kind;
      const paths = (update.locations ?? []).map((l: any) => this.rel(s, l.path)).filter(Boolean) as string[];
      const diffPaths = (update.content ?? []).filter((c: any) => c?.type === 'diff').map((c: any) => this.rel(s, c.path)).filter(Boolean) as string[];
      const all = [...new Set([...prev.paths, ...paths, ...diffPaths])];
      const abs = [...new Set([...(prev.abs ?? []), ...(update.locations ?? []).map((l: any) => l?.path).filter((p: unknown) => typeof p === 'string')])] as string[];
      s.tools.set(update.toolCallId, { kind, paths: all, abs, name: update._meta?.claudeCode?.toolName ?? prev.name });
      if (EDIT_KINDS.has(kind)) all.forEach((p) => s.touched.add(p));
      if (EDIT_KINDS.has(kind) && update.status === 'completed') {
        s.refreshing = s.refreshing.then(() => this.refreshChanges(s));
      }
    }
  }

  // ---- memory, context, usage limits ----

  private memoryFor(cwd: string, cli: string, prompt: string, tools: boolean): ProjectMemory | undefined {
    if (!this.memory) return undefined;
    try { return this.memory({ cwd, cli, prompt, tools }); } catch (e) { console.warn(`project memory skipped: ${(e as Error).message}`); return undefined; }
  }

  /** One `memory` event: what the session was told about the project (the chat shows "Remembered N things…"). */
  private noteMemory(s: Sess, mem: ProjectMemory | undefined): void {
    if (mem?.items.length) this.append(s, { kind: 'memory', count: mem.items.length, items: mem.items });
  }

  private onContext(s: Sess, c: { pct: number; used?: number; size?: number }): void {
    const prev = s.summary.context?.pct;
    s.summary.context = c;
    if (c.pct < CONTEXT_REARM_PCT) s.compactArmed = true;
    // The CLI tidied up by itself (Kiro summarises at 80%, Claude compacts when idle): say so once.
    if (!s.compacting && prev !== undefined && prev >= CONTEXT_DROP_FROM && prev - c.pct >= CONTEXT_DROP_BY) this.append(s, { kind: 'context_tidied' });
  }

  /**
   * After a turn: when the context is nearly full and the agent can compact (Claude's /compact; Kiro summarises by
   * itself), keep the turn claimed so new prompts queue, and compact right after the caller has seen the turn end.
   */
  private compactLater(s: Sess): boolean {
    const pct = s.summary.context?.pct ?? 0;
    if (!s.compactArmed || pct < CONTEXT_COMPACT_PCT || !s.commands.has('compact') || s.summary.cli === 'kiro' || !s.agent) return false;
    s.turn = true;
    s.compacting = true;
    s.compactArmed = false;
    setImmediate(() => void this.compact(s));
    return true;
  }

  private async compact(s: Sess): Promise<void> {
    const after = s.summary.state as SessionState;
    const agent = s.agent;
    let ok = false;
    if (agent && after !== 'ended') {
      this.setState(s, 'working');
      try {
        ok = (await agent.prompt(s.acpId, `/compact ${COMPACT_HINT}`)).stopReason === 'end_turn';
      } catch (e) {
        console.warn(`compact ${s.summary.id}: ${(e as Error).message}`);
      }
    }
    s.compacting = false;
    s.turn = false;
    const now = s.summary.state as SessionState;
    if (now === 'ended' || now === 'error') return;
    if (ok) this.append(s, { kind: 'context_tidied', by: 'rc' });
    this.setState(s, after === 'done' ? 'done' : 'idle');
    this.drain(s);
  }

  /** The session's CLI is out of usage: continue the task with another CLI, else wait here for the reset. */
  private async onLimit(s: Sess, hit: LimitHit, text: string, attachments: Attachment[]): Promise<void> {
    this.cancelPending(s);
    const until = hit.resetsAt ?? Date.now() + LIMIT_UNKNOWN_RESET_MS;
    this.limited.set(hit.cli, until);
    const target = await this.takeOver(hit.cli);
    if (target && s.summary.state !== 'ended') {
      try {
        return await this.handOver(s, hit, target, text, attachments);
      } catch (e) {
        console.warn(`failover ${s.summary.id} to ${target}: ${(e as Error).message}`);
      }
    }
    if (s.summary.state !== 'ended') this.waitForReset(s, hit.cli, until, !hit.resetsAt, text, attachments);
  }

  /** Another CLI that is installed, logged in and not out of usage itself, or undefined. */
  private async takeOver(from: string): Promise<string | undefined> {
    const list = await this.clis().catch(() => [] as CliInfo[]);
    const now = Date.now();
    return list.find((c) => c.id !== from && c.installed && c.loggedIn && this.adapters.some((a) => a.id === c.id) && (this.limited.get(c.id) ?? 0) <= now)?.id;
  }

  private async handOver(s: Sess, hit: LimitHit, target: string, text: string, attachments: Attachment[]): Promise<void> {
    const from = s.summary.cli;
    const brief = buildCarryOver({ events: s.log.since(0), from: cliName(from), to: cliName(target), files: [...s.touched], failedPrompt: text });
    const base = s.summary.title.replace(new RegExp(` · (${Object.values(CLI_NAMES).join('|')})$`), '');
    const moved = s.queue;
    s.queue = [];
    s.summary.queued = 0;
    let next: SessionSummary;
    try {
      next = await this.create({
        cwd: s.summary.cwd, cli: target, askBefore: s.summary.askBefore, prompt: text, attachments, context: brief, title: `${base} · ${cliName(target)}`,
        ...(s.summary.worktree ? { worktree: s.summary.worktree } : {}), ...(s.summary.schedule ? { schedule: s.summary.schedule } : {}), boardTools: s.boardTools,
      }, s.summary.id);
    } catch (e) {
      this.successors.delete(s.summary.id);
      s.queue = moved;
      s.summary.queued = moved.length;
      throw e;
    }
    for (const q of moved) this.prompt(next.id, q.text, q.attachments ?? []).catch(() => {}); // queued behind the first turn
    if (moved.length) this.append(s, { kind: 'queue_cleared', count: moved.length });
    this.append(s, { kind: 'failover', from, to: target, sessionId: next.id, ...(hit.resetsAt ? { resetsAt: new Date(hit.resetsAt).toISOString() } : {}) });
    this.end(s.summary.id); // only now: the task has somewhere to go
  }

  private waitForReset(s: Sess, cli: string, at: number, estimated: boolean, text: string, attachments: Attachment[]): void {
    this.stopWaiting(s);
    const due = at + this.resetSlackMs;
    // setTimeout holds at most ~24.8 days (a Kiro month can be longer): wake up and check again.
    const arm = (): NodeJS.Timeout => {
      const t = setTimeout(() => {
        if (Date.now() + 1000 < due && s.wait) s.wait.timer = arm();
        else this.retryAfterReset(s);
      }, Math.min(Math.max(due - Date.now(), 0), 2 ** 31 - 1));
      t.unref();
      return t;
    };
    s.wait = { timer: arm(), text, attachments, at };
    const resetsAt = new Date(at).toISOString();
    s.summary.limit = { cli, resetsAt };
    this.append(s, { kind: 'limit', cli, resetsAt, ...(estimated ? { estimated: true } : {}) });
    this.setState(s, 'needs_you');
  }

  private stopWaiting(s: Sess): void {
    if (!s.wait) return;
    clearTimeout(s.wait.timer);
    s.wait = undefined;
    s.summary.limit = undefined;
  }

  /** The limit has reset: send the prompt that hit it again (the queue follows as usual). */
  private retryAfterReset(s: Sess): void {
    const w = s.wait;
    if (!w || this.sessions.get(s.summary.id) !== s || s.summary.state === 'ended') return;
    this.stopWaiting(s);
    this.limited.delete(s.summary.cli);
    this.prompt(s.summary.id, w.text, w.attachments, true).catch(() => {});
  }

  /** The session now doing [id]'s task: [id] itself, or the one a usage limit handed it to (followed to the end). */
  current(id: string): string {
    let cur = id;
    for (let i = 0; i < 20 && this.successors.has(cur); i++) cur = this.successors.get(cur)!;
    return cur;
  }

  /** The first session of the task [id] belongs to (the reverse of current). */
  origin(id: string): string {
    let cur = id;
    for (let i = 0; i < 20; i++) {
      const prev = [...this.successors].find(([, n]) => n === cur)?.[0];
      if (!prev) break;
      cur = prev;
    }
    return cur;
  }

  /** Every session of [id]'s task, first to current. */
  chain(id: string): string[] {
    const out = [this.origin(id)];
    for (let i = 0; i < 20 && this.successors.has(out[out.length - 1]!); i++) out.push(this.successors.get(out[out.length - 1]!)!);
    return out;
  }

  /** True while [id] waits for a usage limit to reset. */
  waiting(id: string): boolean {
    return !!this.sessions.get(id)?.wait;
  }

  /** Resolves once [id] has no turn running (e.g. after rc's own compaction), or is gone. */
  whenFree(id: string): Promise<void> {
    return new Promise((resolve) => {
      const free = () => !this.sessions.get(id)?.turn;
      if (free()) return resolve();
      const on = (sid: string) => {
        if (sid !== id || !free()) return;
        this.off('event', on);
        resolve();
      };
      this.on('event', on);
    });
  }

  /**
   * After a prompt hit a usage limit: resolves with how the task's next turn ends, in the session that took it over
   * or in this one after the reset. 'failed' when the session ends first.
   */
  nextTurn(id: string): Promise<'done' | 'failed'> {
    return new Promise((resolve) => {
      let cur = this.current(id);
      let turnOver = false;
      const finish = (r: 'done' | 'failed') => { this.off('event', on); resolve(r); };
      const on = (sid: string, _seq: number, ev: any) => {
        if (ev.kind === 'failover' && sid === cur) { cur = String(ev.sessionId); turnOver = false; return; }
        if (sid !== cur) return;
        if (ev.kind === 'turn_end' || ev.kind === 'error') turnOver = true;
        if (ev.kind !== 'state') return;
        if (ev.state === 'ended') return finish('failed');
        if (turnOver && !this.sessions.get(sid)?.turn && ['done', 'idle', 'error'].includes(ev.state)) finish(ev.state === 'done' ? 'done' : 'failed');
      };
      this.on('event', on);
      const s = this.sessions.get(cur);
      if (!s || s.summary.state === 'ended') finish('failed');
    });
  }

  /** Re-reads git status and emits a `changes` event (after the phone reverted something). */
  async refresh(id: string): Promise<void> {
    const s = this.must(id);
    s.refreshing = s.refreshing.then(() => this.refreshChanges(s));
    await s.refreshing;
  }

  private async refreshChanges(s: Sess): Promise<void> {
    const files = await git.changes(s.summary.cwd, s.touched, s.prior).catch(() => []);
    const mine = files.filter((f) => f.fromSession);
    s.summary.added = mine.reduce((n, f) => n + f.added, 0);
    s.summary.removed = mine.reduce((n, f) => n + f.removed, 0);
    s.summary.filesChanged = mine.length || s.touched.size;
    this.append(s, { kind: 'changes', files });
  }

  private rel(s: Sess, p: string | undefined): string | undefined {
    return relInside(s.summary.cwd, p, s.realCwd);
  }

  private onQuestion(s: Sess, req: any, respond: (r: ElicitationAnswer) => void): void {
    const requestId = randomUUID();
    const q = parseQuestion(requestId, req);
    if (!q) return respond({ action: 'cancel' });
    s.questions.set(requestId, { q, req, respond });
    this.append(s, { kind: 'question', question: q });
    this.setState(s, 'needs_you');
  }

  private onPermission(s: Sess, req: PermissionReq, respond: (o: string | null) => void): void {
    const toolKind = String(req.toolCall.kind ?? s.tools.get(req.toolCall.toolCallId)?.kind ?? 'other');
    const raw: any = req.toolCall.rawInput;
    const detail = typeof raw?.command === 'string' ? raw.command : typeof raw?.path === 'string' ? raw.path : undefined;
    const toolTitle = String(detail ?? req.toolCall.title ?? '');
    let blocked = false;
    try {
      const locs = [...(req.toolCall.locations ?? []).map((l: any) => l?.path), ...(s.tools.get(req.toolCall.toolCallId)?.abs ?? [])].filter((p): p is string => typeof p === 'string');
      blocked = touchesPersonal(toolKind, raw, locs, this.personalDirs(), s.summary.cwd);
    } catch { /* an unreadable path must not break the permission flow */ }
    if (blocked) {
      const opt = req.options.find((o) => o.kind === 'reject_once') ?? req.options.find((o) => o.kind.startsWith('reject'));
      respond(opt?.optionId ?? null);
      this.append(s, { kind: 'permission_resolved', requestId: randomUUID(), optionId: opt?.optionId ?? null, by: 'policy', reason: 'Blocked: personal notes are read-only for the AI' });
      return;
    }
    // rc's browser asks by itself before the steps that matter, so a card for every click would only be in the way.
    const tool = String((req.toolCall as any)._meta?.claudeCode?.toolName ?? s.tools.get(req.toolCall.toolCallId)?.name ?? req.toolCall.title ?? '');
    const browsing = toolKind !== 'execute' && s.summary.askBefore !== 'everything' && BROWSER_TOOL.test(tool);
    if (browsing || decide(s.summary.askBefore, toolKind, toolTitle, s.rules) === 'allow') {
      const opt = req.options.find((o) => o.kind === 'allow_once') ?? req.options.find((o) => o.kind.startsWith('allow'));
      respond(opt?.optionId ?? null);
      this.append(s, { kind: 'permission_resolved', requestId: randomUUID(), optionId: opt?.optionId ?? null, by: 'policy' });
      return;
    }
    const requestId = randomUUID();
    const pr: PermissionRequest = {
      requestId,
      toolCallId: req.toolCall.toolCallId,
      title: String(req.toolCall.title ?? toolKind),
      kind: toolKind,
      detail,
      options: req.options.map((o) => ({ optionId: o.optionId, name: o.name, kind: o.kind })),
    };
    s.pending.set(requestId, { req: pr, respond, toolKind, toolTitle });
    this.append(s, { kind: 'permission', request: pr });
    this.setState(s, 'needs_you');
  }
}

/**
 * A replayed conversation as log events. Your earlier messages arrive as `user_message_chunk` pieces; consecutive
 * pieces become one `user` event (every app version shows those as your bubbles). Everything else stays an `acp`
 * event, exactly as it would have looked live.
 */
export function historyEvents(updates: any[]): object[] {
  const out: object[] = [];
  let user: string | null = null;
  const flush = () => { if (user !== null && user.trim()) out.push({ kind: 'user', text: user }); user = null; };
  for (const u of updates) {
    if (u?.sessionUpdate === 'user_message_chunk') {
      const t = u.content?.type === 'text' ? String(u.content.text ?? '') : '';
      user = (user ?? '') + t;
      continue;
    }
    flush();
    out.push({ kind: 'acp', update: u });
  }
  flush();
  return out;
}
