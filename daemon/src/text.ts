// Text that may come from outside (board comments, client names, notices).

const CONTROL = /[\p{Cc}‎‏‪-‮⁦-⁩]/gu;

/**
 * One line: line breaks become spaces, control and bidi-override characters (which can disguise text,
 * e.g. "gpj.exe") are removed, then it is cut to [max] (ending with "…" when cut, unless [ellipsis] is false).
 */
export function clip(s: unknown, max: number, ellipsis = true): string {
  const t = String(s ?? '').replace(/[\r\n\t]+/g, ' ').replace(CONTROL, '').trim();
  if (t.length <= max) return t;
  return ellipsis ? `${t.slice(0, max - 1)}…` : t.slice(0, max);
}

/** Like clip, but keeps line breaks (comment bodies). */
export function clipText(s: unknown, max: number): string {
  const t = String(s ?? '').replace(/\r\n?/g, '\n').replace(/[^\S\n]+/g, (m) => (m.includes('\t') ? ' ' : m)).split('\n').map((l) => l.replace(CONTROL, '')).join('\n').trim();
  return t.length <= max ? t : `${t.slice(0, max - 1)}…`;
}

/** Escapes text for HTML (exports). */
export function escapeHtml(s: unknown): string {
  return String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]!);
}
