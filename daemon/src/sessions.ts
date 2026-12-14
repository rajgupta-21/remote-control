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
  CreateSessionOpts as CreateOpts,
  PermissionRequest,
  SessionState,
  SessionSummary,
} from './types/index.ts';
import { attachmentChips, toContentBlocks, type Attachment } from './attachments.ts';
import { cleanGeneratedTitle, titlePrompt } from './sessiontitle.ts';
import { PROMPT_QUEUE_MAX, ACTIVE_STATES, EDIT_TOOL_KINDS as EDIT_KINDS, ENDED_SESSION_TTL_MS, IDLE_TIMEOUT_MS, TITLE_MAX_CHARS } from './constants/index.ts';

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
  tools: Map<string, { kind: string; paths: string[]; abs?: string[] }>;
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
  /** Set while the title is the automatic one (cut-off prompt or folder name) and Claude may still replace it. */
  autoTitle?: { tried: boolean };
};

/** Asks a model for a short title; resolves to its raw answer. */
export type Titler = (prompt: string) => Promise<string>;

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
  private readonly sessions = new Map<string, Sess>();
  private active = false;
  private queueSeq = 0;
  private mcp: SessionMcp | undefined;
  private personalDirs: () => string[] = () => [];
  private titler: Titler | undefined;

  constructor(o: { adapters: CliAdapter[]; dir: string; idleMs?: number; endedTtlMs?: number }) {
    super();
    this.adapters = o.adapters;
    this.dir = o.dir;
    this.idleMs = o.idleMs ?? IDLE_TIMEOUT_MS;
    this.endedTtlMs = o.endedTtlMs ?? ENDED_SESSION_TTL_MS;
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

  /** Replace the automatic title with one written from [text], unless the session was named meanwhile or is gone. */
  private autoName(s: Sess, text: string): void {
    if (!s.autoTitle || s.autoTitle.tried || !this.titler || !text.trim()) return;
    s.autoTitle.tried = true;
    const id = s.summary.id;
    this.titler(titlePrompt(text)).then(
      (out) => {
        const t = cleanGeneratedTitle(out);
        if (!t || !s.autoTitle || this.sessions.get(id) !== s) return;
        this.rename(id, t);
      },
      (e) => console.warn(`session title for ${id}: ${(e as Error).message}`),
    );
  }

  /** The servers for an agent that can reach http MCP servers (Claude yes; others only if they say so), else none. */
  private mcpServers(agent: AcpAgent, key: string, cwd: string, boardTools = true): object[] {
    if (!this.mcp || agent.caps.raw?.agentCapabilities?.mcpCapabilities?.http !== true) return [];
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

  async create(o: CreateOpts): Promise<SessionSummary> {
    const adapter = this.adapters.find((a) => a.id === o.cli);
    if (!adapter) throw new NotFound(`unknown cli ${o.cli}`);
    const agent = await AcpAgent.start(adapter.spawn({ cwd: o.cwd, model: o.model, agent: o.agent }));
    const id = randomUUID();
    let acpId: string;
    try {
      acpId = await agent.newSession(o.cwd, this.mcpServers(agent, id, o.cwd, o.boardTools !== false));
    } catch (e) {
      agent.kill();
      this.mcp?.forget(id);
      throw e;
    }
    const now = new Date().toISOString();
    const s: Sess = {
      summary: {
        id,
        title: cleanTitle(o.title) || (o.prompt ? o.prompt.trim().slice(0, TITLE_MAX_CHARS) : basename(o.cwd)),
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
      ...(o.context && o.prompt ? { context: o.context } : {}),
      ...(cleanTitle(o.title) ? {} : { autoTitle: { tried: false } }),
    };
    this.sessions.set(id, s);
    this.attach(s, agent);
    this.setState(s, 'starting');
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
      try {
        await agent.loadSession(savedId, hit.cwd, this.mcpServers(agent, id, hit.cwd));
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
      };
      this.sessions.set(id, s);
      this.setState(s, 'starting'); // first: the phone creates the session from its first state event, then takes the history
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
      this.setState(s, r.stopReason === 'end_turn' ? 'done' : 'idle');
      this.drain(s);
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
    this.append(s, { kind: 'acp', update });
    const t = update.sessionUpdate;
    if (t === 'tool_call' || t === 'tool_call_update') {
      const prev: { kind: string; paths: string[]; abs?: string[] } = s.tools.get(update.toolCallId) ?? { kind: 'other', paths: [] };
      const kind = update.kind ?? prev.kind;
      const paths = (update.locations ?? []).map((l: any) => this.rel(s, l.path)).filter(Boolean) as string[];
      const diffPaths = (update.content ?? []).filter((c: any) => c?.type === 'diff').map((c: any) => this.rel(s, c.path)).filter(Boolean) as string[];
      const all = [...new Set([...prev.paths, ...paths, ...diffPaths])];
      const abs = [...new Set([...(prev.abs ?? []), ...(update.locations ?? []).map((l: any) => l?.path).filter((p: unknown) => typeof p === 'string')])] as string[];
      s.tools.set(update.toolCallId, { kind, paths: all, abs });
      if (EDIT_KINDS.has(kind)) all.forEach((p) => s.touched.add(p));
      if (EDIT_KINDS.has(kind) && update.status === 'completed') {
        s.refreshing = s.refreshing.then(() => this.refreshChanges(s));
      }
    }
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
    if (decide(s.summary.askBefore, toolKind, toolTitle, s.rules) === 'allow') {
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
