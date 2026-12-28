import { ADMIN_DENY_HEADERS } from '../constants/index.ts';
import { requestPath } from '../requestpath.ts';

/** The parts of a Node request the guard looks at (so tests can pass a plain object). */
export type GuardReq = { url?: string; socket: { remoteAddress?: string | undefined }; rawHeaders: string[] };

export type GuardResult = { ok: true; path: string } | { ok: false };

const LOOPBACK = new Set(['127.0.0.1', '::ffff:127.0.0.1']);
const DENY = new Set(ADMIN_DENY_HEADERS);

/** Values of header [name] in the raw header list, in the order sent. Scans rawHeaders, because Node merges or drops repeated headers in `req.headers`. */
export function rawHeaderValues(rawHeaders: string[], name: string): string[] {
  const out: string[] = [];
  for (let i = 0; i + 1 < rawHeaders.length; i += 2) if (rawHeaders[i]!.toLowerCase() === name) out.push(rawHeaders[i + 1]!);
  return out;
}

/**
 * Layer 2 of the portal's defence: is this request from a browser on this very computer?
 * - the source address is loopback (exact match, never a prefix test);
 * - there is exactly one Host header and it names this listener ("localhost:<port>" or "127.0.0.1:<port>");
 * - no header that only a proxy adds is present (tested by presence, not by value: an empty `CF-Connecting-IP:` still counts);
 * - the request line is an ordinary path (see requestPath).
 * [port] is the port the listener really has (server.address().port), not the configured one.
 * A failure is always the same plain answer, so nothing tells an outsider that the portal exists.
 */
export function checkLocal(req: GuardReq, port: number): GuardResult {
  const src = req.socket?.remoteAddress;
  if (typeof src !== 'string' || !LOOPBACK.has(src)) return { ok: false };
  const hosts = rawHeaderValues(req.rawHeaders, 'host');
  if (hosts.length !== 1) return { ok: false };
  const host = hosts[0]!.trim().toLowerCase();
  if (host !== `localhost:${port}` && host !== `127.0.0.1:${port}`) return { ok: false };
  for (let i = 0; i < req.rawHeaders.length; i += 2) if (DENY.has(req.rawHeaders[i]!.toLowerCase())) return { ok: false };
  const path = requestPath(req);
  return path === null ? { ok: false } : { ok: true, path };
}

/** The exact browser origins that may write: scheme, host and the real port all match. */
export function originOk(origin: string | undefined, port: number): boolean {
  return origin === `http://localhost:${port}` || origin === `http://127.0.0.1:${port}`;
}
