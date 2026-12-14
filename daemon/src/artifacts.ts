// Design artifacts: prototypes the agent writes into <project>/.rc/artifacts/<id>/v<N>/ (index.html + assets).
// The computer copy is the source of truth; the phone keeps an offline copy of each version.
import { randomBytes } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { createServer, type Server } from 'node:http';
import { extname, join, relative, resolve, sep } from 'node:path';
import { BadRequest, NotFound } from './errors.ts';

export type ArtifactKind = 'screen' | 'flow' | 'component' | 'landing' | 'logo' | 'table';
export type ArtifactMeta = { id: string; title: string; kind: ArtifactKind; createdAt: string; updatedAt: string; versions: number[]; agent?: string; sessionId?: string };
export type VersionMeta = { n: number; prompt: string; createdAt: string; ready: boolean; sizeBytes: number };

export const ARTIFACT_MAX_BYTES = 5 * 1024 * 1024;
const ID = /^[a-z0-9][a-z0-9-]{0,63}$/;

export const artifactsRoot = (cwd: string) => join(cwd, '.rc', 'artifacts');

export function slugId(title: string): string {
  const base = title.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 40) || 'design';
  return `${base}-${randomBytes(3).toString('hex')}`;
}

function dirSize(d: string): number {
  let n = 0;
  for (const e of readdirSync(d, { withFileTypes: true })) n += e.isDirectory() ? dirSize(join(d, e.name)) : statSync(join(d, e.name)).size;
  return n;
}

function safeDir(cwd: string, id: string, version?: number): string {
  if (!ID.test(id)) throw new BadRequest('bad artifact id');
  const root = artifactsRoot(cwd);
  const d = version === undefined ? join(root, id) : join(root, id, `v${version}`);
  const rel = relative(root, resolve(d));
  if (rel.startsWith('..') || rel.includes(`..${sep}`)) throw new BadRequest('bad artifact path');
  return d;
}

function readMeta(cwd: string, id: string): ArtifactMeta {
  const f = join(safeDir(cwd, id), 'meta.json');
  if (!existsSync(f)) throw new NotFound('design not found');
  return JSON.parse(readFileSync(f, 'utf8'));
}

function writeMeta(cwd: string, m: ArtifactMeta) { writeFileSync(join(safeDir(cwd, m.id), 'meta.json'), JSON.stringify(m, null, 2)); }

/** Every design in the project with its versions (a version is ready once its index.html exists). */
export function listArtifacts(cwd: string): (ArtifactMeta & { ready: number[] })[] {
  const root = artifactsRoot(cwd);
  if (!existsSync(root)) return [];
  const out: (ArtifactMeta & { ready: number[] })[] = [];
  for (const id of readdirSync(root)) {
    if (!ID.test(id)) continue;
    try {
      const m = readMeta(cwd, id);
      out.push({ ...m, ready: m.versions.filter((n) => existsSync(join(root, id, `v${n}`, 'index.html'))) });
    } catch { /* not a design */ }
  }
  return out.sort((a, b) => b.updatedAt.localeCompare(a.updatedAt));
}

/** Starts a design (new id) or the next version of one; returns where the agent must write. */
export function newVersion(cwd: string, o: { id?: string; title: string; kind: ArtifactKind; agent?: string }): { meta: ArtifactMeta; version: number; dir: string; prev?: string } {
  const now = new Date().toISOString();
  let m: ArtifactMeta;
  if (o.id) m = readMeta(cwd, o.id);
  else {
    m = { id: slugId(o.title), title: o.title.slice(0, 80) || 'Design', kind: o.kind, createdAt: now, updatedAt: now, versions: [], agent: o.agent };
    mkdirSync(safeDir(cwd, m.id), { recursive: true });
  }
  const version = (m.versions.at(-1) ?? 0) + 1;
  const prevN = m.versions.at(-1);
  const dir = safeDir(cwd, m.id, version);
  mkdirSync(dir, { recursive: true });
  m.versions.push(version); m.updatedAt = now; if (o.agent) m.agent = o.agent;
  writeMeta(cwd, m);
  return { meta: m, version, dir, ...(prevN ? { prev: safeDir(cwd, m.id, prevN) } : {}) };
}

/** Undo a [newVersion] whose files could not be written: its folder goes, and the design too if it has no other version. */
export function dropVersion(cwd: string, id: string, version: number): void {
  const m = readMeta(cwd, id);
  m.versions = m.versions.filter((v) => v !== version);
  if (!m.versions.length) { deleteArtifact(cwd, id); return; }
  rmSync(safeDir(cwd, id, version), { recursive: true, force: true });
  writeMeta(cwd, m);
}

export function attachSession(cwd: string, id: string, sessionId: string) { const m = readMeta(cwd, id); m.sessionId = sessionId; writeMeta(cwd, m); }

/** All files of one version as base64, for the phone's offline copy. Refuses versions over 5 MB. */
export function readVersion(cwd: string, id: string, version: number): { files: Record<string, string>; sizeBytes: number } {
  const dir = safeDir(cwd, id, version);
  if (!existsSync(join(dir, 'index.html'))) throw new NotFound('this version is not ready yet');
  const size = dirSize(dir);
  if (size > ARTIFACT_MAX_BYTES) throw new BadRequest(`design is ${Math.round(size / 1024)} KB — over the 5 MB limit`);
  const files: Record<string, string> = {};
  const walk = (d: string) => {
    for (const e of readdirSync(d, { withFileTypes: true })) {
      const p = join(d, e.name);
      if (e.isDirectory()) walk(p); else files[relative(dir, p).split(sep).join('/')] = readFileSync(p).toString('base64');
    }
  };
  walk(dir);
  return { files, sizeBytes: size };
}

export function deleteArtifact(cwd: string, id: string) { rmSync(safeDir(cwd, id), { recursive: true, force: true }); }

/** Design tokens worth telling the agent about: CSS custom properties and the Tailwind theme, trimmed. */
export function designTokens(cwd: string): string {
  const out: string[] = [];
  const tryRead = (f: string) => { try { return readFileSync(join(cwd, f), 'utf8'); } catch { return null; } };
  for (const f of ['app/globals.css', 'src/app/globals.css', 'src/index.css', 'styles/globals.css', 'src/styles/globals.css']) {
    const t = tryRead(f); if (!t) continue;
    const vars = [...t.matchAll(/--[a-zA-Z0-9-]+\s*:\s*[^;]+;/g)].map((m) => m[0]).slice(0, 40);
    if (vars.length) { out.push(`CSS variables (${f}):\n${vars.join('\n')}`); break; }
  }
  for (const f of ['tailwind.config.ts', 'tailwind.config.js', 'tailwind.config.mjs']) {
    const t = tryRead(f); if (t) { out.push(`Tailwind config (${f}, first 1.5 KB):\n${t.slice(0, 1500)}`); break; }
  }
  return out.join('\n\n');
}

const KIND_TEXT: Record<ArtifactKind, string> = {
  screen: 'a single app screen', flow: 'a multi-screen flow (use hash routes like #/step-2 and real links between screens)', component: 'a UI component shown in its states',
  landing: 'a landing page', logo: 'a logo / icon as inline SVG on a neutral page', table: 'a data table with realistic mock data',
};

/** The instructions sent to the agent for one design version. */
export function designPrompt(o: { request: string; kind: ArtifactKind; dir: string; cwd: string; prev?: string; device: string; theme: string; variations: number; tokens: string; notes?: string[] }): string {
  const rel = (p: string) => relative(o.cwd, p).split(sep).join('/');
  return [
    `You are designing ${KIND_TEXT[o.kind]} as a clickable prototype. Write ONLY inside \`${rel(o.dir)}/\`.`,
    `Rules: one self-contained \`index.html\` (inline CSS and JS; Tailwind via https://cdn.tailwindcss.com is allowed, nothing else from the network — no web fonts, no remote images), realistic content, no lorem ipsum, accessible markup, ${o.theme} theme. Keep assets small (whole folder under 5 MB). Do not touch any other file in the project.`,
    [
      `Layout: fully responsive, designed first for ${o.device} and viewed at every width from 360px to 1440px.`,
      '- Include `<meta name="viewport" content="width=device-width, initial-scale=1">`.',
      '- Use fluid widths (%, fr, minmax, clamp) and breakpoints at 640, 768, 1024 and 1280 (Tailwind sm/md/lg/xl), and check the layout at each one.',
      '- There must be no horizontal scrolling at 360px: wrap, stack or collapse (e.g. sidebars become a top bar or drawer, tables scroll inside their own box).',
      '- Touch targets are at least 44px on small screens; images use max-width: 100%; type scales with clamp().',
      '- Show real content immediately: no loading skeletons or placeholder shimmer.',
    ].join('\n'),
    o.variations > 1 ? `Make ${o.variations} distinct variations on one page as sections titled "Option A", "Option B", … so they can be compared.` : 'Make one design.',
    o.prev ? `Start from the previous version in \`${rel(o.prev)}/\` and change only what the feedback asks.` : '',
    o.tokens ? `Match this project's design tokens:\n${o.tokens}` : '',
    o.notes?.length ? `Feedback pinned on elements:\n${o.notes.map((n) => `- ${n}`).join('\n')}` : '',
    `Request: ${o.request}`,
    'When done, reply with one short line describing the design.',
  ].filter(Boolean).join('\n\n');
}

// ---------- share links ----------

const MIME: Record<string, string> = { '.html': 'text/html; charset=utf-8', '.css': 'text/css', '.js': 'text/javascript', '.svg': 'image/svg+xml', '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.webp': 'image/webp', '.json': 'application/json', '.woff2': 'font/woff2' };

/** Read-only static server for one version, behind a random token path; stops by itself when it expires. */
export function serveVersion(dir: string, ttlMs: number): Promise<{ port: number; token: string; expiresAt: number; stop(): void }> {
  const token = randomBytes(16).toString('hex');
  const real = realpathSync(dir);
  const srv: Server = createServer((req, res) => {
    const url = new URL(req.url ?? '/', 'http://x');
    if (req.method !== 'GET' && req.method !== 'HEAD') { res.writeHead(405).end(); return; }
    if (!url.pathname.startsWith(`/${token}/`) && url.pathname !== `/${token}`) { res.writeHead(404).end('not found'); return; }
    const rest = decodeURIComponent(url.pathname.slice(token.length + 1)).replace(/^\/+/, '') || 'index.html';
    const f = resolve(real, rest);
    if (!f.startsWith(real + sep) && f !== real) { res.writeHead(403).end(); return; }
    try {
      const body = readFileSync(f);
      res.writeHead(200, { 'content-type': MIME[extname(f).toLowerCase()] ?? 'application/octet-stream', 'cache-control': 'no-store', 'x-robots-tag': 'noindex' });
      res.end(req.method === 'HEAD' ? undefined : body);
    } catch { res.writeHead(404).end('not found'); }
  });
  return new Promise((ok, fail) => {
    srv.once('error', fail);
    srv.listen(0, '127.0.0.1', () => {
      const port = (srv.address() as { port: number }).port;
      const timer = setTimeout(() => srv.close(), ttlMs); timer.unref();
      ok({ port, token, expiresAt: Date.now() + ttlMs, stop: () => { clearTimeout(timer); srv.close(); } });
    });
  });
}
