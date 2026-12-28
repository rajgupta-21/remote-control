import { createServer, type Server } from 'node:http';
import { join } from 'node:path';

import { ADMIN_PORT, ADMIN_REQUEST_TIMEOUT_MS, ADMIN_SECURITY_HEADERS, ADMIN_SESSION_HEADER, ADMIN_WEB_DIRNAME, LOCALHOST } from '../constants/index.ts';
import { DAEMON_DIR } from '../version.ts';
import { createApi, sendJson } from './api.ts';
import { checkLocal } from './guard.ts';
import { AdminSessions } from './session.ts';
import { buildSnapshot } from './snapshot.ts';
import { buildStaticMap, serveStatic } from './static.ts';
import { Streams } from './events.ts';
import type { AdminDeps } from './types.ts';

export type RunningAdmin = { port: number; sessions: AdminSessions; close(): Promise<void> };

/** Same answer for "not allowed", "not found" and "wrong place": an outsider learns nothing about the portal. */
function notFound(res: import('node:http').ServerResponse): void {
  res.writeHead(404, { ...ADMIN_SECURITY_HEADERS, 'content-length': '0' }).end();
}

/**
 * The admin portal: its own HTTP server on 127.0.0.1, a port that cloudflared and the preview proxy are never given.
 * Layers: request guard → login (one-time code from `rc admin`) → write protection → hardened headers.
 */
export async function createAdmin(d: AdminDeps): Promise<RunningAdmin> {
  const webDir = d.webDir ?? join(DAEMON_DIR, 'web', ADMIN_WEB_DIRNAME);
  const sessions = new AdminSessions({ home: d.home, now: d.now });
  let port = 0;
  const streams = new Streams({
    snapshot: () => buildSnapshot(d, sessions.idleLeftS()),
    peek: (s) => sessions.peek(s),
    bus: d.bus,
    pollMs: d.streamPollMs,
    heartbeatMs: d.streamHeartbeatMs,
  });
  const api = createApi(d, sessions, () => streams.closeAll(), () => port);

  const server: Server = createServer((req, res) => {
    void (async () => {
      const g = checkLocal(req, port);
      if (!g.ok) return notFound(res);
      const method = req.method ?? 'GET';
      try {
        if (g.path === '/events') {
          if (method !== 'GET') return sendJson(res, 405, { error: 'method_not_allowed' }, { allow: 'GET' });
          const secret = req.headers[ADMIN_SESSION_HEADER];
          if (!sessions.verify(secret)) return sendJson(res, 401, { error: 'session_expired' });
          streams.open(req, res, String(secret));
          return;
        }
        if (g.path.startsWith('/api/')) {
          if (!(await api(req, res, g.path))) notFound(res);
          return;
        }
        if (method !== 'GET' && method !== 'HEAD') return sendJson(res, 405, { error: 'method_not_allowed' }, { allow: 'GET, HEAD' });
        if (!serveStatic(webDir, buildStaticMap(webDir), g.path, method, res, ADMIN_SECURITY_HEADERS)) notFound(res);
      } catch {
        if (!res.headersSent) sendJson(res, 500, { error: 'internal' });
        else res.destroy();
      }
    })();
  });
  server.requestTimeout = ADMIN_REQUEST_TIMEOUT_MS;
  server.headersTimeout = ADMIN_REQUEST_TIMEOUT_MS;
  server.on('upgrade', (_req, socket) => socket.end('HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n'));
  server.on('clientError', (_e, socket) => { if (socket.writable) socket.end('HTTP/1.1 400 Bad Request\r\n\r\n'); });

  await new Promise<void>((resolve, reject) => {
    server.once('error', reject);
    server.listen(d.port ?? ADMIN_PORT, LOCALHOST, () => resolve());
  });
  port = (server.address() as { port: number }).port;

  return {
    port,
    sessions,
    async close() {
      streams.closeAll();
      sessions.end();
      await new Promise((r) => { server.close(() => r(null)); server.closeAllConnections(); });
    },
  };
}
