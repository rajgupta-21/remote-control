// kiro-cli's own past sessions (~/.kiro/sessions/<workspaceHash>/sess_<id>/session.json), listed so they can be resumed.
// kiro-cli 3.14 answers `chat --list-sessions --all-cwds` with [] for this store, so the files are read directly.
import { readFileSync, readdirSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import type { SavedSession } from '../types/index.ts';

const MAX_SESSIONS = 500;

/** One session.json made into a list entry; null when it has no id or folder. */
export function parseKiroSession(text: string): SavedSession | null {
  let j: any;
  try { j = JSON.parse(text); } catch { return null; }
  const cwd = [...(Array.isArray(j?.workspacePaths) ? j.workspacePaths : []), ...(Array.isArray(j?.rootPaths) ? j.rootPaths : [])].find((p: unknown) => typeof p === 'string' && p);
  if (typeof j?.id !== 'string' || !cwd) return null;
  return { id: j.id, cwd, title: typeof j.title === 'string' && j.title.trim() ? j.title.trim() : 'Kiro session', updatedAt: String(j.lastModifiedAt ?? j.createdAt ?? '') };
}

export function listKiroSaved(root = join(homedir(), '.kiro', 'sessions')): SavedSession[] {
  const out: SavedSession[] = [];
  let dirs: string[] = [];
  try { dirs = readdirSync(root); } catch { return []; }
  for (const d of dirs) {
    let names: string[] = [];
    try { names = readdirSync(join(root, d)); } catch { continue; } // a file such as dashboard-search.db-wal
    for (const n of names) {
      if (!n.startsWith('sess_')) continue;
      try {
        const s = parseKiroSession(readFileSync(join(root, d, n, 'session.json'), 'utf8'));
        if (s) out.push(s);
      } catch { /* unreadable or half-written */ }
    }
  }
  return out.sort((a, b) => b.updatedAt.localeCompare(a.updatedAt)).slice(0, MAX_SESSIONS);
}
