// Search past and current sessions by title and by what the user asked (event logs on disk).
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { basename, join } from 'node:path';

export type SessionHit = { sessionId: string; title: string; cwd: string; snippet: string };
const MAX_HITS = 30;
const MAX_FILES = 400;

function snippet(text: string, q: string): string {
  const i = text.toLowerCase().indexOf(q);
  const from = Math.max(0, i - 40);
  return (from > 0 ? '…' : '') + text.slice(from, i + q.length + 80).replace(/\s+/g, ' ').trim();
}

export function searchSessions(dir: string, query: string): SessionHit[] {
  const q = query.trim().toLowerCase();
  if (!q) return [];
  let files: { f: string; t: number }[] = [];
  try {
    files = readdirSync(dir).filter((f) => f.endsWith('.jsonl')).map((f) => ({ f, t: statSync(join(dir, f)).mtimeMs })).sort((a, b) => b.t - a.t).slice(0, MAX_FILES);
  } catch { return []; }
  const hits: SessionHit[] = [];
  for (const { f } of files) {
    let title = '', cwd = '', match = '';
    for (const l of readFileSync(join(dir, f), 'utf8').split('\n')) {
      if (!l) continue;
      let ev: any;
      try { ev = JSON.parse(l).event; } catch { continue; }
      if (ev?.kind === 'state' && ev.summary) { title = ev.summary.title ?? title; cwd = ev.summary.cwd ?? cwd; }
      if (!match && ev?.kind === 'user' && typeof ev.text === 'string' && ev.text.toLowerCase().includes(q)) match = snippet(ev.text, q);
    }
    if (!match && title.toLowerCase().includes(q)) match = title;
    if (match) hits.push({ sessionId: basename(f, '.jsonl'), title: title || 'Session', cwd, snippet: match });
    if (hits.length >= MAX_HITS) break;
  }
  return hits;
}
