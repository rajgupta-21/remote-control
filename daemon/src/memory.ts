// Project memory for every new session, whichever CLI runs it: rc's written notes and decisions for the project,
// plus what the OTHER CLI remembers about it (each CLI already loads its own files, so those are never repeated).
// Read-only. (The one place rc writes a CLI's own files is rules.ts, and only on a tap in the phone's Library → Rules.)
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { basename, join } from 'node:path';
import type { MemoryNote } from './knowledge.ts';

/** Whole block, in characters. */
export const MEMORY_MAX = 4_000;
/** rc's own notes get at most this much first, so the other CLI's memory always has room. */
const RC_SHARE = 2_000;
const NOTE_MAX = 300;
const FILE_MAX = 600;
const BIG_FILE_MAX = 1_200;
const FILE_BYTES = 64 * 1024;
const FILES_MAX = 50;

/** Where a remembered thing came from: rc's notes/decisions, or the other CLI's memory files. */
export type MemorySource = 'note' | 'decision' | 'claude' | 'kiro';
export type MemoryItem = { title: string; from: MemorySource };
export type ProjectMemory = { text: string; items: MemoryItem[] };
type Entry = { title: string; text: string; from: MemorySource; max: number };

const FRONT = /^---[ \t]*\r?\n([\s\S]*?)\r?\n---[ \t]*(?:\r?\n|$)/;

function readSmall(p: string): string | null {
  try {
    const st = statSync(p);
    if (!st.isFile() || st.size > FILE_BYTES) return null;
    return readFileSync(p, 'utf8');
  } catch { return null; }
}

/** Front matter keys (flat `key: value` lines) and the body after it. */
function split(raw: string): { meta: Record<string, string>; body: string } {
  const m = FRONT.exec(raw);
  const meta: Record<string, string> = {};
  if (m) for (const line of m[1]!.split(/\r?\n/)) {
    const kv = /^([A-Za-z_-]+):\s*(.*)$/.exec(line);
    if (kv) meta[kv[1]!.toLowerCase()] = kv[2]!.replace(/^["']|["']$/g, '').trim();
  }
  return { meta, body: (m ? raw.slice(m[0].length) : raw).trim() };
}

const mdFiles = (dir: string) => {
  try { return readdirSync(dir).filter((n) => n.endsWith('.md')).sort().slice(0, FILES_MAX).map((n) => join(dir, n)); } catch { return []; }
};

/** Claude Code's folder name for a project: every character other than a letter or digit becomes "-". */
export const claudeSlug = (cwd: string) => cwd.replace(/[^A-Za-z0-9]/g, '-');

/** What Claude Code remembers about [cwd]: project CLAUDE.md files and its auto-memory (not the MEMORY.md index). */
function claudeEntries(cwd: string, home: string): Entry[] {
  const out: Entry[] = [];
  for (const p of [join(cwd, 'CLAUDE.md'), join(cwd, '.claude', 'CLAUDE.md')]) {
    const raw = readSmall(p);
    if (raw?.trim()) out.push({ title: p.endsWith(join('.claude', 'CLAUDE.md')) ? '.claude/CLAUDE.md' : 'CLAUDE.md', text: split(raw).body, from: 'claude', max: BIG_FILE_MAX });
  }
  for (const p of mdFiles(join(home, '.claude', 'projects', claudeSlug(cwd), 'memory'))) {
    if (basename(p) === 'MEMORY.md') continue;
    const raw = readSmall(p);
    if (!raw) continue;
    const { meta, body } = split(raw);
    const text = body || meta.description || '';
    if (text) out.push({ title: meta.name || basename(p, '.md'), text, from: 'claude', max: FILE_MAX });
  }
  return out;
}

/** Kiro's project steering files, except ones Kiro loads only on request or for matching files. */
function kiroEntries(cwd: string): Entry[] {
  const out: Entry[] = [];
  for (const p of mdFiles(join(cwd, '.kiro', 'steering'))) {
    const raw = readSmall(p);
    if (!raw) continue;
    const { meta, body } = split(raw);
    if (meta.inclusion === 'manual' || meta.inclusion === 'fileMatch') continue;
    if (body) out.push({ title: basename(p, '.md'), text: body, from: 'kiro', max: BIG_FILE_MAX });
  }
  return out;
}

const oneLine = (s: string, n: number) => {
  const t = s.replace(/\s+/g, ' ').trim();
  return t.length <= n ? t : `${t.slice(0, n - 1)}…`;
};

/**
 * The memory block for a new [cli] session in [cwd] (for worktrees, the main repo's folder), within MEMORY_MAX.
 * [notes] are rc's (Knowledge.memoryItems), best first. Items that don't fit are left out whole.
 */
export function projectMemory(o: { cwd: string; cli: string; notes: MemoryNote[]; home?: string; max?: number }): ProjectMemory {
  const home = o.home ?? homedir();
  const max = o.max ?? MEMORY_MAX;
  const other = o.cli === 'claude' ? kiroEntries(o.cwd) : o.cli === 'kiro' ? claudeEntries(o.cwd, home) : [...claudeEntries(o.cwd, home), ...kiroEntries(o.cwd)];
  const rc: Entry[] = o.notes.map((n) => ({ ...n, max: NOTE_MAX }));
  const head = 'What rc remembers about this project (from earlier sessions and the other coding CLI; may be out of date):';
  const picked: (Entry & { line: string })[] = [];
  let size = head.length;
  const take = (list: Entry[], limit: number) => {
    for (const e of list) {
      if (picked.some((p) => p === e || (p.from === e.from && p.title === e.title))) continue;
      const kind = e.from === 'decision' ? 'Decision' : e.from === 'note' ? 'Note' : e.from === 'claude' ? "Claude's memory" : 'Kiro steering';
      const title = oneLine(e.title, 80);
      const text = oneLine(e.text, e.max);
      const line = text.startsWith(title.replace(/…$/, '')) ? `- ${kind}: ${text}` : `- ${kind} "${title}": ${text}`;
      if (size + 1 + line.length > limit) continue;
      picked.push({ ...e, line });
      size += 1 + line.length;
    }
  };
  take(rc, Math.min(max, RC_SHARE));
  take(other, max);
  take(rc, max); // what's left of the budget
  if (!picked.length) return { text: '', items: [] };
  const order: MemorySource[] = ['decision', 'note', 'claude', 'kiro'];
  picked.sort((a, b) => order.indexOf(a.from) - order.indexOf(b.from));
  return { text: [head, ...picked.map((p) => p.line)].join('\n'), items: picked.map((p) => ({ title: oneLine(p.title, 80), from: p.from })) };
}

/** [mem] with one more line of context at the end (the code map's steering line); unchanged when [line] is empty. */
export function withLine(mem: ProjectMemory, line: string): ProjectMemory {
  if (!line) return mem;
  return { text: mem.text ? `${mem.text}\n\n${line}` : line, items: mem.items };
}
