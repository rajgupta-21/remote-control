import type { ServerResponse } from 'node:http';
import { lstatSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

const TYPES: Record<string, string> = {
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8',
  '.woff2': 'font/woff2', '.svg': 'image/svg+xml',
};

/**
 * The portal's static files. The URL is never turned into a file path: at start we list the folder (depth 1, regular
 * files, no symlinks) and map URL paths to those names. index.html is "/", every other file is "/assets/<name>".
 */
export function buildStaticMap(dir: string): Map<string, string> {
  const map = new Map<string, string>();
  let names: string[] = [];
  try { names = readdirSync(dir); } catch { return map; }
  for (const name of names) {
    const ext = name.slice(name.lastIndexOf('.'));
    if (!(ext in TYPES) || name.startsWith('.') || /[\\/]/.test(name)) continue;
    try { if (!lstatSync(join(dir, name)).isFile()) continue; } catch { continue; }
    map.set(name === 'index.html' ? '/' : `/assets/${name}`, name);
  }
  return map;
}

/** Serves [path] if it is in the map. Returns false if not (the caller answers 404). Files are read on every request so an update is picked up. */
export function serveStatic(dir: string, map: Map<string, string>, path: string, method: string, res: ServerResponse, headers: Record<string, string>): boolean {
  const name = map.get(path);
  if (!name) return false;
  const full = join(dir, name);
  let body: Buffer;
  try {
    if (!lstatSync(full).isFile()) return false;
    body = readFileSync(full);
  } catch {
    return false;
  }
  res.writeHead(200, { ...headers, 'content-type': TYPES[name.slice(name.lastIndexOf('.'))]!, 'content-length': body.length });
  res.end(method === 'HEAD' ? undefined : body);
  return true;
}
