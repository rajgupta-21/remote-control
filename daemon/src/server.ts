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
import type { CliAdapter, CliInfo, Config, Machine } from './types/index.ts';
import {
  CLI_DETECT_CACHE_MS,
  HELLO_TIMEOUT_MS,
  PROTOCOL_VERSION,
  CLOSE_BAD_JSON,
  CLOSE_UNAUTHORIZED,
  MAX_RECENT_PROJECTS,
  USAGE_DEFAULT_DAYS,
  USAGE_MAX_DAYS,
  WS_MAX_PAYLOAD,
  WS_PATH,
} from './constants/index.ts';

export { RcError };
export type ServerDeps = { config: Config; sessions: SessionManager; awake: Awake; adapters: CliAdapter[]; hosts: string[] };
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

export async function startServer(deps: ServerDeps): Promise<{ port: number; close(): Promise<void> }> {
  const { config, sessions, awake, adapters } = deps;
  const clients = new Set<WebSocket>();
  let cliCache: { at: number; list: CliInfo[] } | null = null;

  async function machine(): Promise<Machine> {
    if (!cliCache || Date.now() - cliCache.at > CLI_DETECT_CACHE_MS) {
      cliCache = { at: Date.now(), list: await Promise.all(adapters.map((a) => a.detect())) };
    }
    return { id: config.machineId, name: config.name, clis: cliCache.list, awake: awake.status() };
  }

  const send = (ws: WebSocket, obj: object) => {
    if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(obj));
  };
  const broadcast = (obj: object) => clients.forEach((ws) => send(ws, obj));

  const onEvent = (sessionId: string, seq: number, event: object) => broadcast({ type: 'event', sessionId, seq, event });
  const onActivity = async (active: boolean) => {
    await awake.set(active).catch(() => {});
    broadcast({ type: 'event', sessionId: null, seq: 0, event: { kind: 'machine', machine: await machine() } });
  };
  sessions.on('event', onEvent);
  sessions.on('activity', onActivity);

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
      const session = await sessions.create({ cwd, cli: String(m.cli ?? 'kiro'), model: m.model, agent: m.agent, askBefore, prompt: m.prompt });
      config.recentProjects = [cwd, ...config.recentProjects.filter((p) => p !== cwd)].slice(0, MAX_RECENT_PROJECTS);
      saveConfig(config);
      return { session };
    },
    resume: async (m) => ({ session: await sessions.resume(String(m.savedSessionId)) }),
    prompt: async (m) => {
      const s = sess(m);
      if (s.state === 'ended') throw new RcError('conflict', 'session ended');
      if (s.state === 'working' || s.state === 'needs_you') throw new RcError('conflict', 'kiro is still working on the last message');
      sessions.prompt(s.id, String(m.text ?? '')).catch(() => {});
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

  function onConnection(ws: WebSocket) {
    let authed = false;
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
    ws.on('close', () => clients.delete(ws));
    ws.on('error', () => clients.delete(ws));
  }

  const servers: Server[] = [];
  const socketServers: WebSocketServer[] = [];
  let port = config.port;
  for (const host of deps.hosts) {
    const http = createServer((_req, res) => {
      res.writeHead(404).end();
    });
    const wss = new WebSocketServer({ server: http, path: WS_PATH, maxPayload: WS_MAX_PAYLOAD });
    wss.on('connection', onConnection);
    socketServers.push(wss);
    await new Promise<void>((resolve, reject) => {
      http.once('error', reject);
      http.listen(port, host, () => resolve());
    });
    port = (http.address() as any).port;
    servers.push(http);
  }

  return {
    port,
    async close() {
      sessions.off('event', onEvent);
      sessions.off('activity', onActivity);
      socketServers.forEach((w) => w.clients.forEach((ws) => ws.terminate()));
      clients.clear();
      await Promise.all(
        servers.map((s) => new Promise((r) => { s.close(() => r(null)); s.closeAllConnections(); })),
      );
    },
  };
}
