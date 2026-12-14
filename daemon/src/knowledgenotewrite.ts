// Written notes: everything that changes files in the vault (save, rename, delete, projects, trash).
// Every path is checked twice: the names must be plain (no `..`, no slashes, not `_rc` or a dot-folder), and the real
// path on disk (symlinks followed) must stay inside the project's own folder inside the vault.
import { createHash, randomBytes } from 'node:crypto';
import {
  copyFileSync, existsSync, lstatSync, mkdirSync, readFileSync, readdirSync, realpathSync, renameSync, rmdirSync, statSync,
  unlinkSync, utimesSync, writeFileSync,
} from 'node:fs';
import { basename, dirname, join, resolve, sep } from 'node:path';

import {
  KNOWLEDGE_EXPORT_DIR, KNOWLEDGE_PROJECT_MARKER, KNOWLEDGE_TRASH_DAYS, KNOWLEDGE_TRASH_DIR,
} from './constants/index.ts';
import { BadRequest } from './errors.ts';
import { safeName } from './knowledgevault.ts';
import { isPersonal } from './knowledgenotes.ts';

const ID_PREFIX = 'written:';
const DAY_MS = 86_400_000;

// ---- path safety ----

const within = (root: string, p: string) => p === root || p.startsWith(root + sep);
const sha256 = (text: string) => createHash('sha256').update(text).digest('hex');

/** The real path of [p] even when it does not exist yet: the nearest existing parent is resolved through symlinks, the rest is appended. A dangling symlink is refused. */
function realish(p: string): string {
  let cur = resolve(p);
  const rest: string[] = [];
  for (;;) {
    try {
      lstatSync(cur);
      let real: string;
      try { real = realpathSync(cur); } catch { throw new BadRequest('that path is a broken link'); }
      return join(real, ...rest.reverse());
    } catch (e) {
      if (e instanceof BadRequest) throw e;
      const up = dirname(cur);
      if (up === cur) return join(cur, ...rest.reverse());
      rest.push(basename(cur));
      cur = up;
    }
  }
}

/** Throws unless [abs] really lives inside `<vault>/<project>` (symlinks followed) and the project folder itself is not a link. */
function assertInside(vault: string, project: string, abs: string): void {
  const realVault = realish(vault);
  const proj = join(realVault, project);
  if (realish(join(vault, project)) !== proj) throw new BadRequest(`"${project}" is not a normal folder inside the notes folder`);
  if (!within(proj, realish(abs))) throw new BadRequest('that path is outside the project folder');
}

/** `<vault>/<project>`. The name must be a plain folder name; a folder that is a link out of the vault is refused. */
export function projectDir(vault: string, project: string): string {
  if (typeof project !== 'string' || !project || safeName(project) !== project || project.startsWith('.') || project.startsWith(KNOWLEDGE_EXPORT_DIR)) {
    throw new BadRequest(`"${String(project)}" is not a valid project name`);
  }
  const dir = join(vault, project);
  assertInside(vault, project, dir);
  return dir;
}

/** The file of a `written:<project>/<path>.md` id. Throws for anything that is not a note inside a project folder. */
export function noteFile(vault: string, id: string): string {
  if (typeof id !== 'string' || !id.startsWith(ID_PREFIX)) throw new BadRequest('not a written note id');
  const parts = id.slice(ID_PREFIX.length).split('/');
  if (parts.length < 2 || parts.some((s) => !s || s === '.' || s === '..' || s.startsWith('.') || /[\\\u0000]/.test(s))) throw new BadRequest('not a valid note id');
  if (!/\.md$/i.test(parts[parts.length - 1])) throw new BadRequest('not a valid note id');
  const dir = projectDir(vault, parts[0]); // also rejects `_rc`
  const abs = join(dir, ...parts.slice(1));
  assertInside(vault, parts[0], abs);
  return abs;
}

const projectOf = (id: string) => id.slice(ID_PREFIX.length).split('/')[0];
const relOf = (id: string) => id.slice(ID_PREFIX.length);

function cleanTitle(title: string): string {
  if (typeof title !== 'string' || !title.trim()) throw new BadRequest('the note needs a title');
  return safeName(title);
}

/** Case-insensitive: is there a file or folder in [dir] called [name] (ignoring the entry [except])? */
function nameTaken(dir: string, name: string, except?: string): boolean {
  try { return readdirSync(dir).some((f) => f.toLowerCase() === name.toLowerCase() && f !== except); } catch { return false; }
}

/** Is any note in the project (all sub-folders, any case) called [name]? [except] is a file to ignore (the note being renamed). */
function titleTaken(vault: string, project: string, name: string, except?: string): boolean {
  const files: string[] = [];
  walkNotes(projectDir(vault, project), files);
  const want = name.toLowerCase();
  return files.some((f) => f !== except && basename(f).replace(/\.md$/i, '').toLowerCase() === want);
}

/** Writes through a temp file and a rename, so a reader never sees half a note. */
function writeText(abs: string, text: string): void {
  mkdirSync(dirname(abs), { recursive: true });
  const tmp = join(dirname(abs), `.rc-tmp-${randomBytes(6).toString('hex')}`);
  try { writeFileSync(tmp, text); renameSync(tmp, abs); } catch (e) { try { unlinkSync(tmp); } catch { /* already gone */ } throw e; }
}

function stat(abs: string): { mtime: number; hash: string; text: string } {
  const text = readFileSync(abs, 'utf8');
  return { text, hash: sha256(text), mtime: Math.floor(statSync(abs).mtimeMs) };
}

// ---- projects ----

function countNotes(dir: string): number {
  let n = 0;
  let entries;
  try { entries = readdirSync(dir, { withFileTypes: true }); } catch { return 0; }
  for (const e of entries) {
    if (e.isDirectory()) { if (!e.name.startsWith('.')) n += countNotes(join(dir, e.name)); }
    else if (e.isFile() && /\.md$/i.test(e.name)) n += 1;
  }
  return n;
}

/** The vault's project folders plus [known] names (e.g. projects seen in chats), sorted by name. */
export function listProjects(vault: string, known: string[]): { name: string; personal: boolean; notes: number }[] {
  const names = new Set<string>();
  try {
    for (const e of readdirSync(vault, { withFileTypes: true })) if (e.isDirectory() && !e.name.startsWith('.') && !e.name.startsWith(KNOWLEDGE_EXPORT_DIR)) names.add(e.name);
  } catch { /* no vault yet */ }
  for (const k of known) if (typeof k === 'string' && k) names.add(basename(k));
  const out: { name: string; personal: boolean; notes: number }[] = [];
  for (const name of names) {
    let dir: string;
    try { dir = projectDir(vault, name); } catch { continue; }
    out.push({ name, personal: isPersonal(vault, name), notes: countNotes(dir) });
  }
  return out.sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0));
}

/** Makes a new personal project folder. Refuses a name that is taken, ignoring case. */
export function createProject(vault: string, name: string): string {
  const dir = projectDir(vault, name);
  if (nameTaken(vault, name)) throw new BadRequest(`A project called "${name}" already exists`);
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(dir, KNOWLEDGE_PROJECT_MARKER), '{"personal": true}\n');
  return name;
}

/** The AI may read personal projects but never change them. */
export function assertWritable(vault: string, project: string, by: 'user' | 'ai'): void {
  if (by !== 'ai') return;
  projectDir(vault, project);
  if (isPersonal(vault, project)) throw new BadRequest(`"${project}" is the user's personal notes project; you can read it but not change it.`);
}

// ---- reading ----

export function readNote(vault: string, id: string): { id: string; title: string; project: string; body: string; mtime: number; hash: string; personal: boolean } {
  const abs = noteFile(vault, id);
  let s;
  try { if (!lstatSync(abs).isFile() && !statSync(abs).isFile()) throw new Error('not a file'); s = stat(abs); } catch { throw new BadRequest('That note no longer exists'); }
  const project = projectOf(id);
  return { id, title: basename(abs).replace(/\.md$/i, ''), project, body: s.text, mtime: s.mtime, hash: s.hash, personal: isPersonal(vault, project) };
}

// ---- trash ----

const stamp = (d: Date) => d.toISOString().slice(0, 19).replace(/[-:]/g, '').replace('T', '-'); // yyyyMMdd-HHmmss, UTC

/** Where a trashed note goes: `<vault>/.rc-trash/<project>/<title> <yyyyMMdd-HHmmss>.md` (a ` (2)` is added when that name exists). */
export function trashPath(vault: string, project: string, title: string, now: Date): string {
  projectDir(vault, project);
  const root = join(vault, KNOWLEDGE_TRASH_DIR);
  const dir = join(root, project);
  if (!within(realish(vault), realish(root)) || !within(realish(root), realish(dir))) throw new BadRequest('the trash folder is outside the notes folder');
  const base = `${safeName(title)} ${stamp(now)}`;
  for (let k = 1; ; k++) {
    const p = join(dir, `${base}${k === 1 ? '' : ` (${k})`}.md`);
    if (!existsSync(p)) return p;
  }
}

function moveToTrash(vault: string, project: string, abs: string, now: Date, copy: boolean): void {
  const dest = trashPath(vault, project, basename(abs).replace(/\.md$/i, ''), now);
  mkdirSync(dirname(dest), { recursive: true });
  if (copy) copyFileSync(abs, dest);
  else {
    try { renameSync(abs, dest); } catch { copyFileSync(abs, dest); unlinkSync(abs); }
  }
  utimesSync(dest, now, now); // the 30 days count from now, not from when the note was last edited
}

/** Removes trashed files older than 30 days and the folders that become empty. Returns how many files were removed. */
export function pruneTrash(vault: string, now: Date): number {
  const root = join(vault, KNOWLEDGE_TRASH_DIR);
  try {
    if (lstatSync(root).isSymbolicLink() || !within(realish(vault), realish(root))) return 0;
  } catch { return 0; }
  const cutoff = now.getTime() - KNOWLEDGE_TRASH_DAYS * DAY_MS;
  const sweep = (dir: string): number => {
    let removed = 0;
    let entries;
    try { entries = readdirSync(dir, { withFileTypes: true }); } catch { return 0; }
    for (const e of entries) {
      const p = join(dir, e.name);
      if (e.isDirectory()) {
        removed += sweep(p);
        try { rmdirSync(p); } catch { /* not empty */ }
      } else if (e.isFile()) {
        try { if (lstatSync(p).mtimeMs < cutoff) { unlinkSync(p); removed += 1; } } catch { /* gone */ }
      }
    }
    return removed;
  };
  return sweep(root);
}

// ---- saving ----

const FRONT = /^---[ \t]*\r?\n[\s\S]*?\r?\n---[ \t]*(?:\r?\n|$)/;

/** Sets `key: value` inside a front matter block (kept as found otherwise). */
function setFront(fm: string, key: string, value: string): string {
  const re = new RegExp(`^${key}:.*$`, 'm');
  if (re.test(fm)) return fm.replace(re, `${key}: ${value}`);
  const nl = fm.includes('\r\n') ? '\r\n' : '\n';
  const at = fm.search(/\r?\n---[ \t]*(?:\r?\n|$)$/);
  return `${fm.slice(0, at)}${nl}${key}: ${value}${fm.slice(at)}`;
}

function stampUpdated(text: string, isNew: boolean, now: Date): string {
  const iso = now.toISOString();
  const fm = FRONT.exec(text)?.[0];
  if (fm) {
    let next = setFront(fm, 'updated', iso);
    if (isNew && !/^created:/m.test(next)) next = setFront(next, 'created', iso);
    return next + text.slice(fm.length);
  }
  return isNew ? `---\ncreated: ${iso}\nupdated: ${iso}\n---\n${text}` : text;
}

export function saveNote(
  vault: string,
  o: { project: string; title: string; body: string; id?: string; baseMtime?: number; baseHash?: string },
  now: Date,
): { id: string; mtime: number; hash: string; conflict: boolean } {
  if (typeof o.body !== 'string') throw new BadRequest('the note body must be text');
  let abs: string;
  let id: string;
  if (o.id) {
    // an existing note stays where its id points; a different title is ignored (renaming is its own action)
    id = o.id;
    abs = noteFile(vault, id);
  } else {
    const name = cleanTitle(o.title);
    const dir = projectDir(vault, o.project);
    if (titleTaken(vault, o.project, name) || nameTaken(dir, `${name}.md`)) throw new BadRequest(`A note called "${name}" already exists`);
    abs = join(dir, `${name}.md`);
    assertInside(vault, o.project, abs);
    id = `${ID_PREFIX}${o.project}/${name}.md`;
  }
  let existing: { mtime: number; hash: string } | null = null;
  try { if (statSync(abs).isFile()) existing = stat(abs); } catch { /* new, or deleted meanwhile */ }
  if (o.id && !existing) throw new BadRequest('That note no longer exists. It may have been renamed or deleted on the computer.');
  let conflict = false;
  if (o.id && existing) {
    if (o.baseHash !== undefined) conflict = existing.hash !== o.baseHash;
    else if (o.baseMtime !== undefined) conflict = existing.mtime !== o.baseMtime;
    if (conflict) moveToTrash(vault, projectOf(id), abs, now, true);
  }
  const text = stampUpdated(o.body, !existing, now);
  writeText(abs, text);
  return { id, mtime: Math.floor(statSync(abs).mtimeMs), hash: sha256(text), conflict };
}

// ---- rename and delete ----

const WIKI = /(!?)\[\[([^\[\]|\n]*)(\|[^\[\]\n]*)?\]\]/g;

/** Rewrites `[[Old]]`, `[[Old#h]]`, `[[Old|alias]]` (any case) to point at [to]. Returns the new text and how many links changed. */
function relink(text: string, from: string, to: string): { text: string; count: number } {
  let count = 0;
  const out = text.replace(WIKI, (m, embed: string, raw: string, alias: string | undefined) => {
    const at = raw.search(/[#^]/);
    const head = at < 0 ? raw : raw.slice(0, at);
    const tail = at < 0 ? '' : raw.slice(at);
    const hasMd = /\.md\s*$/i.test(head);
    if (embed && !hasMd) return m;
    if (head.trim().replace(/\.md$/i, '').trim().toLowerCase() !== from.toLowerCase()) return m;
    count += 1;
    return `${embed}[[${to}${hasMd ? '.md' : ''}${tail}${alias ?? ''}]]`;
  });
  return { text: out, count };
}

function walkNotes(dir: string, out: string[]): void {
  let entries;
  try { entries = readdirSync(dir, { withFileTypes: true }); } catch { return; }
  for (const e of entries) {
    if (e.isDirectory()) { if (!e.name.startsWith('.')) walkNotes(join(dir, e.name), out); }
    else if (e.isFile() && /\.md$/i.test(e.name)) out.push(join(dir, e.name));
  }
}

export function renameNote(vault: string, id: string, title: string): { id: string; relinked: number } {
  const abs = noteFile(vault, id);
  const name = cleanTitle(title);
  const project = projectOf(id);
  const oldName = basename(abs).replace(/\.md$/i, '');
  try { if (!statSync(abs).isFile()) throw new Error('x'); } catch { throw new BadRequest('That note no longer exists'); }
  if (oldName === name) return { id, relinked: 0 };
  const dir = dirname(abs);
  if (titleTaken(vault, project, name, abs) || nameTaken(dir, `${name}.md`, basename(abs))) throw new BadRequest(`A note called "${name}" already exists`);
  const dest = join(dir, `${name}.md`);
  assertInside(vault, project, dest);
  renameSync(abs, dest);
  const newId = `${ID_PREFIX}${relOf(id).slice(0, relOf(id).length - basename(abs).length)}${name}.md`;
  let relinked = 0;
  const files: string[] = [];
  walkNotes(projectDir(vault, project), files);
  for (const f of files) {
    try {
      const text = readFileSync(f, 'utf8');
      const r = relink(text, oldName, name);
      if (r.count) { writeText(f, r.text); relinked += r.count; }
    } catch { /* unreadable file: leave it */ }
  }
  return { id: newId, relinked };
}

export function deleteNote(vault: string, id: string, now: Date): void {
  const abs = noteFile(vault, id);
  try { if (!statSync(abs).isFile()) throw new Error('x'); } catch { throw new BadRequest('That note no longer exists'); }
  moveToTrash(vault, projectOf(id), abs, now, false);
}
