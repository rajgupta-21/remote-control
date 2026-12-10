import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { appendFileSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { basename, dirname, isAbsolute, join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { BadRequest } from './errors.ts';
import { safeResolve } from './files.ts';
import { ATTACH_DIR, ATTACHMENT_MAX_BYTES } from './constants/index.ts';

export type Attachment =
  | { kind: 'image'; mime: string; dataB64: string; name?: string }
  | { kind: 'file'; path: string };

export type ContentBlock =
  | { type: 'text'; text: string }
  | { type: 'image'; mimeType: string; data: string }
  | { type: 'resource_link'; uri: string; name: string };

const EXT: Record<string, string> = { 'image/png': 'png', 'image/jpeg': 'jpg', 'image/webp': 'webp', 'image/gif': 'gif' };

/** What the phone shows on the user bubble — never the image data. */
export function attachmentChips(atts: Attachment[]): { kind: string; name?: string; path?: string }[] {
  return atts.map((a) => (a.kind === 'image' ? { kind: 'image', name: a.name } : { kind: 'file', path: a.path }));
}

/** Validates attachments from the phone; anything malformed is a BadRequest. */
export function parseAttachments(raw: unknown): Attachment[] {
  if (raw === undefined || raw === null) return [];
  if (!Array.isArray(raw)) throw new BadRequest('attachments must be a list');
  return raw.map((a: any) => {
    if (a?.kind === 'image' && typeof a.mime === 'string' && typeof a.dataB64 === 'string') return { kind: 'image', mime: a.mime, dataB64: a.dataB64, name: typeof a.name === 'string' ? a.name : undefined };
    if (a?.kind === 'file' && typeof a.path === 'string') return { kind: 'file', path: a.path };
    throw new BadRequest('unknown attachment');
  });
}

/** Throws BadRequest for anything toContentBlocks would refuse, without writing files. */
export function validateAttachments(atts: Attachment[], cwd: string): void {
  for (const a of atts) {
    if (a.kind === 'image') {
      if (!a.mime.startsWith('image/')) throw new BadRequest('only image attachments are supported');
      if (Buffer.byteLength(a.dataB64, 'base64') > ATTACHMENT_MAX_BYTES) throw new BadRequest(`image too big (max ${ATTACHMENT_MAX_BYTES / 1024 / 1024} MB)`);
    } else safeResolve(cwd, a.path);
  }
}

/** Keeps a folder out of git (via .git/info/exclude, never the project's .gitignore). Default: the attachments folder. */
export function excludeFromGit(cwd: string, line = `${ATTACH_DIR.split('/')[0]}/`): void {
  let file: string;
  try {
    file = execFileSync('git', ['rev-parse', '--git-path', 'info/exclude'], { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
  } catch {
    return; // not a git repo
  }
  if (!isAbsolute(file)) file = join(cwd, file);
  const have = existsSync(file) ? readFileSync(file, 'utf8') : '';
  if (have.split(/\r?\n/).includes(line)) return;
  mkdirSync(dirname(file), { recursive: true });
  appendFileSync(file, `${have && !have.endsWith('\n') ? '\n' : ''}${line}\n`);
}

/** Prompt text + attachments → ACP content blocks. Images fall back to a saved file when the agent can't take them. */
export function toContentBlocks(text: string, atts: Attachment[], o: { cwd: string; imageOk: boolean }): ContentBlock[] {
  let body = text;
  const extra: ContentBlock[] = [];
  for (const a of atts) {
    if (a.kind === 'image') {
      if (!a.mime.startsWith('image/')) throw new BadRequest('only image attachments are supported');
      const bytes = Buffer.from(a.dataB64, 'base64');
      if (bytes.length > ATTACHMENT_MAX_BYTES) throw new BadRequest(`image too big (max ${ATTACHMENT_MAX_BYTES / 1024 / 1024} MB)`);
      if (o.imageOk) {
        extra.push({ type: 'image', mimeType: a.mime, data: a.dataB64 });
      } else {
        const rel = `${ATTACH_DIR}/${randomBytes(6).toString('hex')}.${EXT[a.mime] ?? 'png'}`;
        mkdirSync(join(o.cwd, ATTACH_DIR), { recursive: true });
        writeFileSync(join(o.cwd, rel), bytes);
        excludeFromGit(o.cwd);
        body += `\n\n[Attached image: ${rel}]`;
      }
    } else {
      const abs = safeResolve(o.cwd, a.path);
      extra.push({ type: 'resource_link', uri: pathToFileURL(abs).href, name: basename(abs) });
    }
  }
  return [{ type: 'text', text: body }, ...extra];
}
