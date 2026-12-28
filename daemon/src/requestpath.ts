/** Longest request target we look at; anything longer is not one of our routes. */
export const REQUEST_TARGET_MAX = 2048;

/**
 * The one place that turns a request line into a path. Returns the path, or null when the request line is not an
 * ordinary origin-form path ("/x/y?z"). The caller answers 400 for null.
 *
 * Why one parser: `new URL(req.url, 'http://x')` throws for targets like "//[" (this used to crash the daemon),
 * and a raw-string check and a parsed check can disagree for "//host/path" or "\..\". Every route, the admin
 * guard and the static-file lookup use this result, so they cannot disagree.
 */
export function requestPath(req: { url?: string }): string | null {
  const raw = req.url;
  if (typeof raw !== 'string' || raw.length === 0 || raw.length > REQUEST_TARGET_MAX) return null;
  if (raw[0] !== '/' || raw[1] === '/') return null; // origin form only: no "//host", no "http://..."
  // eslint-disable-next-line no-control-regex
  if (/[\\\u0000-\u001f\u007f]/.test(raw)) return null;
  const pathPart = raw.split(/[?#]/, 1)[0]!;
  if (/%(2f|5c|00)/i.test(pathPart)) return null; // encoded slash, backslash and NUL are never part of our routes
  let decoded: string;
  try {
    decoded = decodeURIComponent(pathPart); // decoded once, only to look for ".." (never used as the result)
  } catch {
    return null;
  }
  if (decoded.split('/').some((s) => s === '..' || s === '.')) return null;
  if (/[\u0000-\u001f\u007f]/.test(decoded)) return null;
  try {
    const p = new URL(raw, 'http://x').pathname;
    return p.startsWith('/') && !p.startsWith('//') ? p : null;
  } catch {
    return null;
  }
}
