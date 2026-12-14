// Obsidian vault export: one Markdown file per note with YAML front matter and [[links]].
// A manifest in the vault lists the files rc wrote; only those are ever updated or removed, so the user's own
// notes in the same folder are never touched (a name already taken by a user file gets a " (2)" suffix instead).
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, sep } from 'node:path';

import { KNOWLEDGE_VAULT_MANIFEST } from './constants/index.ts';
import type { KEdge, KGraph, KNode } from './knowledge.ts';

const FOLDER: Record<KNode['type'], string> = { chat: 'Chats', code: 'Codes', decision: 'Decisions', topic: 'Topics', design: 'Designs', note: 'Notes', repo: 'Repos' };
const KIND_LABEL: Record<KEdge['kind'], string> = { touched: 'touched', decided: 'decided', about: 'about', imports: 'imports', made: 'made', contains: 'contains', related: 'related', links: 'links', depends: 'depends on', calls: 'calls', deploys: 'deploys' };

/** A file name Obsidian and every OS accept: no path or link characters, at most 100 characters. */
export function safeName(label: string): string {
  const s = label.replace(/[\\/:*?"<>|#^[\]\u0000-\u001f]/g, '-').replace(/\s+/g, ' ').replace(/^[.\s-]+|[.\s-]+$/g, '').slice(0, 100).trim();
  return s || 'note';
}

type Manifest = { files: string[] };

function readManifest(dir: string): Manifest {
  try {
    const m = JSON.parse(readFileSync(join(dir, KNOWLEDGE_VAULT_MANIFEST), 'utf8'));
    return { files: Array.isArray(m?.files) ? m.files.filter((f: unknown) => typeof f === 'string') : [] };
  } catch { return { files: [] }; }
}

const yaml = (v: string) => JSON.stringify(v); // a JSON string is a valid YAML double-quoted scalar

/** The Markdown for one note. [names] maps node ids to their file names (link targets). */
export function noteMarkdown(n: KNode, edges: KEdge[], names: Map<string, string>): string {
  const links = edges.flatMap((e) => {
    const other = e.from === n.id ? e.to : e.to === n.id ? e.from : null;
    const name = other ? names.get(other) : undefined;
    return name ? [`- [[${name}]] (${KIND_LABEL[e.kind]})`] : [];
  });
  return [
    '---',
    `type: ${n.type}`,
    ...(n.project ? [`project: ${yaml(n.project)}`] : []),
    `updated: ${yaml(n.updatedAt)}`,
    `id: ${yaml(n.id)}`,
    '---',
    '',
    `# ${n.label}`,
    '',
    ...(n.summary ? [n.summary, ''] : []),
    ...(n.path ? [`Path: \`${n.path}\``, ''] : []),
    ...(n.symbols?.length ? [`Symbols: ${n.symbols.map((s) => `\`${s}\``).join(', ')}`, ''] : []),
    '## Links',
    '',
    ...(links.length ? links : ['(none yet)']),
    '',
  ].join('\n');
}

/**
 * Writes the whole graph to [dir]. Returns how many files were written and removed. Files not in the manifest are
 * never overwritten or deleted; files rc wrote before and whose note is gone are removed.
 */
export function writeVault(dir: string, g: KGraph): { written: number; removed: number } {
  mkdirSync(dir, { recursive: true });
  const before = readManifest(dir);
  const ours = new Set(before.files);
  const names = new Map<string, string>();
  const paths = new Map<string, string>();
  const used = new Set<string>();
  for (const n of [...g.nodes].sort((a, b) => a.createdAt.localeCompare(b.createdAt) || a.id.localeCompare(b.id))) {
    const base = safeName(n.label);
    for (let k = 1; ; k++) {
      const name = k === 1 ? base : `${base} (${k})`;
      const rel = `${FOLDER[n.type]}/${name}.md`;
      const key = name.toLowerCase(); // link names must be unique across folders (Obsidian links by name)
      if (used.has(key)) continue;
      if (existsSync(join(dir, rel)) && !ours.has(rel)) continue; // the user's own file
      used.add(key);
      names.set(n.id, name);
      paths.set(n.id, rel);
      break;
    }
  }
  const byNode = new Map<string, KEdge[]>();
  for (const e of g.edges) for (const id of [e.from, e.to]) { const l = byNode.get(id) ?? []; l.push(e); byNode.set(id, l); }
  let written = 0;
  for (const n of g.nodes) {
    const rel = paths.get(n.id)!;
    const file = join(dir, rel);
    const md = noteMarkdown(n, byNode.get(n.id) ?? [], names);
    let same = false;
    try { same = readFileSync(file, 'utf8') === md; } catch { /* new */ }
    if (same) continue;
    mkdirSync(dirname(file), { recursive: true });
    writeFileSync(file, md);
    written++;
  }
  const now = new Set(paths.values());
  let removed = 0;
  for (const rel of before.files) {
    if (now.has(rel)) continue;
    const file = join(dir, rel);
    const r = relative(dir, file);
    if (!r || r.startsWith('..') || r.startsWith(sep)) continue; // a tampered manifest can't reach outside
    if (existsSync(file)) { rmSync(file, { force: true }); removed++; }
  }
  writeFileSync(join(dir, KNOWLEDGE_VAULT_MANIFEST), JSON.stringify({ writtenBy: 'rc', files: [...now].sort() }, null, 2));
  return { written, removed };
}
