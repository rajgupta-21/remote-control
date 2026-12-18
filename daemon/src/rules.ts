// Rules both CLIs follow, edited from the phone (feature `rules`, Library → Rules).
//
// Claude Code reads CLAUDE.md (~/.claude/CLAUDE.md for every project, <project>/CLAUDE.md for one); kiro-cli reads its
// steering folders. CLAUDE.md is the one source of truth: every save also writes a copy into kiro's steering folder
// (`rc-rules.md`, `inclusion: always`), so both tools follow the same rules — including the global ones, which rc's
// project memory (memory.ts) never passes across.
//
// This module writes into the CLIs' own files, but only when the person taps Save / Add / Delete on the phone; nothing
// here runs on its own. Paths are always built from `home` and the project folder, never taken from a request.
import { chmodSync, existsSync, mkdirSync, readdirSync, readFileSync, realpathSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { basename, dirname, isAbsolute, join } from 'node:path';
import { BadRequest, ConflictError, NotFound } from './errors.ts';
import { claudeSlug } from './memory.ts';

export type RuleScope = 'global' | 'project';
export type RuleFile = { path: string; exists: boolean; sections: string[]; mtime?: number };
export type RememberedItem = { file: string; name: string; description: string; type: string };
export type RulesList = { global: RuleFile; project: RuleFile; memories: RememberedItem[] };

/** kiro's copy of the rules, in its steering folder. */
export const KIRO_MIRROR = 'rc-rules.md';
/** Where rules added from the phone go, at the end of CLAUDE.md. */
export const PHONE_HEADING = '## Rules added from the phone';
const TEXT_MAX = 64 * 1024;
const MEMORY_FILE = /^[A-Za-z0-9._-]+\.md$/;
const MEMORIES_MAX = 100;
const FRONT = /^---[ \t]*\r?\n([\s\S]*?)\r?\n---[ \t]*(?:\r?\n|$)/;

/** The project folder from a request: absolute and existing, or a BadRequest. */
function projectDir(cwd: string): string {
  if (typeof cwd !== 'string' || !cwd || !isAbsolute(cwd)) throw new BadRequest('project must be an absolute folder path');
  try { if (statSync(cwd).isDirectory()) return cwd; } catch { /* below */ }
  throw new BadRequest("that project folder doesn't exist on this computer");
}

function scopeOf(s: unknown): RuleScope {
  if (s === 'global' || s === 'project') return s;
  throw new BadRequest('scope must be "global" or "project"');
}

/** CLAUDE.md for the scope. */
function rulesPath(scope: RuleScope, cwd: string, home: string): string {
  return scope === 'global' ? join(home, '.claude', 'CLAUDE.md') : join(projectDir(cwd), 'CLAUDE.md');
}
/** kiro's mirror for the scope. */
function mirrorPath(scope: RuleScope, cwd: string, home: string): string {
  return join(scope === 'global' ? home : projectDir(cwd), '.kiro', 'steering', KIRO_MIRROR);
}
const memoryDir = (cwd: string, home: string) => join(home, '.claude', 'projects', claudeSlug(projectDir(cwd)), 'memory');

/** A file's version as the phone sees it: whole milliseconds (ext4 & co. report fractions, which a Long can't hold). */
const version = (mtimeMs: number) => Math.floor(mtimeMs);

/**
 * Writes through a temp file next to the real file, then renames: a crash never leaves half a file, and /tmp is never
 * used. A symlinked file (CLAUDE.md -> AGENTS.md, a dotfiles repo) is written through the link, keeping its permissions.
 */
function writeAtomic(p: string, text: string): void {
  let target = p;
  let mode: number | undefined;
  try { target = realpathSync(p); mode = statSync(target).mode & 0o777; } catch { /* new file */ }
  mkdirSync(dirname(target), { recursive: true });
  const tmp = join(dirname(target), `.${basename(target)}.rc-${process.pid}-${Date.now()}.tmp`);
  try {
    writeFileSync(tmp, text);
    if (mode !== undefined) chmodSync(tmp, mode);
    renameSync(tmp, target);
  } finally { rmSync(tmp, { force: true }); }
}

/** The `#` / `##` headings of a markdown file, in order. */
function headings(text: string): string[] {
  return text.split(/\r?\n/).map((l) => /^#{1,2}\s+(.+?)\s*#*\s*$/.exec(l)?.[1]).filter((h): h is string => !!h);
}

function fileInfo(p: string): RuleFile {
  try {
    const st = statSync(p);
    return { path: p, exists: true, sections: headings(readFileSync(p, 'utf8')), mtime: version(st.mtimeMs) };
  } catch { return { path: p, exists: false, sections: [] }; }
}

/** Front-matter value of [key], flat (`type: x`) or nested one level (`metadata:\n  type: x`). */
function front(raw: string, key: string): string {
  const m = FRONT.exec(raw);
  const v = m && new RegExp(`^\\s*${key}:\\s*(.*)$`, 'm').exec(m[1]!);
  return (v?.[1] ?? '').replace(/^["']|["']$/g, '').trim();
}
const body = (raw: string) => { const m = FRONT.exec(raw); return (m ? raw.slice(m[0].length) : raw).trim(); };

export function rulesList(cwd: string, home: string = homedir()): RulesList {
  const dir = memoryDir(cwd, home);
  let names: string[] = [];
  try { names = readdirSync(dir).filter((n) => MEMORY_FILE.test(n) && n !== 'MEMORY.md').sort().slice(0, MEMORIES_MAX); } catch { /* no memories */ }
  const memories = names.map((file) => {
    let raw = '';
    try { raw = readFileSync(join(dir, file), 'utf8'); } catch { /* unreadable: list it by name */ }
    return { file, name: front(raw, 'name') || basename(file, '.md'), description: front(raw, 'description'), type: front(raw, 'type') };
  });
  return { global: fileInfo(rulesPath('global', cwd, home)), project: fileInfo(rulesPath('project', cwd, home)), memories };
}

export function readRules(scope: RuleScope, cwd: string, home: string = homedir()): { path: string; text: string; mtime?: number } {
  const p = rulesPath(scopeOf(scope), cwd, home);
  try { return { path: p, text: readFileSync(p, 'utf8'), mtime: version(statSync(p).mtimeMs) }; } catch { return { path: p, text: '' }; }
}

/** kiro's copy: always loaded, marked as written by rc. */
function mirrorText(text: string): string {
  return `---\ninclusion: always\n---\n<!-- Written by rc from CLAUDE.md. Edit it in rc or in CLAUDE.md. -->\n\n${text}`;
}

/**
 * Saves the whole file and its kiro copy. [baseMtime] is the version the phone started from; none means it saw no file.
 * If the file changed since (or appeared meanwhile), nothing is written and a ConflictError says so. The kiro copy is
 * best effort: when it can't be written, CLAUDE.md is still saved and [warning] says why.
 */
export function writeRules(scope: RuleScope, cwd: string, text: string, baseMtime: number | undefined, home: string = homedir()): { mtime: number; warning?: string } {
  const s = scopeOf(scope);
  if (typeof text !== 'string') throw new BadRequest('text must be a string');
  if (Buffer.byteLength(text) > TEXT_MAX) throw new BadRequest('rules are limited to 64 KB');
  const p = rulesPath(s, cwd, home);
  const now = fileInfo(p);
  if (now.exists && now.mtime !== baseMtime)
    throw new ConflictError('the rules changed on your computer — reload to see the new version');
  writeAtomic(p, text);
  let warning: string | undefined;
  try { writeAtomic(mirrorPath(s, cwd, home), mirrorText(text)); }
  catch (e) { warning = `saved, but kiro's copy couldn't be written: ${(e as Error).message}`; }
  return { mtime: version(statSync(p).mtimeMs), ...(warning ? { warning } : {}) };
}

/** Does [text] name something in the project (a file or folder at its top, or the project folder itself)? */
function aboutProject(text: string, cwd: string): boolean {
  const lower = text.toLowerCase();
  const esc = (x: string) => x.toLowerCase().replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  if (new RegExp(`(^|[^a-z0-9])${esc(basename(cwd))}([^a-z0-9]|$)`).test(lower)) return true;
  let top: string[] = [];
  try { top = readdirSync(cwd).filter((n) => !n.startsWith('.') && n.length > 2); } catch { /* none */ }
  return top.some((n) => new RegExp(`(^|[\\s\`'"(])${n.toLowerCase().replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}(/|\\b)`).test(lower));
}

/**
 * One rule from the phone, appended as `- text` under [PHONE_HEADING] (made once). It goes to the project's rules when
 * it names something in the project, otherwise to the rules for every project. No model call: quick and predictable.
 */
export function addRule(cwd: string, text: string, home: string = homedir()): { scope: RuleScope; path: string } {
  const rule = typeof text === 'string' ? text.trim().replace(/\s*\n\s*/g, ' ') : '';
  if (!rule) throw new BadRequest('write the rule first');
  if (rule.length > 2_000) throw new BadRequest('keep one rule under 2,000 characters');
  const scope: RuleScope = aboutProject(rule, projectDir(cwd)) ? 'project' : 'global';
  const cur = readRules(scope, cwd, home);
  let next: string;
  if (cur.text.includes(PHONE_HEADING)) {
    // insert at the end of the phone section (before the next heading, if any)
    const at = cur.text.indexOf(PHONE_HEADING) + PHONE_HEADING.length;
    const rest = cur.text.slice(at);
    const nextHeading = rest.search(/\n#{1,6}\s/);
    const end = nextHeading < 0 ? cur.text.length : at + nextHeading;
    next = `${cur.text.slice(0, end).replace(/\s*$/, '')}\n- ${rule}\n${cur.text.slice(end).replace(/^\n+/, '\n')}`.replace(/\n{3,}$/, '\n');
  } else {
    next = `${cur.text.replace(/\s*$/, '')}${cur.text.trim() ? '\n\n' : ''}${PHONE_HEADING}\n- ${rule}\n`;
  }
  writeRules(scope, cwd, next, cur.mtime, home);
  return { scope, path: cur.path };
}

function memoryFile(cwd: string, file: string, home: string): string {
  if (typeof file !== 'string' || !MEMORY_FILE.test(file) || file === 'MEMORY.md') throw new BadRequest('not a memory file name');
  return join(memoryDir(cwd, home), file);
}

export function readMemory(cwd: string, file: string, home: string = homedir()): { name: string; type: string; text: string } {
  const p = memoryFile(cwd, file, home);
  let raw: string;
  try { raw = readFileSync(p, 'utf8'); } catch { throw new NotFound('that memory is gone'); }
  return { name: front(raw, 'name') || basename(file, '.md'), type: front(raw, 'type'), text: body(raw) };
}

/** Removes a memory and its line in the MEMORY.md index (the lines that link to it); the rest of the index is kept. */
export function deleteMemory(cwd: string, file: string, home: string = homedir()): void {
  const p = memoryFile(cwd, file, home);
  if (!existsSync(p)) throw new NotFound('that memory is gone');
  rmSync(p);
  const index = join(dirname(p), 'MEMORY.md');
  try {
    const lines = readFileSync(index, 'utf8').split('\n');
    const kept = lines.filter((l) => !l.includes(`](${file})`));
    if (kept.length !== lines.length) writeAtomic(index, kept.join('\n'));
  } catch { /* no index */ }
}
