import { createServer, type Server } from 'node:http';
import { timingSafeEqual } from 'node:crypto';
import { realpathSync, statSync } from 'node:fs';
import { basename, join, resolve as resolvePath, sep as pathSep } from 'node:path';
import { homedir } from 'node:os';
import { WebSocketServer, WebSocket } from 'ws';
import { saveConfig } from './config.ts';
import type { SessionManager } from './sessions.ts';
import type { Awake } from './awake.ts';
import * as git from './git.ts';
import { BadRequest, ConflictError, NotFound, RcError } from './errors.ts';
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
import { FEATURES, LID_TIMEOUT_CHOICES, PORTS_POLL_MS } from './constants/index.ts';
import { PreviewManager, cloudflaredTunnel, waitForDns, publicResolve, tcpListening } from './preview.ts';
import { findCloudflared } from './tunnel.ts';
import { rcHome } from './config.ts';
import { whichBin } from './tunnel.ts';
import type { CliAdapter, CliInfo, Config, Machine, OsKind, TunnelStatus } from './types/index.ts';
import { AuthGuard, clientIp } from './authguard.ts';
import {
  CLI_DETECT_CACHE_MS,
  HELLO_TIMEOUT_MS,
  PROTOCOL_VERSION,
  CLOSE_BAD_JSON,
  CLOSE_UNAUTHORIZED,
  LOCALHOST,
  WS_PING_MS,
  MAX_RECENT_PROJECTS,
  USAGE_DEFAULT_DAYS,
  USAGE_MAX_DAYS,
  WS_MAX_PAYLOAD,
  WS_PATH,
} from './constants/index.ts';

export { RcError };
export type ServerDeps = { config: Config; sessions: SessionManager; awake: Awake; adapters: CliAdapter[]; os: OsKind; tunnel: () => TunnelStatus; terminals?: TerminalManager; ports?: DevServerPoller; previews?: PreviewManager };
export type Handler = (msg: any, ctx: ServerDeps) => Promise<object | void>;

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

export type RunningServer = { port: number; address: string; guard: AuthGuard; broadcastMachine(): Promise<void>; close(): Promise<void> };

let rgCached: string | null | undefined;
const rgPath = () => (rgCached === undefined ? (rgCached = whichBin('rg')) : rgCached);

export async function startServer(deps: ServerDeps, guard = new AuthGuard()): Promise<RunningServer> {
  const { config, sessions, awake, adapters } = deps;
  const clients = new Set<WebSocket>();
  let alarmLogged = false;
  let cliCache: { at: number; list: CliInfo[] } | null = null;

  const stats = new StatsSampler(deps.os);
  async function machine(): Promise<Machine> {
    if (!cliCache || Date.now() - cliCache.at > CLI_DETECT_CACHE_MS) {
      cliCache = { at: Date.now(), list: await Promise.all(adapters.map((a) => a.detect())) };
    }
    const alarm = guard.alarm();
    return { id: config.machineId, name: config.name, os: deps.os, clis: cliCache.list, awake: awake.status(), tunnel: deps.tunnel(), devServers: ports.current, stats: stats.sample(), features: FEATURES, ...(alarm ? { alarm } : {}) };
  }

  const send = (ws: WebSocket, obj: object) => {
    if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(obj));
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
  const projectCwd = (m: any): string => {
    if (m.sessionId) return sess(m).cwd;
    let cwd: string;
    try { cwd = realpathSync(resolvePath(String(m.cwd ?? ''))); } catch { throw new BadRequest('project folder not found'); }
    const known = [...config.recentProjects, ...sessions.list().map((x) => x.cwd)].flatMap((k) => { try { return [realpathSync(k)]; } catch { return []; } });
    if (!known.some((k) => cwd === k || cwd.startsWith(k + pathSep))) throw new BadRequest('terminals can only open in a known project folder');
    return cwd;
  };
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
  });
  const onPreviewNet = (previewId: string, entry: object) => broadcast({ type: 'event', sessionId: null, seq: 0, event: { kind: 'preview_net', previewId, entry } });
  previews.on('net', onPreviewNet);
  const onPorts = () => { void broadcastMachine(); void previews.check(); };
  ports.on('change', onPorts);
  ports.start(PORTS_POLL_MS, () => clients.size > 0);
  const broadcastMachine = async () => broadcast({ type: 'event', sessionId: null, seq: 0, event: { kind: 'machine', machine: await machine() } });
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

  const handlers: Record<string, Handler> = {
    listProjects: async () => ({ projects: config.recentProjects.map((p) => ({ path: p, name: basename(p) })) }),
    listSessions: async () => ({ sessions: sessions.list() }),
    setLidProtection: async (m) => {
      if (typeof m.on !== 'boolean') throw new BadRequest('on must be true or false');
      config.lidProtection = m.on;
      saveConfig(config);
      await awake.setLid(m.on);
      await broadcastMachine();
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
    // ---- design studio ----
    designList: async (m) => ({ artifacts: listArtifacts(projectCwd(m)) }),
    designStart: async (m) => {
      const cwd = projectCwd(m);
      const request = String(m.request ?? '').trim();
      if (!request) throw new BadRequest('describe the design');
      const kind = (['screen', 'flow', 'component', 'landing', 'logo', 'table'].includes(m.kind) ? m.kind : 'screen') as ArtifactKind;
      const cli = String(m.cli ?? 'claude');
      const v = newVersion(cwd, { id: m.artifactId ? String(m.artifactId) : undefined, title: request.split('\n')[0], kind, agent: cli });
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
        const s = await sessions.create({ cwd, cli, askBefore: 'risky', prompt });
        sessionId = s.id;
      }
      attachSession(cwd, v.meta.id, sessionId);
      return { artifactId: v.meta.id, version: v.version, sessionId };
    },
    /** One version's files; a Tailwind CDN tag is swapped for a bundled copy so the phone shows it offline. */
    designGet: async (m) => {
      const v = readVersion(projectCwd(m), String(m.artifactId), Number(m.version));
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

  function onConnection(ws: WebSocket, ip: string) {
    let authed = false;
    let alive = true;
    ws.on('pong', () => { alive = true; });
    const pinger = setInterval(() => {
      if (!alive) return ws.terminate();
      alive = false;
      ws.ping();
    }, WS_PING_MS);
    pinger.unref();
    const helloTimer = setTimeout(() => { if (!authed) ws.close(CLOSE_UNAUTHORIZED, 'hello timeout'); }, HELLO_TIMEOUT_MS);
    helloTimer.unref();
    ws.on('message', async (data) => {
      let msg: any;
      try {
        msg = JSON.parse(String(data));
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
          guard.fail(ip);
          if (guard.alarm() && !alarmLogged) {
            alarmLogged = true;
            console.error('[rc] ALARM: many wrong pairing tokens in the last hour — someone may be guessing. Re-pair to rotate the token if this continues.');
          }
          send(ws, { replyTo: id, ok: false, error: { code: 'unauthorized', message: 'This phone is not paired with this computer.' } });
          return ws.close(CLOSE_UNAUTHORIZED, 'unauthorized');
        }
        authed = true;
        clearTimeout(helloTimer);
        const m = await machine();
        send(ws, { replyTo: id, ok: true, machine: m, sessions: sessions.list(), terminals: terms.list() });
        void ports.poll().catch(() => {});
        const last = (msg.lastSeq ?? {}) as Record<string, number>;
        for (const s of sessions.list()) {
          for (const e of sessions.log(s.id).since(Number(last[s.id] ?? 0))) {
            send(ws, { type: 'event', sessionId: s.id, seq: e.seq, event: e.event });
          }
        }
        if (ws.readyState !== WebSocket.OPEN) return; // dropped while we were answering hello: not connected
        clients.add(ws); // live events only after replay, so nothing is duplicated or reordered
        void awake.setClients(clients.size).catch(() => {});
        return;
      }
      const h = handlers[msg?.type];
      if (!h) return send(ws, { replyTo: id, ok: false, error: { code: 'bad_request', message: `unknown request ${msg?.type}` } });
      try {
        const result = (await h(msg, deps)) ?? {};
        send(ws, { replyTo: id, ok: true, ...result });
      } catch (e: any) {
        send(ws, { replyTo: id, ok: false, error: { code: codeOf(e), message: e?.message ?? String(e), ...(e?.extra ?? {}) } });
      }
    });
    const gone = () => {
      const was = clients.delete(ws);
      clearInterval(pinger); clearTimeout(helloTimer);
      if (was) void awake.setClients(clients.size).catch(() => {});
    };
    ws.on('close', gone);
    ws.on('error', gone);
  }

  const http: Server = createServer((req, res) => {
    if (req.method === 'GET' && req.url === '/healthz') return void res.writeHead(200, { 'content-type': 'text/plain' }).end('ok');
    res.writeHead(404).end();
  });
  const wss = new WebSocketServer({ noServer: true, maxPayload: WS_MAX_PAYLOAD });
  http.on('upgrade', (req, socket, head) => {
    const ip = clientIp(req);
    if (new URL(req.url ?? '/', 'http://x').pathname !== WS_PATH) return void socket.end('HTTP/1.1 404 Not Found\r\n\r\n');
    if (guard.blocked(ip)) return void socket.end('HTTP/1.1 429 Too Many Requests\r\n\r\n');
    wss.handleUpgrade(req, socket, head, (ws) => onConnection(ws, ip));
  });
  await new Promise<void>((resolve, reject) => {
    http.once('error', reject);
    http.listen(config.port, LOCALHOST, () => resolve());
  });
  const port = (http.address() as any).port;

  return {
    port,
    address: LOCALHOST,
    guard,
    broadcastMachine,
    async close() {
      sessions.off('event', onEvent);
      terms.off('data', onTermData);
      terms.off('exit', onTermExit);
      clearInterval(sweeper);
      clearInterval(statsTimer);
      for (const s of [...shares.values()]) { clearTimeout(s.timer); s.stop(); }
      ports.stop();
      ports.off('change', onPorts);
      previews.off('net', onPreviewNet);
      await previews.stopAll();
      terms.killAll();
      sessions.off('activity', onActivity);
      wss.clients.forEach((ws) => ws.terminate());
      clients.clear();
      await new Promise((r) => { http.close(() => r(null)); http.closeAllConnections(); });
    },
  };
}
