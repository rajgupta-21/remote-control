import { existsSync, openSync, readSync, closeSync, readdirSync, realpathSync, statSync } from 'node:fs';
import { dirname, isAbsolute, join, relative, resolve, sep } from 'node:path';
import { BadRequest } from './errors.ts';

export const READ_CAP = 256 * 1024;
const HIDDEN = new Set(['.git', 'node_modules', '.DS_Store']);

/** Resolves `rel` under `root`, refusing anything (incl. via symlinks) that lands outside it. */
export function safeResolve(root: string, rel: string): string {
  if (isAbsolute(rel)) throw new BadRequest('path must be relative to the project');
  const rootReal = realpathSync(root);
  const target = resolve(rootReal, rel || '.');
  let probe = target;
  while (!existsSync(probe)) probe = dirname(probe);
  const real = join(realpathSync(probe), relative(probe, target));
  if (real !== rootReal && !real.startsWith(rootReal + sep)) throw new BadRequest('path is outside the project');
  return real;
}

export type Entry = { name: string; path: string; dir: boolean; size?: number };

export function listFiles(root: string, rel: string): Entry[] {
  const abs = safeResolve(root, rel);
  const rootReal = realpathSync(root);
  const out: Entry[] = [];
  for (const d of readdirSync(abs, { withFileTypes: true })) {
    if (HIDDEN.has(d.name)) continue;
    const p = join(abs, d.name);
    const path = relative(rootReal, p).split(sep).join('/');
    let dir = d.isDirectory();
    let size: number | undefined;
    try {
      const st = statSync(p);
      dir = st.isDirectory();
      if (!dir) size = st.size;
    } catch {
      continue; // broken symlink
    }
    out.push(dir ? { name: d.name, path, dir } : { name: d.name, path, dir, size });
  }
  return out.sort((a, b) => Number(b.dir) - Number(a.dir) || a.name.localeCompare(b.name));
}

export function readText(root: string, rel: string): { text: string; truncated: boolean; binary?: boolean } {
  const abs = safeResolve(root, rel);
  const size = statSync(abs).size;
  const buf = Buffer.alloc(Math.min(size, READ_CAP));
  const fd = openSync(abs, 'r');
  try {
    readSync(fd, buf, 0, buf.length, 0);
  } finally {
    closeSync(fd);
  }
  if (buf.subarray(0, 8192).includes(0)) return { text: '', truncated: false, binary: true };
  return { text: buf.toString('utf8'), truncated: size > READ_CAP };
}

/** Folder browser for "New session": visible subfolders of an absolute path. */
export function listDirs(abs: string): { name: string; path: string }[] {
  if (!isAbsolute(abs)) throw new BadRequest('path must be absolute');
  return readdirSync(abs, { withFileTypes: true })
    .filter((d) => !d.name.startsWith('.') && d.name !== 'node_modules')
    .filter((d) => {
      try {
        return statSync(join(abs, d.name)).isDirectory();
      } catch {
        return false;
      }
    })
    .map((d) => ({ name: d.name, path: join(abs, d.name) }))
    .sort((a, b) => a.name.localeCompare(b.name));
}
