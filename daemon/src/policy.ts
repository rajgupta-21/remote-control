import { realpathSync } from 'node:fs';
import { homedir } from 'node:os';
import { basename, dirname, isAbsolute, join, resolve, sep } from 'node:path';
import type { AskBefore } from './types/index.ts';
import { SAFE_TOOL_KINDS } from './constants/index.ts';

export function ruleFor(kind: string, title: string): string {
  return `${kind}:${title.trim().split(/\s+/)[0] ?? ''}`;
}

export function decide(askBefore: AskBefore, kind: string, title: string, rules: string[]): 'allow' | 'ask' {
  if (askBefore === 'nothing') return 'allow';
  if (rules.includes(ruleFor(kind, title))) return 'allow';
  if (askBefore === 'risky' && SAFE_TOOL_KINDS.has(kind)) return 'allow';
  return 'ask';
}

const WRITE_KINDS = new Set(['edit', 'delete', 'move']);
const WRITE_LOOKING = /(^|[\s;&|])(rm|mv|cp|tee|truncate|touch|mkdir|rmdir|ln)\b|sed\s+-i|>{1,2}/;

/** The real path of `p`: the existing part is resolved (so symlinks cannot hide it), the rest is kept as written. */
function realish(p: string): string {
  let head = resolve(p);
  const tail: string[] = [];
  for (;;) {
    try { return join(realpathSync(head), ...tail.reverse()); } catch { /* go up one level */ }
    const up = dirname(head);
    if (up === head) return resolve(p);
    tail.push(basename(head));
    head = up;
  }
}

const inside = (path: string, dir: string) => path === dir || path.startsWith(dir.endsWith(sep) ? dir : dir + sep);

/** True when `dir` appears in `text` as a whole folder name (followed by `/`, a quote, whitespace, a separator or the end). */
function mentions(text: string, dir: string): boolean {
  for (let i = text.indexOf(dir); i !== -1; i = text.indexOf(dir, i + 1)) {
    const next = text[i + dir.length];
    if (next === undefined || /[\s/'"`;&|)*?[{<>]/.test(next)) return true;
  }
  return false;
}

/**
 * True when an AI tool call would change something inside a personal notes folder (`personal` holds their real
 * paths). File tools are checked by path. Shell commands can't be parsed reliably, so a command is blocked only when
 * its text names a personal folder AND looks like it writes (an accepted limit, see the design spec).
 */
export function touchesPersonal(kind: string, raw: any, locations: string[], personal: string[], cwd?: string): boolean {
  if (!personal.length) return false;
  const home = homedir();
  if (WRITE_KINDS.has(kind)) {
    const paths = [raw?.file_path, raw?.path, raw?.notebook_path, ...locations].filter((p): p is string => typeof p === 'string' && p !== '');
    return paths.some((p) => {
      const full = p === '~' || p.startsWith('~/') ? join(home, p.slice(1)) : isAbsolute(p) ? p : cwd ? join(cwd, p) : null;
      if (full === null) return false;
      const real = realish(full);
      return personal.some((d) => inside(real, d));
    });
  }
  if (kind === 'execute' && typeof raw?.command === 'string') {
    const cmd: string = raw.command;
    // `2>/dev/null`, `2>&1` and `>&2` only move output around; they are not writes to a file.
    if (!WRITE_LOOKING.test(cmd.replace(/\d*>&\d*-?|\d*>>?\s*\/dev\/null\b/g, ' '))) return false;
    // Spell home out every way a shell would, so `~/x`, `$HOME/x` and `/home/u/x` all match the same folder.
    const text = cmd.replace(/\\ /g, ' ').replace(/(^|[\s'"=:])~\//g, `$1${home}/`).replace(/\$\{?HOME\}?\//g, `${home}/`);
    return personal.some((d) => mentions(text, d));
  }
  return false;
}
