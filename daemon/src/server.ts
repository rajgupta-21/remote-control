import { createServer, type Server } from 'node:http';
import { timingSafeEqual } from 'node:crypto';
import { statSync } from 'node:fs';
import { basename } from 'node:path';
import { homedir } from 'node:os';
import { WebSocketServer, WebSocket } from 'ws';
import { saveConfig } from './config.ts';
import type { SessionManager } from './sessions.ts';
import type { Awake } from './awake.ts';
import * as git from './git.ts';
import { BadRequest, RcError } from './errors.ts';
import { listDirs, listFiles, readText, safeResolve } from './files.ts';
import { usageDays } from './usage.ts';
import { parseAttachments, validateAttachments } from './attachments.ts';
import { grep, searchFiles } from './search.ts';
import * as repo from './gitrepo.ts';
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
export type ServerDeps = { config: Config; sessions: SessionManager; awake: Awake; adapters: CliAdapter[]; os: OsKind; tunnel: () => TunnelStatus };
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

  async function machine(): Promise<Machine> {
    if (!cliCache || Date.now() - cliCache.at > CLI_DETECT_CACHE_MS) {
      cliCache = { at: Date.now(), list: await Promise.all(adapters.map((a) => a.detect())) };
    }
    const alarm = guard.alarm();
    return { id: config.machineId, name: config.name, os: deps.os, clis: cliCache.list, awake: awake.status(), tunnel: deps.tunnel(), ...(alarm ? { alarm } : {}) };
  }

  const send = (ws: WebSocket, obj: object) => {
    if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(obj));
  };
  const broadcast = (obj: object) => clients.forEach((ws) => send(ws, obj));

  const onEvent = (sessionId: string, seq: number, event: object) => broadcast({ type: 'event', sessionId, seq, event });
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
      const session = await sessions.create({ cwd, cli: String(m.cli ?? 'kiro'), model: m.model, agent: m.agent, askBefore, prompt: m.prompt, attachments: atts });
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
    endSession: async (m) => sessions.end(sess(m).id),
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
        send(ws, { replyTo: id, ok: true, machine: m, sessions: sessions.list() });
        const last = (msg.lastSeq ?? {}) as Record<string, number>;
        for (const s of sessions.list()) {
          for (const e of sessions.log(s.id).since(Number(last[s.id] ?? 0))) {
            send(ws, { type: 'event', sessionId: s.id, seq: e.seq, event: e.event });
          }
        }
        clients.add(ws); // live events only after replay, so nothing is duplicated or reordered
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
    const gone = () => { clients.delete(ws); clearInterval(pinger); clearTimeout(helloTimer); };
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
      sessions.off('activity', onActivity);
      wss.clients.forEach((ws) => ws.terminate());
      clients.clear();
      await new Promise((r) => { http.close(() => r(null)); http.closeAllConnections(); });
    },
  };
}
