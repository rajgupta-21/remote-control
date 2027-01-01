import { createServer, type Server } from 'node:http';
import { spawn } from 'node:child_process';
import { createHash, randomBytes, timingSafeEqual } from 'node:crypto';
import { realpathSync, statSync } from 'node:fs';
import { basename, join, resolve as resolvePath, sep as pathSep } from 'node:path';
import { homedir } from 'node:os';
import { WebSocketServer, WebSocket } from 'ws';
import { saveConfig } from './config.ts';
import type { SessionManager } from './sessions.ts';
import type { Awake } from './awake.ts';
import * as git from './git.ts';
import { BadRequest, ConflictError, NotFound, RcError, Unsupported } from './errors.ts';
import { listDirs, listFiles, readText, safeResolve } from './files.ts';
import { usageDays } from './usage.ts';
import { parseAttachments, validateAttachments } from './attachments.ts';
import { grep, searchFiles } from './search.ts';
import * as repo from './gitrepo.ts';
import { TerminalManager } from './terminals.ts';
import { createWorktree, finishWorktree, forgetWorktree, listWorktrees, rememberWorktree, removeWorktree, type WorktreeInfo } from './worktrees.ts';

/** Remove a finished worktree and its branch, then forget it. After a merge, say the merge itself landed. */
async function dropWorktree(w: WorktreeInfo, action: 'merge' | 'delete'): Promise<void> {
  try {
    await removeWorktree(w, true);
  } catch (e) {
    if (action === 'merge') throw new ConflictError(`merged into ${w.base}, but the worktree folder couldn't be removed: ${(e as Error).message}`);
    throw e;
  }
  forgetWorktree(w.path);
}
import { searchSessions } from './searchsessions.ts';
import { StatsSampler } from './stats.ts';
import { needsTailwind, tailwindScript, vendorTailwind } from './vendor.ts';
import { artifactsRoot, attachSession, deleteArtifact, designPrompt, designTokens, listArtifacts, newVersion, readVersion, serveVersion, type ArtifactKind } from './artifacts.ts';
import { listScripts } from './scripts.ts';
import { DevServerPoller, listListeners, cwdOf, parentOf } from './ports.ts';
import * as rules from './rules.ts';
import { BOARD_FOLDERS_FILE, CLAUDE_BIN, KNOWLEDGE_AI_TIMEOUT_MS, TITLE_AI_TIMEOUT_MS, WEBHOOK_MAX_BODY, ACTIVE_STATES, FEATURES, LID_TIMEOUT_CHOICES, UPDATE_CHECK_EVERY_MS, UPDATE_RESTART_DELAY_MS, NOTICE_REF_MAX, NOTICE_TEXT_MAX, NOTICE_TITLE_MAX, NOTICE_TOPICS, PORTS_POLL_MS, SHARE_TUNNEL_TIMEOUT_MS, SHARE_DNS_WAIT_MS, SHARE_CREATE_BUDGET_MS } from './constants/index.ts';
import { daemonVersion, DAEMON_DIR } from './version.ts';
import { clip } from './text.ts';
import { recapItems } from './recap.ts';
import { Boards, commentsPrompt } from './boards.ts';
import { BoardFolders } from './boardfolders.ts';
import { storePath } from './store.ts';
import { boardPage, ghIssue } from './boardweb.ts';
import { BoardShares } from './boardshare.ts';
import { BoardAi, exportSite } from './boardai.ts';
import { Knowledge, mergeRepos, type KnowledgeDeps } from './knowledge.ts';
import { MCP_PATH, NotesMcp, boardHome } from './notesmcp.ts';
import { projectMemory, withLine } from './memory.ts';
import { CodeMap, type CodeMapDeps } from './codemap/index.ts';
import { oneShot } from './adapters/oneshot.ts';
import { tmpdir } from 'node:os';
import { Updater, healthCheck, restartable, runIn, type UpdateProgress } from './update.ts';
import { RunEngine, type Run } from './runs.ts';
import { Scheduler } from './schedules.ts';
import { realProbe, type TriggerProbe } from './triggers.ts';
import { sessionHost } from './schedulehost.ts';
import { PreviewManager, cloudflaredTunnel, waitForDns, publicResolve, tcpListening } from './preview.ts';
import { findCloudflared } from './tunnel.ts';
import { Phones } from './phones.ts';
import { BrowserManager, type Viewer } from './browser/manager.ts';
import { answerPhone, isV2, RelaySeal } from './relaycrypto.ts';
import type { RelayConfig } from './relaylink.ts';
import type { RelayStatus } from './relay.ts';
import { Once } from './once.ts';
import { rcHome } from './config.ts';
import { Containers, realRun, realStream, type ContainerJob, type DockerRun, type DockerStream } from './containers.ts';
import { whichBin } from './tunnel.ts';
import type { CliAdapter, CliInfo, Config, Machine, Notice, OsKind, TunnelStatus } from './types/index.ts';
import { AuthGuard, clientIp } from './authguard.ts';
import { ClientRegistry } from './clients.ts';
import { ConnectionHistory } from './connhistory.ts';
import { requestPath } from './requestpath.ts';
import { createAdmin, type RunningAdmin } from './admin/index.ts';
import { AdminBus } from './admin/bus.ts';
import { PowerLog } from './admin/powerlog.ts';
import { Timeline } from './admin/timeline.ts';
import { CriticalBattery } from './admin/battery.ts';
import {
  CLI_DETECT_CACHE_MS,
  HELLO_TIMEOUT_MS,
  PROTOCOL_VERSION,
  CLOSE_BAD_JSON,
  CLOSE_UNAUTHORIZED,
  LOCALHOST,
  LOG_FILE,
  PREVIEW_DENIED_PORTS_EXTRA,
  TOKEN_ROTATE_GRACE_MS,
  WS_PING_MS,
  MAX_RECENT_PROJECTS,
  USAGE_DEFAULT_DAYS,
  USAGE_MAX_DAYS,
  WS_MAX_PAYLOAD,
  WS_PATH,
} from './constants/index.ts';

export { RcError };
export type ServerDeps = {
  config: Config; sessions: SessionManager; awake: Awake; adapters: CliAdapter[]; os: OsKind; tunnel: () => TunnelStatus;
  terminals?: TerminalManager; ports?: DevServerPoller; previews?: PreviewManager;
  /** Where folders with boards are remembered; default `~/.remote-control/board-folders.json`. */
  boardFolders?: BoardFolders;
  /** Builds the updater; default: the real git checkout this daemon runs from. */
  updater?: (progress: (p: UpdateProgress) => void) => Pick<Updater, 'check' | 'apply'> & Partial<Pick<Updater, 'checkAndNotify'>>;
  /** Called after a successful update: stop and exit so the service starts the new code. */
  restart?: () => void;
  /** Check for updates in the background (rc start only; tests leave it off). */
  watchUpdates?: boolean;
  /** Trigger checks for schedules; default: real git, files and commands. */
  probe?: TriggerProbe;
  /** Client board links; default: real cloudflared tunnels. */
  boardShares?: BoardShares;
  /** Overrides for the knowledge graph (tests: a stubbed `ai`, temp folders). */
  knowledge?: Partial<KnowledgeDeps>;
  /** Overrides for the code map (tests: temp folders). */
  codeMap?: CodeMapDeps;
  /** The docker CLI (tests: fakes; never real docker). */
  docker?: { run: DockerRun; stream: DockerStream; portFree?: (port: number) => Promise<boolean> };
  /** Start the admin portal (needs `config.adminPortal !== false`). Off unless asked: tests and `RC_HEALTH_CHECK` runs never open it. `rc start` turns it on. */
  admin?: boolean;
  /** The relay this computer uses, if one is set up: phones learn it from `hello`. */
  relay?: { config: RelayConfig; status: () => RelayStatus };
  /** The token was rotated (the relay has to move to the new token's room). */
  onRotate?: () => void;
  /** The folder for the portal's own files (launch code, address history, timeline); default `~/.remote-control`. */
  home?: string;
  /** Test fakes for the portal. */
  adminOverrides?: { powerLog?: PowerLog; dns?: (host: string) => Promise<boolean>; fetchFn?: typeof fetch; log?: (line: string) => void };
};
/** [ws] is the phone that sent the request (log streams belong to it). */
export type Handler = (msg: any, ctx: ServerDeps, ws?: WebSocket) => Promise<object | void>;

function codeOf(e: any): string {
  if (e instanceof RcError) return e.code;
  switch (e?.name) {
    case 'NotFound': return 'not_found';
    case 'ConflictError': return 'conflict';
    case 'Unsupported': return 'unsupported';
    case 'BadRequest': return 'bad_request';
    default: return 'internal';
  }
}

function tokenOk(given: unknown, expected: string): boolean {
  if (typeof given !== 'string') return false;
  const a = Buffer.from(given);
  const b = Buffer.from(expected);
  return a.length === b.length && timingSafeEqual(a, b);
}

export type RunningServer = { port: number; address: string; /** the admin portal's port, or null when it is off or could not start */ adminPort: number | null; admin: RunningAdmin | null; guard: AuthGuard; broadcastMachine(): Promise<void>; /** Sends a phone notification to every signed-in phone. */ notify(n: Notice): void; close(): Promise<void> };

let rgCached: string | null | undefined;
const rgPath = () => (rgCached === undefined ? (rgCached = whichBin('rg')) : rgCached);

export async function startServer(deps: ServerDeps, guard = new AuthGuard()): Promise<RunningServer> {
  const { config, sessions, awake, adapters } = deps;
  const registry = new ClientRegistry();
  const clients = registry.sockets;
  const startedAt = Date.now();
  const home = deps.home ?? rcHome();
  const adminOn = deps.admin === true && config.adminPortal !== false;
  const adminBus = new AdminBus();
  const history = adminOn ? new ConnectionHistory(home) : null;
  let admin: RunningAdmin | null = null;
  let adminPortNow = 0;
  let rotated = false;
  let prevToken: { hash: string; until: number } | null = null;
  const sha = (x: string) => createHash('sha256').update(x).digest('hex');
  let alarmLogged = false;
  let cliCache: { at: number; list: CliInfo[] } | null = null;

  const stats = new StatsSampler(deps.os);
  const version = daemonVersion(); // read at start: the code on disk may change later, the running code does not
  async function detectClis(): Promise<CliInfo[]> {
    if (!cliCache || Date.now() - cliCache.at > CLI_DETECT_CACHE_MS) {
      cliCache = { at: Date.now(), list: await Promise.all(adapters.map((a) => a.detect())) };
    }
    return cliCache.list;
  }
  async function machine(): Promise<Machine> {
    const clis = await detectClis();
    const alarm = guard.alarm();
    return { id: config.machineId, name: config.name, os: deps.os, clis, awake: awake.status(), tunnel: deps.tunnel(), devServers: ports.current, stats: stats.sample(), features: schedulerError ? FEATURES.filter((f) => f !== 'schedules' && f !== 'webhooks') : FEATURES, version, ...(!schedulerError && scheduler.nextRun() ? { nextRun: scheduler.nextRun() } : {}), ...(alarm ? { alarm } : {}) };
  }

  /** Phones that seal what they send (docs/protocol.md, "Seal"): the tunnel's provider can't read it, and never sees the token. */
  const seals = new WeakMap<WebSocket, RelaySeal>();
  const phones = new Phones(home);
  /** Which paired phone is behind a connection. */
  const phoneOf = new Map<WebSocket, string>();
  const send = (ws: WebSocket, obj: object) => {
    if (ws.readyState !== WebSocket.OPEN) return;
    const text = JSON.stringify(obj), seal = seals.get(ws);
    if (!seal) return ws.send(text);
    for (const r of seal.text(text)) ws.send(r);
  };
  const broadcast = (obj: object) => clients.forEach((ws) => send(ws, obj));

  const onEvent = (sessionId: string, seq: number, event: object) => broadcast({ type: 'event', sessionId, seq, event });
  const terms = deps.terminals ?? new TerminalManager();
  const onTermData = (termId: string, offset: number, data: string) => broadcast({ type: 'event', sessionId: null, seq: 0, event: { kind: 'term', termId, offset, data } });
  const onTermExit = (termId: string, code: number) => broadcast({ type: 'event', sessionId: null, seq: 0, event: { kind: 'term_exit', termId, code } });
  terms.on('data', onTermData);
  terms.on('exit', onTermExit);
  const sweeper = setInterval(() => terms.sweep(), 10 * 60_000);
  sweeper.unref();
  // Dashboard stats (CPU, memory, battery) refresh every 15 s while a phone is connected.
  const statsTimer = setInterval(() => { if (clients.size > 0) void broadcastMachine(); }, 15_000);
  statsTimer.unref();
  /** A folder the phone may open terminals in: a session's folder, or inside a known project. */
  const shares = new Map<string, { stop: () => void; timer: NodeJS.Timeout }>();
  /** Every project folder rc knows (recent projects and session folders), real paths, no repeats. */
  const knownProjects = (): string[] => [...new Set([...config.recentProjects, ...sessions.list().map((x) => x.cwd)]
    .flatMap((k) => { try { return [realpathSync(k)]; } catch { return []; } }))];
  /** `{all: true}`: run [one] for every known project and tag each item with its folder, newest first. */
  /** Every folder that has boards, wherever it is (see boardfolders.ts); seeded once from the known projects. */
  const boardFolders = deps.boardFolders ?? new BoardFolders(storePath(BOARD_FOLDERS_FILE));
  boardFolders.seed(knownProjects());
  /** Known projects plus every folder with boards: where board lists look and board requests may point. */
  const boardProjects = (): string[] => [...new Set([...knownProjects(), ...boardFolders.list()])];
  const acrossProjects = <T extends { updatedAt: string }>(one: (cwd: string) => T[], folders: () => string[] = knownProjects) =>
    folders().flatMap((cwd) => { try { return one(cwd).map((x) => ({ ...x, cwd, project: basename(cwd) })); } catch { return []; } })
      .sort((a, b) => b.updatedAt.localeCompare(a.updatedAt));
  /** [boards]: board and design requests may also point at any folder with boards, not only known projects. */
  const projectCwd = (m: any, boards = false): string => {
    if (m.sessionId) return sess(m).cwd;
    let cwd: string;
    try { cwd = realpathSync(resolvePath(String(m.cwd ?? ''))); } catch { throw new BadRequest('project folder not found'); }
    const known = [...config.recentProjects, ...sessions.list().map((x) => x.cwd)].flatMap((k) => { try { return [realpathSync(k)]; } catch { return []; } });
    if (boards) known.push(...boardFolders.list());
    if (!known.some((k) => cwd === k || cwd.startsWith(k + pathSep))) throw new BadRequest('terminals can only open in a known project folder');
    return cwd;
  };
  const boardCwd = (m: any): string => projectCwd(m, true);
  const ports = deps.ports ?? new DevServerPoller({
    list: () => listListeners(deps.os), cwdOf: (pid) => cwdOf(pid, deps.os),
    projects: () => [...config.recentProjects, ...sessions.list().map((x) => x.cwd)],
    terminalPids: () => terms.pids(), parentOf: (pid) => parentOf(pid, deps.os),
    termIdOf: (pid) => terms.list().find((t) => t.pid === pid && t.running)?.termId,
    log: (m) => console.error(m),
  });
  const previews = deps.previews ?? new PreviewManager({
    tunnel: async (port) => {
      const t = await cloudflaredTunnel(findCloudflared(rcHome(), whichBin))(port);
      await waitForDns(new URL(t.url).hostname, publicResolve()); // the phone loads it right away
      return t;
    },
    isListening: tcpListening,
    denied: () => [httpPort, config.port, ...PREVIEW_DENIED_PORTS_EXTRA, ...(adminPortNow ? [adminPortNow] : []), ...(config.adminPort ? [config.adminPort] : [])].filter((p) => p > 0),
  });
  const onPreviewNet = (previewId: string, entry: object) => broadcast({ type: 'event', sessionId: null, seq: 0, event: { kind: 'preview_net', previewId, entry } });
  previews.on('net', onPreviewNet);
  const onPorts = () => { void broadcastMachine(); void previews.check(); };
  ports.on('change', onPorts);
  ports.start(PORTS_POLL_MS, () => clients.size > 0);
  const notify = (n: Notice) => {
    // Called from timers and callbacks in later phases: a bad topic is logged and dropped, never thrown.
    if (!(NOTICE_TOPICS as readonly string[]).includes(n.topic)) return console.error(`[rc] dropped notice with unknown topic ${String(n.topic)}`);
    const ref = n.ref ? clip(n.ref, NOTICE_REF_MAX, false) : '';
    const event = { kind: 'notice', topic: n.topic, title: clip(n.title, NOTICE_TITLE_MAX), text: clip(n.text, NOTICE_TEXT_MAX), ...(ref ? { ref } : {}) };
    broadcast({ type: 'event', sessionId: null, seq: 0, event });
  };
  const onUpdateProgress = (p: UpdateProgress) => broadcast({ type: 'event', sessionId: null, seq: 0, event: { kind: 'update_progress', ...p } });
  const updater = (deps.updater ?? ((progress) => new Updater({
    root: join(DAEMON_DIR, '..'),
    busy: () => sessions.list().some((x) => (ACTIVE_STATES as readonly string[]).includes(x.state)),
    restartable: () => !!deps.restart && restartable(),
    run: runIn(DAEMON_DIR),
    health: healthCheck(DAEMON_DIR),
    restart: () => { const t = setTimeout(() => deps.restart?.(), UPDATE_RESTART_DELAY_MS); t.unref?.(); },
    progress,
  })))(onUpdateProgress);
  const updateTimers: NodeJS.Timeout[] = [];
  if (deps.watchUpdates && updater.checkAndNotify) {
    const tick = () => void updater.checkAndNotify!((latest, info) => notify({ topic: 'update_available', title: 'rc update available', text: `${info.behind} new change(s): ${info.commits[0]?.subject ?? ''}`, ref: latest }));
    const first = setTimeout(tick, 60_000); first.unref();
    const every = setInterval(tick, UPDATE_CHECK_EVERY_MS); every.unref();
    updateTimers.push(first, every);
  }
  // ---- scheduler ----
  // A store saved by a newer rc (e.g. after an update was rolled back) disables the scheduler instead of stopping the daemon.
  let schedulerError: RcError | null = null;
  let runs: RunEngine;
  let scheduler: Scheduler;
  try {
    runs = new RunEngine({ host: sessionHost(sessions) });
    scheduler = new Scheduler({ engine: runs, probe: deps.probe ?? realProbe, notify: (n) => notify(n), clis: () => adapters.map((a) => a.id) });
  } catch (e) {
    schedulerError = e instanceof RcError ? e : new RcError('internal', (e as Error).message);
    console.error(`[rc] scheduler disabled: ${schedulerError.message}`);
    runs = new RunEngine({ host: sessionHost(sessions), file: null });
    scheduler = new Scheduler({ engine: runs, probe: deps.probe ?? realProbe, notify: () => {}, clis: () => [], file: null });
  }
  const sched = () => { if (schedulerError) throw schedulerError; return scheduler; };
  const onRun = (r: Run) => broadcast({ type: 'event', sessionId: null, seq: 0, event: { kind: 'schedule_run', scheduleId: r.scheduleId, runId: r.id, state: r.state, run: r } });
  const onSchedulesChanged = () => void broadcastMachine();
  scheduler.on('run', onRun);
  scheduler.on('changed', onSchedulesChanged);
  if (!schedulerError) scheduler.start();
  const broadcastMachine = async () => { history?.recordTunnel(deps.tunnel()); adminBus.changed(); await broadcastMachineNow(); };
  const broadcastMachineNow = async () => broadcast({ type: 'event', sessionId: null, seq: 0, event: { kind: 'machine', machine: await machine() } });
  const onActivity = async (active: boolean) => {
    await awake.set(active).catch(() => {});
    await broadcastMachine();
  };
  sessions.on('event', onEvent);
  sessions.on('activity', onActivity);

  const pathsOf = (m: any, cwd: string): string[] => {
    const ps: string[] = Array.isArray(m.paths) ? m.paths.map(String) : [];
    ps.forEach((p) => safeResolve(cwd, p));
    return ps;
  };
  const sess = (msg: any) => {
    const s = sessions.get(String(msg.sessionId));
    if (!s) throw new RcError('not_found', 'no such session');
    return s;
  };

  /** Starts a design (new or next version) with the agent; reuses the design's live session. */
  const startDesign = async (cwd: string, m: any) => {
    const request = String(m.request ?? '').trim();
    if (!request) throw new BadRequest('describe the design');
    const kind = (['screen', 'flow', 'component', 'landing', 'logo', 'table'].includes(m.kind) ? m.kind : 'screen') as ArtifactKind;
    const cli = String(m.cli ?? 'claude');
    const v = newVersion(cwd, { id: m.artifactId ? String(m.artifactId) : undefined, title: request.split('\n')[0]!, kind, agent: cli });
    const prompt = designPrompt({
      request, kind, dir: v.dir, cwd, prev: v.prev, device: String(m.device ?? 'desktop'), theme: String(m.theme ?? 'dark'),
      variations: Math.min(Math.max(Number(m.variations) || 1, 1), 4), tokens: designTokens(cwd),
      notes: Array.isArray(m.notes) ? m.notes.map(String).slice(0, 20) : undefined,
    });
    const live = v.meta.sessionId ? sessions.get(v.meta.sessionId) : undefined;
    let sessionId: string;
    if (live && live.state !== 'ended' && live.state !== 'error') {
      sessionId = live.id;
      const p = sessions.prompt(sessionId, prompt, []); p.catch(() => {});
    } else {
      const s = await sessions.create({ cwd, cli, askBefore: 'risky', prompt, boardTools: false });
      sessionId = s.id;
    }
    attachSession(cwd, v.meta.id, sessionId);
    return { artifactId: v.meta.id, version: v.version, sessionId };
  };

  // ---- boards ----
  const boardsOf = (m: any) => new Boards(boardCwd(m));
  const toPhones = (kind: string, body: object) => broadcast({ type: 'event', sessionId: null, seq: 0, event: { kind, ...body } });
  const boardShares = deps.boardShares ?? new BoardShares({
    // Kept under SHARE_CREATE_BUDGET_MS in all, so the phone (60 s timeout) always hears back. A link whose name has not
    // reached DNS yet is still returned (ready: false): it usually starts working within a minute.
    tunnel: async (port) => {
      const started = Date.now();
      const t = await cloudflaredTunnel(findCloudflared(rcHome(), whichBin), SHARE_TUNNEL_TIMEOUT_MS)(port);
      const left = SHARE_CREATE_BUDGET_MS - (Date.now() - started);
      const ready = await waitForDns(new URL(t.url).hostname, publicResolve(), Math.max(0, Math.min(SHARE_DNS_WAIT_MS, left)));
      return { url: t.url, stop: t.stop, onExit: t.onExit, ready };
    },
    page: boardPage,
    tailwind: () => tailwindScript({ cacheDir: rcHome(), fetch }),
  });
  /** A board changed: phones and the board's client links reload. */
  const changedIn = (cwd: string) => (boardId: string, version?: number) => {
    toPhones('board_changed', { boardId, ...(version ? { version } : {}) });
    boardShares.changed(cwd, boardId, version);
  };
  const shareEvents = {
    visitor: (e: any) => toPhones('board_visitor', { shareId: e.shareId, boardId: e.boardId, name: e.name, joined: e.joined }),
    comment: (e: any) => { toPhones('board_comment', { boardId: e.boardId, frameId: e.frameId, commentId: e.commentId, name: e.name }); notify({ topic: 'board_comment', title: `${e.name} commented`, text: e.text, ref: e.boardId }); },
    approval: (e: any) => { toPhones('board_approval', { boardId: e.boardId, frameId: e.frameId, decision: e.decision, name: e.name }); notify({ topic: 'board_comment', title: `${e.name} ${e.decision === 'approved' ? 'approved a screen' : 'asked for changes'}`, text: '', ref: e.boardId }); },
    suggestion: (e: any) => { toPhones('board_suggestion', { boardId: e.boardId, suggestionId: e.suggestionId, name: e.name }); notify({ topic: 'board_comment', title: `${e.name} suggested a change`, text: 'Open the board to accept or reject it.', ref: e.boardId }); },
    changed: (e: any) => toPhones('board_changed', { boardId: e.boardId, ...(e.version ? { version: e.version } : {}) }),
  };
  for (const [k, f] of Object.entries(shareEvents)) boardShares.on(k, f);
  /** Resolves when a session's turn has ended (done, idle, error or ended and no turn running). */
  const turnEnded = (id: string) => new Promise<string>((resolve) => {
    const FINAL = ['done', 'idle', 'error', 'ended'];
    const check = () => { const x = sessions.get(id); if (!x || (FINAL.includes(x.state) && !sessions.busy(id))) { sessions.off('event', on); resolve(x?.state ?? 'ended'); return true; } return false; };
    const on = (sid: string, _seq: number, ev: any) => { if (sid === id && ev?.kind === 'state') setImmediate(check); };
    sessions.on('event', on);
    setImmediate(check);
  });
  const boardAi = new BoardAi({
    runs,
    host: {
      start: async (o) => (await sessions.create({ cwd: o.cwd, cli: o.cli, askBefore: o.askBefore, title: o.title, prompt: o.prompt, boardTools: false, ...(o.image ? { attachments: [{ kind: 'image', mime: o.image.mime, dataB64: o.image.dataB64 }] } : {}) })).id,
      turnEnded,
      startDesign: (cwd, m) => startDesign(cwd, m),
      cancel: (id) => { try { sessions.cancel(id); } catch { /* already gone */ } },
    },
  });
  const onAiDone = (e: any) => { toPhones('board_ai', { jobId: e.jobId, boardId: e.boardId, action: e.action, ok: e.ok, ...(e.message ? { message: e.message } : {}), ...(e.frameIds ? { frameIds: e.frameIds } : {}), ...(e.plan ? { plan: e.plan } : {}) }); changedIn(e.cwd)(e.boardId); };
  const onAiChanged = (e: any) => changedIn(e.cwd)(e.boardId, e.version);
  boardAi.on('done', onAiDone);
  boardAi.on('changed', onAiChanged);
  // ---- knowledge graph ----
  // Ideas are found by `claude -p` with no tools and no saved session (the same headless call as commit-message
  // suggestions), so extraction never shows up as a session of its own. Only called when the user turned it on.
  const claudeAdapter = adapters.find((a) => a.id === 'claude');
  const knowledge = new Knowledge({
    sessionsDir: sessions.dir,
    live: () => sessions.list(),
    listSaved: async () => (await Promise.all(adapters.map((a) => a.listSaved?.().catch(() => []) ?? []))).flat(),
    projects: knownProjects,
    ai: claudeAdapter
      ? (prompt) => oneShot(CLAUDE_BIN, ['-p', '--output-format', 'text', '--no-session-persistence', ...(process.platform === 'win32' ? [] : ['--tools', ''])], tmpdir(), prompt, KNOWLEDGE_AI_TIMEOUT_MS)
      : null,
    ...deps.knowledge,
  });
  const onKnowledgeEvent = (sid: string, _seq: number, ev: any) => knowledge.onSessionEvent(sid, ev);
  sessions.on('event', onKnowledgeEvent);
  knowledge.start();
  // The code map: a local index of the code in each session's repo or workspace, for the AI's code_* tools. It needs
  // no model and only reads the user's folders, so it isn't tied to the knowledge graph's settings.
  const codeMap = new CodeMap(deps.codeMap);
  codeMap.start();
  // Note tools for sessions, served at /mcp on this port (known once listening; sessions start only after that).
  let httpPort = 0;
  // The browser a session works in: hidden, and shown live only on a phone that asked to watch (feature `browser`).
  const browser = new BrowserManager({
    home,
    ports: () => [httpPort, config.port, adminPortNow, config.adminPort ?? 0, ...PREVIEW_DENIED_PORTS_EXTRA].filter((p) => p > 0),
    event: (id, e) => sessions.note(id, e),
    approve: (id, title, detail, ms) => sessions.approve(id, title, 'browser', detail, ms),
    prompt: (id, text) => void sessions.prompt(id, text).catch((e) => console.error(`[rc] browser: could not wake the session: ${e.message}`)),
    busy: (id) => sessions.get(id)?.state === 'working' || sessions.get(id)?.state === 'needs_you',
    notify: (id, text) => notify({ topic: 'browser', title: `${sessions.get(id)?.title ?? 'A session'} needs you in the browser`, text, ref: id }),
    setupCommand: 'rc browser setup',
    log: (l) => console.log(l),
  });
  const onBrowserSession = (id: string, _seq: number, ev: any) => { if (ev?.kind === 'state' && ev.state === 'ended') void browser.closeFor(id); };
  sessions.on('event', onBrowserSession);
  /** Each phone that watches, by its connection. */
  const viewers = new Map<WebSocket, Viewer>();
  const unwatch = (ws: WebSocket) => { const v = viewers.get(ws); viewers.delete(ws); return v ? browser.unwatch(v) : Promise.resolve(); };
  const browserHandlers: Record<string, Handler> = {
    browserWatch: async (m, _ctx, ws) => {
      if (!ws) throw new BadRequest('watching needs a phone connection');
      await unwatch(ws);
      if (m.on !== true) return;
      // The picture can show a bank page, so it only travels where nobody in between can see it.
      if (!seals.has(ws)) throw new Unsupported('The live view needs the protected connection. Scan a new pairing code with the newest app.');
      const v: Viewer = { send: (facts, jpeg) => { const s = seals.get(ws); if (s && ws.readyState === WebSocket.OPEN) ws.send(s.blob({ kind: 'browser', sessionId: m.sessionId, ...facts }, jpeg)); } };
      viewers.set(ws, v);
      try { await browser.watch(String(m.sessionId), v, m.ratio); } catch (e) { viewers.delete(ws); throw e; }
    },
    browserFit: async (m, _ctx, ws) => { const v = ws && viewers.get(ws); if (v) await browser.fit(v, m.ratio); },
    browserGot: async (_m, _ctx, ws) => { const v = ws && viewers.get(ws); if (v) browser.got(v); },
    browserControl: async (m) => browser.control(String(m.sessionId), m.take === true),
    browserInput: async (m, _ctx, ws) => {
      if (ws && !seals.has(ws)) throw new Unsupported('Typing in the browser needs the protected connection.');
      return browser.input(String(m.sessionId), m);
    },
    browserSteps: async (m) => ({ steps: browser.steps(String(m.sessionId)).map(({ pic, ...s }) => ({ ...s, pic: !!pic })) }),
    browserStepPic: async (m) => ({ pic: browser.steps(String(m.sessionId)).find((s) => s.n === Number(m.n))?.pic ?? null }),
    browserClose: async (m) => browser.closeFor(String(m.sessionId)),
    browserClear: async () => browser.clear(),
  };
  const notesMcp = new NotesMcp(knowledge, () => httpPort, {
    folders: boardProjects,
    changed: (cwd, boardId, version) => changedIn(cwd)(boardId, version),
    added: (cwd) => boardFolders.add(cwd),
    agentOf: (key) => sessions.get(key)?.cli,
  }, codeMap, browser);
  sessions.setMcp(notesMcp);
  sessions.setPersonalDirs(() => knowledge.personalDirs());
  // Every new session starts knowing the project (local files only, no model call); a usage limit may hand its task
  // to another CLI that is installed and logged in.
  // A session starting is also when its folder's code map is built or brought up to date (in the background); the
  // session is told about the map only when one exists and it can reach the code_* tools.
  sessions.setMemory(({ cwd, cli, prompt, tools }) => {
    const home = boardHome(cwd); // a worktree's memory is its main repo's
    codeMap.touch(cwd); // the worktree's own code, though
    const mem = projectMemory({ cwd: home, cli, notes: knowledge.memoryItems(prompt, basename(home)) });
    return withLine(mem, tools ? codeMap.steering(cwd) : '');
  });
  sessions.setClis(detectClis);
  // Unnamed sessions get a short title written from their prompts (see SessionManager.autoName): a tool-less Claude call run
  // outside the project, or kiro-cli's one-shot chat when Claude isn't installed.
  const kiroTitler = adapters.find((a) => a.id === 'kiro')?.oneShot;
  sessions.setTitler(claudeAdapter
    ? (prompt) => oneShot(CLAUDE_BIN, ['-p', '--output-format', 'text', '--no-session-persistence', ...(process.platform === 'win32' ? [] : ['--tools', ''])], tmpdir(), prompt, TITLE_AI_TIMEOUT_MS)
    : kiroTitler
      ? async (prompt) => (await kiroTitler(prompt, tmpdir())).replace(/\x1b\[[0-9;]*m/g, '').replace(/^\s*>\s*/, '')
      : undefined);
  const knowledgeHandlers: Record<string, Handler> = {
    knowledgeSettings: async () => ({ settings: knowledge.settings() }),
    knowledgeSetSettings: async (m) => ({ settings: knowledge.setSettings(m.patch) }),
    knowledgeGraph: async (m) => {
      const project = typeof m.project === 'string' && m.project ? m.project : undefined;
      const g = knowledge.graph(project, m.notes === true);
      // `repos` (feature codeMap): the repos of mapped projects and how they connect; never sent to older apps
      return m.repos === true ? mergeRepos(g, codeMap.graph(knownProjects(), project)) : g;
    },
    knowledgeAddSession: async (m) => ({ jobId: await knowledge.addSession(String(m.sessionId ?? ''), m.commit === true) }),
    knowledgeJob: async (m) => knowledge.job(String(m.jobId ?? '')),
    knowledgeCommit: async (m) => knowledge.commit(String(m.jobId ?? '')),
    knowledgeDiscard: async (m) => { knowledge.discard(String(m.jobId ?? '')); },
    knowledgeRebuild: async () => {
      const jobId = knowledge.rebuild();
      for (const p of knownProjects()) codeMap.touch(p); // the code maps too, in the background
      return { jobId };
    },
    knowledgeDelete: async () => { knowledge.deleteGraph(); },
    // written notes (feature `notes`); every one is refused while the knowledge graph is off, and the phone always acts as the user
    notesProjects: async () => knowledge.notes.projects(),
    notesCreateProject: async (m) => knowledge.notes.createProject(String(m.name ?? '')),
    // the note's id travels as `noteId`: a body field called `id` would replace the request's own `id` (the reply is matched by it)
    // ---- rules (feature `rules`): only on a tap in the phone's Library → Rules; see rules.ts ----
    rulesList: async (m) => rules.rulesList(String(m.project ?? '')),
    rulesRead: async (m) => rules.readRules(m.scope as rules.RuleScope, String(m.project ?? '')),
    rulesWrite: async (m) => rules.writeRules(m.scope as rules.RuleScope, String(m.project ?? ''), m.text as string, typeof m.baseMtime === 'number' ? m.baseMtime : undefined),
    rulesAdd: async (m) => rules.addRule(String(m.project ?? ''), String(m.text ?? '')),
    memoryRead: async (m) => rules.readMemory(String(m.project ?? ''), String(m.file ?? '')),
    memoryDelete: async (m) => { rules.deleteMemory(String(m.project ?? ''), String(m.file ?? '')); },
    noteRead: async (m) => knowledge.notes.read(String(m.noteId ?? '')),
    noteSave: async (m) => knowledge.notes.save({
      project: String(m.project ?? ''), title: String(m.title ?? ''), body: m.body as string,
      ...(typeof m.noteId === 'string' && m.noteId ? { id: m.noteId } : {}),
      ...(typeof m.baseMtime === 'number' ? { baseMtime: m.baseMtime } : {}),
      ...(typeof m.baseHash === 'string' ? { baseHash: m.baseHash } : {}),
    }, 'user'),
    noteRename: async (m) => knowledge.notes.rename(String(m.noteId ?? ''), String(m.title ?? ''), 'user'),
    noteDelete: async (m) => knowledge.notes.delete(String(m.noteId ?? ''), 'user'),
    noteKeep: async (m) => knowledge.notes.keep(String(m.nodeId ?? ''), typeof m.project === 'string' && m.project ? m.project : undefined, 'user'),
    noteDraft: async (m) => knowledge.notes.draft({ project: String(m.project ?? ''), title: String(m.title ?? ''), body: String(m.body ?? ''), prompt: String(m.prompt ?? '') }),
  };

  // ---- containers ----
  const containers = new Containers({ run: deps.docker?.run ?? realRun, stream: deps.docker?.stream ?? realStream, home: rcHome, ...(deps.docker?.portFree ? { portFree: deps.docker.portFree } : {}) });
  const onContainerJob = (job: ContainerJob) => toPhones('container_job', { job });
  containers.on('job', onContainerJob);
  const cid = (m: any) => String(m.containerId ?? '');
  /** An rc terminal in the home folder (container shells and "Start Docker" aren't tied to a project). */
  const homeTerm = (m: any, cmd: string) => terms.open({ cwd: homedir(), cmd, cols: Number(m.cols) || 80, rows: Number(m.rows) || 24 });
  const containerHandlers: Record<string, Handler> = {
    containerList: async () => containers.list(),
    containerAction: async (m) => containers.action(cid(m), String(m.action ?? '')),
    containerInspect: async (m) => ({ info: await containers.withSizes(await containers.inspect(cid(m))) }),
    containerReveal: async (m) => ({ value: await containers.reveal(cid(m), String(m.name ?? '')) }),
    containerConnection: async (m) => ({ url: await containers.connection(cid(m)) }),
    containerStats: async (m) => ({ stats: await containers.stats(cid(m)) }),
    containerShell: async (m) => ({ terminal: homeTerm(m, await containers.shellCommand(cid(m), m.connect === true)) }),
    containerRemove: async (m) => containers.remove(cid(m), String(m.confirm ?? ''), m.deleteData === true),
    containerPull: async (m) => containers.pull(cid(m)),
    containerTemplates: async () => ({ templates: containers.templates() }),
    containerPortFree: async (m) => containers.portFree(Number(m.port)),
    composeFiles: async (m) => ({ files: containers.composeFiles(projectCwd({ cwd: m.cwd })) }),
    containerCreate: async (m) => {
      const cwd = m.cwd ? projectCwd({ cwd: m.cwd }) : undefined; // only known project folders, like terminals
      return containers.create({
        template: String(m.template ?? ''), name: m.name, hostPort: m.hostPort, keepData: m.keepData === true, reachable: m.reachable === true,
        image: m.image, containerPort: m.containerPort, dataPath: m.dataPath, env: m.env, composeFile: m.composeFile,
        ...(cwd ? { cwd, project: basename(cwd) } : {}),
      }, m.dryRun === true);
    },
    containerJob: async (m) => ({ job: containers.job(String(m.jobId ?? '')) }),
    composeAction: async (m) => containers.compose(String(m.project ?? ''), String(m.action ?? '')),
    composeInfo: async (m) => containers.composeInfo(String(m.project ?? '')),
    containerLogs: async (m, _ctx, ws) => {
      if (!ws) throw new BadRequest('log streams need a phone connection');
      const streamId = await containers.logs(ws, { containerId: m.containerId ? String(m.containerId) : undefined, project: m.project ? String(m.project) : undefined, tail: Number(m.tail) || undefined },
        (event) => send(ws, { type: 'event', sessionId: null, seq: 0, event }));
      return { streamId };
    },
    containerLogsStop: async (m) => containers.stopLogs(String(m.streamId ?? '')),
    dockerStart: async (m) => {
      const plan = containers.startPlan(deps.os);
      if (plan.terminal) return { terminal: homeTerm(m, plan.terminal) };
      const [file, args] = plan.exec!;
      await new Promise<void>((resolve, reject) => {
        const c = spawn(file, args, { detached: true, stdio: 'ignore' });
        c.once('error', (e) => reject(new RcError('internal', `couldn't start Docker: ${e.message}`)));
        c.once('spawn', () => { c.unref(); resolve(); });
      });
      return {};
    },
  };

  const owner = { name: config.name, role: 'owner' as const };
  const boardHandlers: Record<string, Handler> = {
    boardList: async (m) => ({ boards: m.all === true ? acrossProjects((cwd) => new Boards(cwd).list(), boardProjects) : boardsOf(m).list() }),
    boardCreate: async (m) => { const cwd = boardCwd(m); const board = new Boards(cwd).create(String(m.title ?? '')); boardFolders.add(cwd); changedIn(cwd)(board.id, board.version); return { board }; },
    boardDelete: async (m) => { boardsOf(m).delete(String(m.boardId)); changedIn(boardCwd(m))(String(m.boardId)); },
    boardGet: async (m) => boardsOf(m).get(String(m.boardId)),
    boardApply: async (m) => { const board = boardsOf(m).apply(String(m.boardId), m.ops); changedIn(boardCwd(m))(board.id, board.version); return { board }; },
    boardHistory: async (m) => ({ versions: boardsOf(m).history(String(m.boardId)) }),
    boardRestore: async (m) => { const board = boardsOf(m).restore(String(m.boardId), Number(m.version)); changedIn(boardCwd(m))(board.id, board.version); return { board }; },
    commentAdd: async (m) => { const comment = boardsOf(m).addComment(String(m.boardId), { frameId: String(m.frameId), anchor: m.anchor, text: String(m.text ?? ''), author: owner, voice: m.voice === true }); changedIn(boardCwd(m))(String(m.boardId)); return { comment }; },
    commentReply: async (m) => { const comment = boardsOf(m).reply(String(m.boardId), String(m.commentId), String(m.text ?? ''), owner); changedIn(boardCwd(m))(String(m.boardId)); return { comment }; },
    commentResolve: async (m) => { const comment = boardsOf(m).resolve(String(m.boardId), String(m.commentId), m.resolved === true); changedIn(boardCwd(m))(String(m.boardId)); return { comment }; },
    commentsSend: async (m) => {
      const cwd = boardCwd(m);
      const b = new Boards(cwd);
      const boardId = String(m.boardId);
      const frame = b.get(boardId).board.frames.find((f) => f.id === String(m.frameId));
      if (!frame || frame.source.kind !== 'html') throw new BadRequest('only design frames can be sent to the agent');
      const open = b.openComments(boardId, frame.id);
      if (!open.length) throw new BadRequest('there are no open comments on this frame');
      const r = await startDesign(cwd, { request: `Update "${frame.title}" using the review comments.`, kind: 'screen', artifactId: frame.source.artifactId, device: frame.device, cli: m.cli, notes: commentsPrompt(open) });
      const board = b.markSent(boardId, frame.id, r.version);
      changedIn(boardCwd(m))(boardId, board.version);
      return { ...r, sent: open.length };
    },
    commentToTask: async (m) => {
      const cwd = boardCwd(m);
      const b = new Boards(cwd);
      const boardId = String(m.boardId);
      const { board, comments } = b.get(boardId);
      const c = comments.find((x) => x.id === String(m.commentId));
      if (!c) throw new NotFound('comment not found');
      const frame = board.frames.find((f) => f.id === c.frameId);
      const body = `${c.text}\n\n— ${c.author.name}, on "${frame?.title ?? 'a frame'}" in board "${board.title}"`;
      let comment;
      if (m.kind === 'issue') {
        const url = await ghIssue(cwd, c.text.split('\n')[0]!.slice(0, 120), body);
        comment = b.setTask(boardId, c.id, { kind: 'issue', url });
      } else if (m.kind === 'session') {
        const s = await sessions.create({ cwd, cli: String(m.cli ?? 'claude'), askBefore: 'risky', prompt: `Design review comment to implement:\n${body}`, title: c.text.slice(0, 60), boardTools: false });
        comment = b.setTask(boardId, c.id, { kind: 'session', sessionId: s.id });
      } else throw new BadRequest('kind must be issue or session');
      changedIn(boardCwd(m))(boardId);
      return { comment };
    },
    frameDecision: async (m) => { const r = boardsOf(m).decide(String(m.boardId), String(m.frameId), m.decision, owner.name, m.note ? String(m.note) : undefined); changedIn(boardCwd(m))(r.board.id, r.board.version); return r; },
    boardExport: async (m) => ({ html: boardsOf(m).exportHtml(String(m.boardId)) }),
    boardPage: async () => ({ html: boardPage() }),
    boardAi: async (m) => boardAi.run(boardCwd(m), String(m.boardId), m),
    boardBuild: async (m) => boardAi.build(boardCwd(m), String(m.boardId), { cli: m.cli, frameIds: m.frameIds }),
    boardAiCancel: async (m) => boardAi.cancel(String(m.jobId)),
    boardBuildCancel: async (m) => ({ dropped: boardAi.cancelQueued(String(m.boardId)) }),
    boardApplyTokens: async (m) => {
      const cwd = boardCwd(m);
      const tokens = Object.entries(new Boards(cwd).get(String(m.boardId)).board.tokens ?? {});
      if (!tokens.length) throw new BadRequest('save some design tokens first');
      const s = await sessions.create({ cwd, cli: String(m.cli ?? 'claude'), askBefore: 'risky', title: 'Apply design tokens', boardTools: false,
        prompt: `Apply these design tokens to this project's styling (its Tailwind config, CSS variables or theme file — whichever it uses). Change existing values; do not restyle anything else.\n${tokens.map(([k, v]) => `- ${k}: ${v}`).join('\n')}` });
      return { sessionId: s.id };
    },
    boardExportSite: async (m) => ({ html: exportSite(boardPage(), boardCwd(m), String(m.boardId)) }),
    boardShare: async (m) => {
      const cwd = boardCwd(m);
      const r = await boardShares.create({ cwd, boardId: String(m.boardId), role: m.role, hours: m.hours, passcode: m.passcode, suggest: m.suggest });
      return { shareId: r.shareId, url: r.url, expiresAt: r.expiresAt, ready: r.ready };
    },
    boardUnshare: async (m) => boardShares.revoke(String(m.shareId)),
    boardShares: async (m) => ({ shares: boardShares.list({ cwd: m.cwd ? boardCwd(m) : undefined, boardId: m.boardId ? String(m.boardId) : undefined }) }),
    suggestions: async (m) => ({ suggestions: boardsOf(m).suggestions(String(m.boardId)) }),
    suggestionDecide: async (m) => {
      const cwd = boardCwd(m);
      const board = new Boards(cwd).decideSuggestion(String(m.boardId), String(m.suggestionId), m.accept === true);
      if (board) changedIn(cwd)(board.id, board.version);
      return board ? { board } : {};
    },
  };

  const handlers: Record<string, Handler> = {
    // Recent projects plus folders that only a session has used, so every project with designs or boards is pickable
    listProjects: async () => ({ projects: [...new Set([...config.recentProjects, ...sessions.list().map((x) => x.cwd)])].map((p) => ({ path: p, name: basename(p) })) }),
    listSessions: async () => ({ sessions: sessions.list() }),
    setLidProtection: async (m) => {
      await applyLid(m.on);
    },
    setLidTimeout: async (m) => {
      const min = Number(m.minutes);
      if (!(min === 0 || LID_TIMEOUT_CHOICES.includes(min))) throw new BadRequest(`minutes must be 0 or one of ${LID_TIMEOUT_CHOICES.join(', ')}`);
      if (min === 0) delete config.lidTimeoutMin;
      else config.lidTimeoutMin = min;
      saveConfig(config);
      await awake.setTimeoutMin(min || null);
      await broadcastMachine();
    },
    sendNow: async (m) => sessions.sendNow(sess(m).id, String(m.queueId ?? '')),
    answerQuestion: async (m) => {
      const action = m.action;
      if (action !== 'accept' && action !== 'decline') throw new BadRequest('action must be accept or decline');
      const values = m.values && typeof m.values === 'object' && !Array.isArray(m.values) ? m.values : {};
      sessions.answerQuestion(sess(m).id, String(m.requestId ?? ''), action, values);
    },
    renameSession: async (m) => ({ session: sessions.rename(sess(m).id, String(m.title ?? '')) }),
    /** Live + ended + saved sessions from every tool in one list, newest first, filtered and paged (50). */
    listAllSessions: async (m) => {
      const live = sessions.list();
      const liveSaved = new Set(live.map((x) => x.savedId).filter(Boolean));
      const saved = (await Promise.all(adapters.map(async (a) => {
        const l = await Promise.race([a.listSaved?.().catch(() => []) ?? [], new Promise<[]>((r) => setTimeout(() => r([]), 3_000))]);
        return l.map((x) => ({ ...x, cli: a.id }));
      }))).flat().filter((x) => !liveSaved.has(x.id));
      const rows = [
        ...live.map((x) => ({ sessionId: x.id, savedId: x.savedId, cli: x.cli, title: x.title, cwd: x.cwd, project: x.project, branch: x.branch, state: x.state, updatedAt: x.updatedAt, needsYou: x.state === 'needs_you' })),
        ...saved.map((x) => ({ savedId: x.id, cli: x.cli, title: x.title, cwd: x.cwd, project: basename(x.cwd), state: 'saved', updatedAt: x.updatedAt, needsYou: false })),
      ].filter((r) => (!m.cli || r.cli === m.cli) && (!m.project || r.project === m.project) && (!m.state || r.state === m.state))
        .sort((a, b) => Number(b.needsYou) - Number(a.needsYou) || b.updatedAt.localeCompare(a.updatedAt));
      const limit = Math.min(Math.max(Number(m.limit) || 50, 1), 200);
      const start = Math.max(Number(m.cursor) || 0, 0);
      const page = rows.slice(start, start + limit);
      return { sessions: page, ...(start + limit < rows.length ? { next: String(start + limit) } : {}), total: rows.length };
    },
    listSaved: async () => {
      const all = await Promise.all(adapters.map((a) => a.listSaved?.().catch(() => []) ?? []));
      return { saved: all.flat() };
    },
    newSession: async (m) => {
      const cwd = String(m.cwd ?? '');
      try {
        if (!statSync(cwd).isDirectory()) throw 0;
      } catch {
        throw new BadRequest('project folder not found');
      }
      const askBefore = ['everything', 'risky', 'nothing'].includes(m.askBefore) ? m.askBefore : 'risky';
      const atts = parseAttachments(m.attachments);
      validateAttachments(atts, cwd);
      const title = typeof m.title === 'string' && m.title.trim() ? m.title : undefined;
      const wt = m.worktree ? await createWorktree(cwd, title || String(m.prompt ?? '') || 'session') : undefined;
      let session;
      try {
        session = await sessions.create({ cwd: wt?.cwd ?? cwd, cli: String(m.cli ?? 'kiro'), model: m.model, agent: m.agent, askBefore, prompt: m.prompt, title, attachments: atts, worktree: wt });
      } catch (e) {
        if (wt) await finishWorktree(wt, 'delete').catch(() => {});
        throw e;
      }
      if (wt) rememberWorktree(wt, session.title);
      config.recentProjects = [cwd, ...config.recentProjects.filter((p) => p !== cwd)].slice(0, MAX_RECENT_PROJECTS);
      saveConfig(config);
      return { session };
    },
    resume: async (m) => ({ session: await sessions.resume(String(m.savedSessionId)) }),
    prompt: async (m) => {
      const s = sess(m);
      if (s.state === 'ended') throw new RcError('conflict', 'session ended');
      const atts = parseAttachments(m.attachments);
      validateAttachments(atts, s.cwd);
      const queued = sessions.busy(s.id);
      const p = sessions.prompt(s.id, String(m.text ?? ''), atts);
      if (queued) await p; // queued: resolves at once, or conflict when the queue is full
      else p.catch(() => {}); // a new turn: progress arrives as events
    },
    cancel: async (m) => sessions.cancel(sess(m).id),
    endSession: async (m) => {
      const s = sess(m);
      const action = m.worktree === undefined ? undefined : String(m.worktree);
      if (action !== undefined && !['keep', 'merge', 'delete'].includes(action)) throw new BadRequest('worktree must be keep, merge or delete');
      // merge before ending: if it's refused the session keeps running and nothing is lost;
      // remove the folder only after ending, so the agent isn't working in a folder that disappears
      const w = s.worktree;
      if (w && action === 'merge') {
        if (['working', 'needs_you', 'starting'].includes(s.state)) throw new ConflictError('the agent is busy — wait for it to finish or stop it, then merge');
        await finishWorktree(w, 'merge');
      }
      sessions.end(s.id);
      if (w && (action === 'merge' || action === 'delete')) await dropWorktree(w, action);
    },
    listWorktrees: async () => {
      const live = sessions.list().filter((x) => x.state !== 'ended' && x.worktree);
      return { worktrees: listWorktrees().map((w) => ({ ...w, sessionId: live.find((x) => x.worktree!.path === w.path)?.id })) };
    },
    finishWorktree: async (m) => {
      const w = listWorktrees().find((x) => x.path === String(m.path));
      if (!w) throw new NotFound('worktree not found');
      const action = String(m.action);
      if (!['merge', 'delete'].includes(action)) throw new BadRequest('action must be merge or delete');
      if (sessions.list().some((x) => x.state !== 'ended' && x.worktree?.path === w.path)) throw new ConflictError('a session is still running in this worktree — end it first');
      if (action === 'merge') await finishWorktree(w, 'merge');
      await dropWorktree(w, action as 'merge' | 'delete');
    },
    permission: async (m) => sessions.answer(sess(m).id, String(m.requestId), String(m.optionId)),
    setModel: async (m) => sessions.setModel(sess(m).id, String(m.value)),
    setAgent: async (m) => sessions.setAgent(sess(m).id, String(m.value)),
    agentInfo: async (m) => ({ info: sessions.agentInfo(sess(m).id) }),
    getChanges: async (m) => {
      const s = sess(m);
      const files = await git.changes(s.cwd, sessions.touched(s.id), sessions.prior(s.id));
      const otherSessionInRepo = sessions.list().some((o) => o.id !== s.id && o.cwd === s.cwd && o.state !== 'ended' && o.state !== 'error');
      return { files, otherSessionInRepo };
    },
    commit: async (m) => {
      const s = sess(m);
      const files = await git.changes(s.cwd, sessions.touched(s.id), sessions.prior(s.id));
      const paths = files.filter((f) => f.fromSession).map((f) => f.path);
      if (!paths.length) throw new BadRequest('this session has no changes to commit');
      const message = String(m.message ?? '').trim() || s.title;
      return { commit: await git.commit(s.cwd, paths, message) };
    },
    gitBlame: async (m) => { const s = sess(m); const rel = String(m.path ?? ''); safeResolve(s.cwd, rel); return { lines: await git.blame(s.cwd, rel) }; },
    gitFileLog: async (m) => { const s = sess(m); const rel = String(m.path ?? ''); safeResolve(s.cwd, rel); return { commits: await git.fileLog(s.cwd, rel) }; },
    searchFiles: async (m) => ({ files: await searchFiles(sess(m).cwd, String(m.query ?? '')) }),
    grep: async (m) => grep(sess(m).cwd, String(m.query ?? ''), { regex: !!m.regex, caseSensitive: !!m.caseSensitive }, rgPath()),
    gitStatus: async (m) => repo.repoStatus(sess(m).cwd),
    gitStage: async (m) => { const s = sess(m); const ps = pathsOf(m, s.cwd); await repo.stage(s.cwd, ps); await sessions.refresh(s.id); },
    gitUnstage: async (m) => { const s = sess(m); const ps = pathsOf(m, s.cwd); await repo.unstage(s.cwd, ps); await sessions.refresh(s.id); },
    gitCommit: async (m) => {
      const s = sess(m);
      const sha = await repo.commitStaged(s.cwd, String(m.message ?? ''), !!m.amend);
      await sessions.refresh(s.id);
      if (m.push) await repo.push(s.cwd);
      return { sha };
    },
    gitPush: async (m) => repo.push(sess(m).cwd),
    gitPull: async (m) => { const s = sess(m); const r = await repo.pull(s.cwd); await sessions.refresh(s.id); return r; },
    gitFetch: async (m) => { await repo.fetch(sess(m).cwd); },
    gitStash: async (m) => {
      const s = sess(m);
      const action = String(m.action ?? 'list');
      if (action !== 'list') {
        if (!['push', 'pop', 'drop'].includes(action)) throw new BadRequest('unknown stash action');
        await repo.stash(s.cwd, action as 'push' | 'pop' | 'drop', m.ref === undefined ? undefined : String(m.ref), m.message === undefined ? undefined : String(m.message));
        await sessions.refresh(s.id);
      }
      return { stashes: await repo.stashes(s.cwd) };
    },
    gitBranches: async (m) => repo.branches(sess(m).cwd),
    gitBranchCreate: async (m) => { const s = sess(m); await repo.createBranch(s.cwd, String(m.name ?? ''), m.from === undefined ? undefined : String(m.from)); await sessions.refresh(s.id); },
    gitLog: async (m) => repo.log(sess(m).cwd, m.cursor === undefined ? undefined : String(m.cursor)),
    gitShow: async (m) => repo.show(sess(m).cwd, String(m.sha ?? '')),
    gitRevertCommit: async (m) => { const s = sess(m); const sha = await repo.revertCommit(s.cwd, String(m.sha ?? '')); await sessions.refresh(s.id); return { sha }; },
    gitCherryPick: async (m) => { const s = sess(m); const sha = await repo.cherryPick(s.cwd, String(m.sha ?? '')); await sessions.refresh(s.id); return { sha }; },
    gitCreatePr: async (m) => repo.createPr(sess(m).cwd, { title: m.title ? String(m.title) : undefined, body: m.body ? String(m.body) : undefined }),
    suggestCommitMessage: async (m) => {
      const s = sess(m);
      const a = sessions.adapterOf(s.id);
      if (!a.oneShot) throw new RcError('unsupported', `${a.name} can't write commit messages`);
      return { message: await repo.suggestMessage(s.cwd, (p) => a.oneShot!(p, s.cwd)) };
    },
    gitSwitch: async (m) => { const s = sess(m); await repo.switchBranch(s.cwd, String(m.name ?? '')); await sessions.refresh(s.id); },
    previewOpen: async (m) => previews.open(Number(m.port)),
    previewClose: async (m) => previews.close(String(m.previewId)),
    previewNetDetail: async (m) => ({ entry: previews.netDetail(String(m.previewId), String(m.requestId)) }),
    previewReplay: async (m) => ({ entry: await previews.replay(String(m.previewId), String(m.requestId)) }),
    searchSessions: async (m) => ({ hits: await searchSessions(sessions.dir, String(m.query ?? '')) }),
    listScripts: async (m) => listScripts(projectCwd(m)),
    ...boardHandlers,
    ...knowledgeHandlers,
    ...containerHandlers,
    // ---- scheduler ----
    listSchedules: async () => sched().list(),
    saveSchedule: async (m) => {
      const input = m.schedule ?? {};
      input.cwd = projectCwd({ cwd: input.cwd }); // only known project folders, like terminals
      return { schedule: sched().save(input) };
    },
    deleteSchedule: async (m) => { sched().delete(String(m.scheduleId)); },
    setScheduleEnabled: async (m) => {
      if (typeof m.enabled !== 'boolean') throw new BadRequest('enabled must be true or false');
      return { schedule: sched().setEnabled(String(m.scheduleId), m.enabled) };
    },
    setSchedulesPaused: async (m) => {
      if (typeof m.paused !== 'boolean') throw new BadRequest('paused must be true or false');
      sched().setPaused(m.paused);
    },
    runScheduleNow: async (m) => ({ run: await sched().runNow(String(m.scheduleId)) }),
    cancelRun: async (m) => {
      const r = runs.get(String(m.runId));
      if (!r) throw new NotFound('run not found');
      runs.cancel(r.id);
    },
    listRuns: async (m) => ({ runs: runs.list({ scheduleId: m.scheduleId ? String(m.scheduleId) : undefined, limit: Math.min(Math.max(Number(m.limit) || 50, 1), 200) }) }),
    setMorningReport: async (m) => ({ report: sched().setReport(m.enabled === true, String(m.at ?? '08:00')) }),
    getMorningReport: async () => { const report = sched().latestReport(); return report ? { report } : {}; },
    recap: async (m) => {
      const since = Date.parse(String(m.since ?? ''));
      if (Number.isNaN(since)) throw new BadRequest('since must be an ISO time');
      return { items: recapItems(sessions.list(), (id) => sessions.log(id).since(0), since) };
    },
    // ---- rc update ----
    updateCheck: async () => updater.check(),
    updateApply: async (m) => updater.apply({ force: m.force === true }),
    // ---- design studio ----
    designList: async (m) => ({ artifacts: m.all === true ? acrossProjects(listArtifacts) : listArtifacts(boardCwd(m)) }),
    designStart: async (m) => startDesign(projectCwd(m), m),
    /** One version's files; a Tailwind CDN tag is swapped for a bundled copy so the phone shows it offline. */
    designGet: async (m) => {
      const v = readVersion(boardCwd(m), String(m.artifactId), Number(m.version));
      if (!needsTailwind(v.files)) return v; // no network wait for designs that don't use the CDN
      return { ...v, files: vendorTailwind(v.files, await tailwindScript({ cacheDir: rcHome(), fetch })) };
    },
    designDelete: async (m) => { deleteArtifact(projectCwd(m), String(m.artifactId)); },
    designShare: async (m) => {
      const cwd = projectCwd(m);
      readVersion(cwd, String(m.artifactId), Number(m.version)); // exists, ready and within limits
      const hours = Math.min(Math.max(Number(m.hours) || 24, 1), 168);
      const dir = join(artifactsRoot(cwd), String(m.artifactId), `v${Number(m.version)}`);
      const srv = await serveVersion(dir, hours * 3_600_000);
      try {
        const t = await cloudflaredTunnel(findCloudflared(rcHome(), whichBin))(srv.port);
        await waitForDns(new URL(t.url).hostname, publicResolve());
        const shareId = srv.token.slice(0, 12);
        const stop = () => { srv.stop(); t.stop(); shares.delete(shareId); };
        const timer = setTimeout(stop, hours * 3_600_000); timer.unref();
        shares.set(shareId, { stop, timer });
        return { shareId, url: `${t.url}/${srv.token}/`, expiresAt: new Date(srv.expiresAt).toISOString() };
      } catch (e) { srv.stop(); throw new RcError('internal', `couldn't create the link: ${(e as Error).message}`); }
    },
    designUnshare: async (m) => { const s = shares.get(String(m.shareId)); if (!s) throw new NotFound('link not found'); clearTimeout(s.timer); s.stop(); },
    termOpen: async (m) => ({ terminal: terms.open({ cwd: projectCwd(m), cmd: m.cmd ? String(m.cmd) : undefined, cols: Number(m.cols) || 80, rows: Number(m.rows) || 24, sessionId: m.sessionId ? String(m.sessionId) : undefined }) }),
    termInput: async (m) => terms.input(String(m.termId), String(m.data ?? '')),
    termResize: async (m) => terms.resize(String(m.termId), Number(m.cols), Number(m.rows)),
    termKill: async (m) => terms.kill(String(m.termId)),
    ...browserHandlers,
    phoneList: async (_m, _ctx, ws) => ({ phones: phones.list().map((p) => ({ phoneId: p.id, name: p.name, addedAt: p.addedAt, lastSeenAt: p.lastSeenAt, you: !!ws && phoneOf.get(ws) === p.id, online: [...phoneOf.values()].includes(p.id) })) }),
    phoneRemove: async (m) => {
      const id = String(m.phoneId ?? '');
      if (!phones.remove(id)) throw new NotFound('that phone is not on the list any more');
      for (const [ws, who] of [...phoneOf]) if (who === id) ws.close(CLOSE_UNAUTHORIZED, 'removed');
    },
    termList: async () => ({ terminals: terms.list() }),
    termReplay: async (m) => terms.replay(String(m.termId), Number(m.fromOffset) || 0),
    revertHunk: async (m) => {
      const s = sess(m);
      const rel = String(m.path ?? '');
      safeResolve(s.cwd, rel);
      await git.revertHunk(s.cwd, rel, Number(m.hunk), String(m.hunkHash ?? ''));
      await sessions.refresh(s.id);
    },
    getDiff: async (m) => {
      const s = sess(m);
      const rel = String(m.path ?? '');
      safeResolve(s.cwd, rel);
      return git.diff(s.cwd, rel);
    },
    listFiles: async (m) => ({ entries: listFiles(sess(m).cwd, String(m.path ?? '')) }),
    readFile: async (m) => readText(sess(m).cwd, String(m.path ?? '')),
    listDirs: async (m) => ({ dirs: listDirs(String(m.path || homedir())) }),
    getUsage: async (m) => ({ days: usageDays(sessions.dir, Math.min(Math.max(Number(m.days) || USAGE_DEFAULT_DAYS, 1), USAGE_MAX_DAYS)) }),
    discard: async (m) => {
      const s = sess(m);
      const touched = sessions.touched(s.id);
      const paths: string[] = Array.isArray(m.paths) ? m.paths.map(String) : [...touched];
      paths.forEach((p) => safeResolve(s.cwd, p));
      const foreign = paths.filter((p) => !touched.has(p));
      if (foreign.length) throw new RcError('bad_request', 'only files changed by this session can be discarded', { paths: foreign });
      if (!m.confirmPrior) {
        const prior = sessions.prior(s.id);
        const risky = paths.filter((p) => prior.has(p));
        if (risky.length) throw new RcError('conflict', 'these files also had your own uncommitted edits', { paths: risky });
      }
      await git.restore(s.cwd, paths);
    },
  };

  /** The lid switch: the phone's `setLidProtection` and the portal both come here, so they cannot disagree. */
  async function applyLid(on: unknown): Promise<void> {
    if (typeof on !== 'boolean') throw new BadRequest('on must be true or false');
    config.lidProtection = on;
    saveConfig(config);
    await awake.setLid(on);
    await broadcastMachine();
  }

  /** New token: saved first (a failed save changes nothing), then every phone link is closed. The old token's phone retries are not counted as guesses for a while. */
  async function rotateToken(): Promise<number> {
    const next = randomBytes(32).toString('hex');
    const old = config.token;
    saveConfig({ ...config, token: next });
    config.token = next;
    prevToken = { hash: sha(old), until: Date.now() + TOKEN_ROTATE_GRACE_MS };
    rotated = true;
    phones.clear();
    deps.onRotate?.();
    return registry.closeAll(CLOSE_UNAUTHORIZED, 'token rotated');
  }

  /** A phone that lost its connection repeats an action with the same id: do it once, answer twice. */
  const once = new Once();

  function onConnection(ws: WebSocket, ip: string, req: import('node:http').IncomingMessage) {
    let authed = false;
    let alive = true;
    let transcript: Buffer | null = null; // version 2 of the seal: what the phone signs to prove its key
    ws.on('pong', () => { alive = true; registry.touch(ws); });
    const pinger = setInterval(() => {
      if (!alive) return ws.terminate();
      alive = false;
      const who = phoneOf.get(ws);
      if (who && !phones.has(who)) return ws.close(CLOSE_UNAUTHORIZED, 'removed'); // removed with `rc phones remove`
      ws.ping();
    }, WS_PING_MS);
    pinger.unref();
    const helloTimer = setTimeout(() => { if (!authed) ws.close(CLOSE_UNAUTHORIZED, 'hello timeout'); }, HELLO_TIMEOUT_MS);
    helloTimer.unref();
    ws.on('message', async (data, binary) => {
      registry.touch(ws);
      let text: string;
      const seal = seals.get(ws);
      if (binary && !seal) {
        // The phone's greeting; from here on both sides seal everything.
        if (!authed && isV2(data as Buffer)) {
          const h = answerPhone(config.token, data as Buffer, phones, WS_MAX_PAYLOAD);
          if (!h) return ws.close(CLOSE_BAD_JSON, 'bad greeting');
          ws.send(h.greeting);
          transcript = h.transcript;
          return void seals.set(ws, h.seal);
        }
        const mine = RelaySeal.greeting();
        const made = authed ? null : RelaySeal.make('computer', config.token, data as Buffer, mine, WS_MAX_PAYLOAD);
        if (!made) return ws.close(CLOSE_BAD_JSON, 'bad greeting');
        ws.send(mine);
        return void seals.set(ws, made);
      }
      if (seal) {
        if (!binary) return ws.close(CLOSE_BAD_JSON, 'not sealed');
        try {
          const m = seal.open(data as Buffer);
          if (m.kind === 'ping') return ws.send(seal.pong());
          if (m.kind !== 'text') return;
          text = m.text;
        } catch {
          // Before hello: another token. After it: something on the way changed the record, and the phone should just connect again.
          if (authed) return ws.close(CLOSE_BAD_JSON, 'broken record');
          guard.fail(ip);
          return ws.close(CLOSE_UNAUTHORIZED, 'unauthorized');
        }
      } else text = String(data);
      let msg: any;
      try {
        msg = JSON.parse(text);
      } catch {
        return ws.close(CLOSE_BAD_JSON, 'bad json');
      }
      const id = msg?.id;
      if (!authed) {
        if (msg?.type !== 'hello') return ws.close(CLOSE_UNAUTHORIZED, 'hello first');
        if (msg.protocol !== PROTOCOL_VERSION) {
          send(ws, { replyTo: id, ok: false, error: { code: 'bad_request', message: 'Update the app or the daemon — protocol versions differ.' } });
          return ws.close(CLOSE_BAD_JSON, 'protocol');
        }
        if (!tokenOk(msg.token, config.token)) {
          const oldPhone = prevToken && Date.now() < prevToken.until && typeof msg.token === 'string' && sha(msg.token) === prevToken.hash;
          if (!oldPhone) guard.fail(ip);
          if (guard.alarm() && !alarmLogged) {
            alarmLogged = true;
            console.error('[rc] ALARM: many wrong pairing tokens in the last hour — someone may be guessing. Re-pair to rotate the token if this continues.');
          }
          send(ws, { replyTo: id, ok: false, error: { code: 'unauthorized', message: 'This phone is not paired with this computer.' } });
          return ws.close(CLOSE_UNAUTHORIZED, 'unauthorized');
        }
        // The token is shared; the key is this phone's own. Once one phone has a key, no phone gets in without one.
        const phone = transcript ? phones.admit(msg.phone, transcript) : null;
        if (!phone && (transcript || phones.required)) {
          guard.fail(ip);
          send(ws, { replyTo: id, ok: false, error: { code: 'unauthorized', message: transcript ? 'This phone is not on the computer\'s list. Scan a new pairing code.' : 'This computer now gives each phone its own key. Update the app and scan a new pairing code.' } });
          return ws.close(CLOSE_UNAUTHORIZED, 'unauthorized');
        }
        if (phone) phoneOf.set(ws, phone.id);
        authed = true;
        clearTimeout(helloTimer);
        const m = await machine();
        send(ws, { replyTo: id, ok: true, machine: m, sessions: sessions.list(), terminals: terms.list(), ...(deps.relay ? { relay: deps.relay.config } : {}) });
        void ports.poll().catch(() => {});
        const last = (msg.lastSeq ?? {}) as Record<string, number>;
        for (const s of sessions.list()) {
          for (const e of sessions.log(s.id).since(Number(last[s.id] ?? 0))) {
            send(ws, { type: 'event', sessionId: s.id, seq: e.seq, event: e.event });
          }
        }
        if (ws.readyState !== WebSocket.OPEN) return; // dropped while we were answering hello: not connected
        const viaTunnel = req.headers['cf-connecting-ip'] !== undefined;
        registry.add(ws, { ip, host: String(req.headers.host ?? '') || null });
        if (viaTunnel) history?.recordPhone(String(req.headers.host ?? ''), ip); // live events only after replay, so nothing is duplicated or reordered
        void awake.setClients(clients.size).catch(() => {});
        return;
      }
      const h = handlers[msg?.type];
      if (!h) return send(ws, { replyTo: id, ok: false, error: { code: 'bad_request', message: `unknown request ${msg?.type}` } });
      try {
        const result = (await once.run(msg.reqId, () => h(msg, deps, ws))) ?? {};
        send(ws, { replyTo: id, ok: true, ...result });
      } catch (e: any) {
        send(ws, { replyTo: id, ok: false, error: { code: codeOf(e), message: e?.message ?? String(e), ...(e?.extra ?? {}) } });
      }
    });
    const gone = () => {
      const was = registry.remove(ws);
      phoneOf.delete(ws);
      void unwatch(ws);
      clearInterval(pinger); clearTimeout(helloTimer);
      containers.stopOwner(ws); // its log streams have no one to go to
      if (was) void awake.setClients(clients.size).catch(() => {});
    };
    ws.on('close', gone);
    ws.on('error', gone);
  }

  /** POST /hook/<scheduleId>: a signed webhook starts a schedule. Bad signatures count like wrong tokens. */
  const hook = (req: import('node:http').IncomingMessage, res: import('node:http').ServerResponse, id: string) => {
    const ip = clientIp(req);
    if (guard.blocked(ip)) return void res.writeHead(429).end();
    const chunks: Buffer[] = [];
    let size = 0;
    let tooBig = false;
    req.on('data', (c: Buffer) => {
      if (tooBig) return;
      size += c.length;
      if (size > WEBHOOK_MAX_BODY) { tooBig = true; res.writeHead(413, { connection: 'close' }).end(() => req.destroy()); } else chunks.push(c);
    });
    req.on('end', async () => {
      if (tooBig || res.headersSent) return;
      const sig = req.headers['x-rc-signature'];
      const r = schedulerError ? { status: 404 } as { status: number; skipped?: string } : await scheduler.webhook(id, Buffer.concat(chunks), Array.isArray(sig) ? sig[0] : sig).catch(() => ({ status: 500 }) as { status: number; skipped?: string });
      if (r.status === 401) guard.fail(ip);
      res.writeHead(r.status, { 'content-type': 'application/json' }).end(JSON.stringify(r.skipped ? { skipped: r.skipped } : { ok: r.status === 202 }));
    });
  };

  const http: Server = createServer((req, res) => {
    if (req.method === 'GET' && req.url === '/healthz') return void res.writeHead(200, { 'content-type': 'text/plain' }).end('ok');
    const path = requestPath(req);
    if (path === null) return void res.writeHead(400, { connection: 'close' }).end();
    const hm = req.method === 'POST' ? /^\/hook\/([0-9a-f-]{36})$/.exec(path) : null;
    if (hm) return hook(req, res, hm[1]!);
    if (path === MCP_PATH) {
      // like /hook: the port can be reachable through the tunnel, so wrong secrets count towards the IP's lock-out
      const ip = clientIp(req);
      if (guard.blocked(ip)) return void res.writeHead(429).end();
      return void notesMcp.handle(req, res).then(
        () => { if (res.statusCode === 401) guard.fail(ip); },
        () => { if (!res.headersSent) res.writeHead(500).end(); },
      );
    }
    res.writeHead(404).end();
  });
  const wss = new WebSocketServer({ noServer: true, maxPayload: WS_MAX_PAYLOAD });
  http.on('upgrade', (req, socket, head) => {
    const ip = clientIp(req);
    const path = requestPath(req);
    if (path === null) return void socket.end('HTTP/1.1 400 Bad Request\r\n\r\n');
    if (path !== WS_PATH) return void socket.end('HTTP/1.1 404 Not Found\r\n\r\n');
    // The phone app is not a web page. A browser page (which always sends Origin) must not be able to talk to /v1 and get this address blocked.
    if (/^https?:/i.test(String(req.headers.origin ?? ''))) return void socket.end('HTTP/1.1 403 Forbidden\r\n\r\n');
    if (guard.blocked(ip)) return void socket.end('HTTP/1.1 429 Too Many Requests\r\n\r\n');
    wss.handleUpgrade(req, socket, head, (ws) => onConnection(ws, ip, req));
  });
  await new Promise<void>((resolve, reject) => {
    http.once('error', reject);
    http.listen(config.port, LOCALHOST, () => resolve());
  });
  const port = (http.address() as any).port;
  httpPort = port;

  // The admin portal is optional: if it cannot start (port busy), rc keeps running and the phone works as before.
  const timeline = adminOn ? new Timeline(home) : null;
  if (adminOn) {
    const timelineStats = new StatsSampler(deps.os);
    const portalStats = new StatsSampler(deps.os);
    const log = deps.adminOverrides?.log ?? ((l: string) => console.log(l));
    history!.recordTunnel(deps.tunnel());
    registry.on('change', () => adminBus.changed());
    guard.onChange = () => adminBus.changed();
    timeline!.start(() => {
      const st = timelineStats.sample(), tun = deps.tunnel();
      return { cpu: st.cpu, mem: st.mem, ...(st.battery !== undefined ? { batt: st.battery, chg: !!st.charging } : {}), up: tun.healthy ? 1 : 0, ph: registry.size };
    });
    try {
      admin = await createAdmin({
        config, home, os: deps.os, startedAt, version: { package: version.package, ...(version.commit ? { commit: version.commit } : {}) },
        awake, tunnel: deps.tunnel, stats: portalStats, registry, history: history!, timeline: timeline!, guard,
        sessionList: () => sessions.list(), usage: () => usageDays(sessions.dir, USAGE_DEFAULT_DAYS),
        powerLog: deps.adminOverrides?.powerLog ?? new PowerLog(deps.os),
        dns: deps.adminOverrides?.dns ?? (async (h) => Boolean(await waitForDns(h, publicResolve(), 5000))),
        relay: deps.relay ? () => ({ config: deps.relay!.config, connected: deps.relay!.status().connected }) : undefined,
        applyLid, rotateToken, pairing: () => phones.pairing(), rotatedSinceStart: () => rotated, bus: adminBus, log, fetchFn: deps.adminOverrides?.fetchFn,
        port: config.adminPort, logFile: join(home, LOG_FILE), update: () => updater.check(), batteryPolicy: new CriticalBattery(deps.os),
      });
      adminPortNow = admin.port;
    } catch (e: any) {
      console.error(`[rc] admin portal could not start: ${e?.code ?? e?.message ?? e}`);
    }
  }

  return {
    port,
    address: LOCALHOST,
    adminPort: adminPortNow || null,
    admin,
    guard,
    broadcastMachine,
    notify,
    async close() {
      sessions.off('event', onEvent);
      sessions.off('event', onKnowledgeEvent);
      sessions.off('event', onBrowserSession);
      await browser.stop();
      sessions.setMcp(undefined);
      sessions.setTitler(undefined);
      knowledge.stop();
      codeMap.stop();
      for (const [k, f] of Object.entries(shareEvents)) boardShares.off(k, f);
      boardAi.off('done', onAiDone);
      boardAi.off('changed', onAiChanged);
      boardShares.stopAll();
      containers.off('job', onContainerJob);
      containers.stopAll();
      terms.off('data', onTermData);
      terms.off('exit', onTermExit);
      clearInterval(sweeper);
      clearInterval(statsTimer);
      updateTimers.forEach((t) => clearTimeout(t));
      scheduler.stop();
      scheduler.off('run', onRun);
      scheduler.off('changed', onSchedulesChanged);
      for (const s of [...shares.values()]) { clearTimeout(s.timer); s.stop(); }
      ports.stop();
      ports.off('change', onPorts);
      previews.off('net', onPreviewNet);
      await previews.stopAll();
      terms.killAll();
      sessions.off('activity', onActivity);
      wss.clients.forEach((ws) => ws.terminate());
      clients.clear();
      guard.onChange = undefined;
      timeline?.stop();
      history?.flush();
      await admin?.close();
      await new Promise((r) => { http.close(() => r(null)); http.closeAllConnections(); });
    },
  };
}

