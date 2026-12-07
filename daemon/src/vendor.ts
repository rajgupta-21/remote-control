// Third-party scripts a design may load from the network, bundled so the phone can show it offline.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { TAILWIND_CACHE, TAILWIND_URL } from './constants/index.ts';

/** Local path of the bundled script inside a design version. */
export const TAILWIND_LOCAL = '_rc/tailwind.js';
/** A real Play CDN build is ~400 KB; anything this small is an error page, not the script. */
const MIN_SCRIPT_BYTES = 50_000;
const FETCH_TIMEOUT_MS = 10_000;

/** `<script src="https://cdn.tailwindcss.com…">` — any quotes, version path or query. Group 1 = the opening quote. */
const CDN_TAG = /(<script\b[^>]*\bsrc=)(["'])https:\/\/cdn\.tailwindcss\.com[^"']*\2/gi;

/**
 * The Tailwind Play CDN script, pinned to one version. Downloaded once into the rc home cache, then read from there.
 * Returns null when it can't be had (offline laptop, blocked network): callers then leave designs as they are.
 */
export async function tailwindScript(o: { cacheDir: string; fetch: typeof fetch }): Promise<string | null> {
  const file = join(o.cacheDir, TAILWIND_CACHE);
  if (existsSync(file)) return readFileSync(file, 'utf8');
  try {
    const r = await o.fetch(TAILWIND_URL, { signal: AbortSignal.timeout(FETCH_TIMEOUT_MS) });
    if (!r.ok) return null;
    const body = await r.text();
    if (body.length < MIN_SCRIPT_BYTES) return null;
    mkdirSync(dirname(file), { recursive: true });
    writeFileSync(file, body);
    return body;
  } catch {
    return null;
  }
}

/**
 * If a version's index.html loads Tailwind from the CDN, point it at a bundled copy and add that file.
 * [files] maps relative paths to base64 (as readVersion returns). Unchanged input is returned as the same object.
 */
export function vendorTailwind(files: Record<string, string>, script: string | null): Record<string, string> {
  const index = files['index.html'];
  if (!script || !index) return files;
  const html = Buffer.from(index, 'base64').toString('utf8');
  CDN_TAG.lastIndex = 0;
  if (!CDN_TAG.test(html)) return files;
  const out = html.replace(CDN_TAG, (_m, pre: string, q: string) => `${pre}${q}${TAILWIND_LOCAL}${q}`);
  return { ...files, 'index.html': Buffer.from(out).toString('base64'), [TAILWIND_LOCAL]: Buffer.from(script).toString('base64') };
}
