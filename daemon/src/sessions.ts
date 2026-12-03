import { EventEmitter } from 'node:events';
import { randomUUID } from 'node:crypto';
import { basename, isAbsolute, relative } from 'node:path';
import { AcpAgent, Unsupported, type PermissionReq } from './acp.ts';
import type { CliAdapter } from './adapters/types.ts';
import { EventLog } from './eventlog.ts';
import { decide, ruleFor, type AskBefore } from './policy.ts';
import * as git from './git.ts';

export class ConflictError extends Error {
  override name = 'ConflictError';
}
export class NotFound extends Error {
  override name = 'NotFound';
}

export type SessionState = 'starting' | 'working' | 'needs_you' | 'idle' | 'done' | 'error' | 'ended';

export type PermissionRequest = {
  requestId: string;
  toolCallId: string;
  title: string;
  kind: string;
  detail?: string;
  options: { optionId: string; name: string; kind: string }[];
};

export type SessionSummary = {
  id: string;
  title: string;
  cwd: string;
  project: string;
  branch?: string;
  cli: string;
  model?: string;
  agent?: string;
  askBefore: AskBefore;
  state: SessionState;
  createdAt: string;
  updatedAt: string;
  lastSeq: number;
  added: number;
  removed: number;
  filesChanged: number;
  pendingPermission?: PermissionRequest;
};

export type CreateOpts = { cwd: string; cli: string; model?: string; agent?: string; askBefore: AskBefore; prompt?: string };

const EDIT_KINDS = new Set(['edit', 'delete', 'move']);
const ACTIVE: SessionState[] = ['working', 'needs_you'];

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
  tools: Map<string, { kind: string; paths: string[] }>;
  idleTimer?: NodeJS.Timeout;
  turn: boolean;
  refreshing: Promise<void>;
};

export class SessionManager extends EventEmitter {
  private readonly adapters: CliAdapter[];
  private readonly dir: string;
  private readonly idleMs: number;
  private readonly sessions = new Map<string, Sess>();
  private active = false;

  constructor(o: { adapters: CliAdapter[]; dir: string; idleMs?: number }) {
    super();
    this.adapters = o.adapters;
    this.dir = o.dir;
    this.idleMs = o.idleMs ?? 3_600_000;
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
    let acpId: string;
    try {
      acpId = await agent.newSession(o.cwd);
    } catch (e) {
      agent.kill();
      throw e;
    }
    const id = randomUUID();
    const now = new Date().toISOString();
    const s: Sess = {
      summary: {
        id,
        title: o.prompt ? o.prompt.trim().slice(0, 60) : basename(o.cwd),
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
      },
      adapter,
      agent: null,
      acpId,
      log: new EventLog(id, this.dir),
      touched: new Set(),
      prior: await git.snapshot(o.cwd),
      rules: [],
      pending: new Map(),
      tools: new Map(),
      turn: false,
      refreshing: Promise.resolve(),
    };
    this.sessions.set(id, s);
    this.attach(s, agent);
    this.setState(s, 'starting');
    if (o.prompt) this.prompt(id, o.prompt).catch(() => {});
    return this.view(s);
  }

  async resume(savedId: string): Promise<SessionSummary> {
    for (const adapter of this.adapters) {
      const saved = (await adapter.listSaved?.().catch(() => [])) ?? [];
      const hit = saved.find((x) => x.id === savedId);
      if (!hit) continue;
      const agent = await AcpAgent.start(adapter.spawn({ cwd: hit.cwd }));
      try {
        await agent.loadSession(savedId, hit.cwd);
      } catch (e) {
        agent.kill();
        throw e instanceof Unsupported ? e : new Unsupported(String((e as Error).message));
      }
      const id = randomUUID();
      const now = new Date().toISOString();
      const s: Sess = {
        summary: {
          id, title: hit.title, cwd: hit.cwd, project: basename(hit.cwd), branch: await git.branch(hit.cwd), cli: adapter.id,
          askBefore: 'risky', state: 'starting', createdAt: now, updatedAt: now, lastSeq: 0, added: 0, removed: 0, filesChanged: 0,
        },
        adapter, agent: null, acpId: savedId, log: new EventLog(id, this.dir), touched: new Set(),
        prior: await git.snapshot(hit.cwd), rules: [], pending: new Map(), tools: new Map(), turn: false, refreshing: Promise.resolve(),
      };
      this.sessions.set(id, s);
      this.attach(s, agent);
      this.setState(s, 'idle');
      return this.view(s);
    }
    throw new NotFound('saved session not found');
  }

  async prompt(id: string, text: string): Promise<void> {
    const s = this.must(id);
    if (s.summary.state === 'ended') throw new Error('session ended');
    if (s.turn) throw new ConflictError('a turn is already running');
    if (!s.agent) await this.revive(s);
    const agent = s.agent!;
    this.append(s, { kind: 'user', text });
    s.turn = true;
    this.setState(s, 'working');
    try {
      const r = await agent.prompt(s.acpId, text);
      await s.refreshing; // report this turn's file changes before saying it ended
      s.turn = false;
      this.append(s, { kind: 'turn_end', stopReason: r.stopReason });
      this.setState(s, r.stopReason === 'end_turn' ? 'done' : 'idle');
    } catch (e) {
      s.turn = false;
      if (s.summary.state !== 'error' && s.summary.state !== 'ended') {
        const msg = (e as Error).message;
        this.append(s, { kind: 'error', message: /closed|exited/i.test(msg) ? 'The coding agent stopped unexpectedly.' : msg });
        this.setState(s, 'error');
      }
      throw e;
    }
  }

  cancel(id: string): void {
    const s = this.must(id);
    for (const [rid, p] of s.pending) {
      p.respond(null);
      s.pending.delete(rid);
      this.append(s, { kind: 'permission_resolved', requestId: rid, optionId: null, by: 'cancel' });
    }
    s.agent?.cancel(s.acpId);
  }

  end(id: string): void {
    const s = this.must(id);
    clearTimeout(s.idleTimer);
    const a = s.agent;
    s.agent = null;
    a?.kill();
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
    if (!opt) throw new Error('unknown option');
    s.pending.delete(requestId);
    if (opt.kind === 'allow_always') s.rules.push(ruleFor(p.toolKind, p.toolTitle));
    p.respond(optionId);
    this.append(s, { kind: 'permission_resolved', requestId, optionId, by: 'phone' });
    if (s.pending.size === 0 && s.turn) this.setState(s, 'working');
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
    const pending = [...s.pending.values()][0]?.req;
    return { ...s.summary, lastSeq: s.log.lastSeq, pendingPermission: pending };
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
    if (s.turn || s.pending.size) return;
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
      await agent.loadSession(s.acpId, s.summary.cwd);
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
    agent.on('exit', () => {
      if (s.agent !== agent) return; // intentional stop
      s.agent = null;
      for (const [rid, p] of s.pending) {
        p.respond(null);
        this.append(s, { kind: 'permission_resolved', requestId: rid, optionId: null, by: 'cancel' });
      }
      s.pending.clear();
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
      const prev = s.tools.get(update.toolCallId) ?? { kind: 'other', paths: [] };
      const kind = update.kind ?? prev.kind;
      const paths = (update.locations ?? []).map((l: any) => this.rel(s, l.path)).filter(Boolean) as string[];
      const diffPaths = (update.content ?? []).filter((c: any) => c?.type === 'diff').map((c: any) => this.rel(s, c.path)).filter(Boolean) as string[];
      const all = [...new Set([...prev.paths, ...paths, ...diffPaths])];
      s.tools.set(update.toolCallId, { kind, paths: all });
      if (EDIT_KINDS.has(kind)) all.forEach((p) => s.touched.add(p));
      if (EDIT_KINDS.has(kind) && update.status === 'completed') {
        s.refreshing = s.refreshing.then(() => this.refreshChanges(s));
      }
    }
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
    if (!p) return undefined;
    const r = isAbsolute(p) ? relative(s.summary.cwd, p) : p;
    return r.startsWith('..') ? undefined : r;
  }

  private onPermission(s: Sess, req: PermissionReq, respond: (o: string | null) => void): void {
    const toolKind = String(req.toolCall.kind ?? s.tools.get(req.toolCall.toolCallId)?.kind ?? 'other');
    const raw: any = req.toolCall.rawInput;
    const detail = typeof raw?.command === 'string' ? raw.command : typeof raw?.path === 'string' ? raw.path : undefined;
    const toolTitle = String(detail ?? req.toolCall.title ?? '');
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
