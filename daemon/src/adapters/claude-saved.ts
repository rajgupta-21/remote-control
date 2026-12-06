// Claude Code's own past sessions (~/.claude/projects/<dir>/<sessionId>.jsonl), listed so they can be resumed.
import { closeSync, openSync, readSync, readdirSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { basename, join } from 'node:path';
import type { SavedSession } from '../types/index.ts';

const HEAD_BYTES = 64 * 1024;
const MAX_FILES = 500;

function head(file: string): string {
  const fd = openSync(file, 'r');
  try { const b = Buffer.alloc(HEAD_BYTES); const n = readSync(fd, b, 0, HEAD_BYTES, 0); return b.subarray(0, n).toString('utf8'); } finally { closeSync(fd); }
}

function userText(content: unknown): string | null {
  if (typeof content === 'string') return content;
  if (Array.isArray(content)) for (const c of content) if (c && typeof c === 'object' && (c as any).type === 'text' && typeof (c as any).text === 'string') return (c as any).text;
  return null;
}

/** Reads the session's folder and its first real user prompt (the title) from the start of the file. */
export function parseClaudeSession(text: string): { cwd: string; title: string } | null {
  let cwd = '', title = '';
  for (const line of text.split('\n')) {
    if (!line.trim()) continue;
    let o: any; try { o = JSON.parse(line); } catch { continue; }
    if (!cwd && typeof o.cwd === 'string') cwd = o.cwd;
    if (!title && o.type === 'user' && !o.isMeta && !o.isSidechain) {
      const t = userText(o.message?.content)?.trim();
      if (t && !t.startsWith('<')) title = t.replace(/\s+/g, ' ').slice(0, 80);
    }
    if (cwd && title) break;
  }
  return cwd ? { cwd, title: title || 'Claude Code session' } : null;
}

export function listClaudeSaved(root = join(homedir(), '.claude', 'projects')): SavedSession[] {
  const files: { f: string; t: number }[] = [];
  try {
    for (const d of readdirSync(root)) {
      let names: string[] = []; try { names = readdirSync(join(root, d)); } catch { continue; }
      for (const n of names) if (n.endsWith('.jsonl')) { const f = join(root, d, n); try { files.push({ f, t: statSync(f).mtimeMs }); } catch { /* gone */ } }
    }
  } catch { return []; }
  files.sort((a, b) => b.t - a.t);
  const out: SavedSession[] = [];
  for (const { f, t } of files.slice(0, MAX_FILES)) {
    try {
      const p = parseClaudeSession(head(f));
      if (p) out.push({ id: basename(f, '.jsonl'), cwd: p.cwd, title: p.title, updatedAt: new Date(t).toISOString() });
    } catch { /* unreadable */ }
  }
  return out;
}
