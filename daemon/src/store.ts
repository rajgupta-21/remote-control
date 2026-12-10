// Small JSON stores for new daemon data (schedules, boards, …). Each file is `{schema, data}`.
// Writes are atomic: a temp file in the same folder is written, flushed, then renamed over the old file,
// so a crash or power loss leaves either the old copy or the complete new one, never half a file.
import { closeSync, copyFileSync, existsSync, fsyncSync, mkdirSync, openSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { basename, dirname, join } from 'node:path';

import { rcHome } from './config.ts';
import { RcError } from './errors.ts';

export type StoreOptions<T> = {
  /** The schema version this code reads and writes. Bump it when the shape of `data` changes. */
  schema: number;
  /** Value used when the file does not exist yet (or was corrupt). */
  empty: () => T;
  /** Turns data saved with an older schema into the current shape. Without it, older files are refused. */
  migrate?: (old: unknown, fromSchema: number) => T;
};

/** A store file under the daemon's home folder (`~/.remote-control/<name>`). */
export function storePath(name: string): string {
  return join(rcHome(), name);
}

export function readStore<T>(file: string, opts: StoreOptions<T>): T {
  if (!existsSync(file)) return opts.empty();
  // I/O errors (EACCES, EMFILE, …) are thrown: a file we could not read is not a corrupt file.
  const text = readFileSync(file, 'utf8');
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return moveAside(file, opts);
  }
  if (!isWrapped(parsed)) return moveAside(file, opts);
  const { schema, data } = parsed;
  if (schema === opts.schema) return data as T;
  if (schema > opts.schema) {
    // Written by a newer daemon (for example before an update was rolled back). Never overwrite it.
    throw new RcError('unsupported', `${basename(file)} was saved by a newer version of rc (format ${schema}, this one reads ${opts.schema}). Update rc to use it.`);
  }
  if (!opts.migrate) throw new RcError('unsupported', `${basename(file)} uses an old format (${schema}) this version cannot read.`);
  const backup = `${file}.v${schema}.bak`;
  if (!existsSync(backup)) copyFileSync(file, backup);
  const migrated = opts.migrate(data, schema);
  writeStore(file, opts.schema, migrated);
  return migrated;
}

export function writeStore<T>(file: string, schema: number, data: T): void {
  if (data === undefined) throw new TypeError('writeStore: data is undefined');
  const text = JSON.stringify({ schema, data }, null, 2); // throws before anything touches the disk
  const dir = dirname(file);
  mkdirSync(dir, { recursive: true, mode: 0o700 });
  const tmp = join(dir, `.${basename(file)}.${process.pid}.${Date.now()}.tmp`);
  try {
    const fd = openSync(tmp, 'w', 0o600);
    try {
      writeFileSync(fd, text); // loops until every byte is written (writeSync may write only part)
      fsyncSync(fd);
    } finally {
      closeSync(fd);
    }
    renameSync(tmp, file);
  } catch (e) {
    rmSync(tmp, { force: true });
    throw e;
  }
}

function isWrapped(v: unknown): v is { schema: number; data: unknown } {
  return typeof v === 'object' && v !== null && Number.isInteger((v as { schema?: unknown }).schema) && 'data' in v;
}

/** Keeps an unreadable file next to the original (never deletes user data) and starts empty. */
function moveAside<T>(file: string, opts: StoreOptions<T>): T {
  const aside = `${file}.corrupt-${new Date().toISOString().replace(/[:.]/g, '-')}`;
  renameSync(file, aside);
  console.error(`[rc] ${basename(file)} could not be read; kept it as ${basename(aside)} and started empty`);
  return opts.empty();
}
