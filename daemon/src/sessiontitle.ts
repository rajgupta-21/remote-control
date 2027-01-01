// A short name for a session, written by an AI CLI from the prompts so far (see SessionManager.setTitler).
import { TITLE_MAX_CHARS, TITLE_PROMPT_EACH_MAX, TITLE_PROMPT_MAX } from './constants/index.ts';

/** What the one-shot call is asked: one short title for the work, nothing else. [current] is the title to improve on, if any. */
export function titlePrompt(prompts: string | string[], current?: string): string {
  const list = typeof prompts === 'string' ? [prompts] : prompts;
  const each = list.length > 1 ? TITLE_PROMPT_EACH_MAX : TITLE_PROMPT_MAX;
  return [
    'Write a title for a coding session. The user\'s requests so far are below, oldest first.',
    'Reply with the title alone on one line: 3 to 6 words, sentence case, no quotes, no trailing period.',
    'Name the task (for example "Fix note editor regex crash"), not the way the requests are phrased. If the work has moved on from the first request, name what it is about now.',
    ...(current ? [`The current title is "${current}". Keep it if it still fits.`] : []),
    '',
    ...list.map((p) => `<request>\n${p.trim().slice(0, each)}\n</request>`),
  ].join('\n');
}

/** The model's answer made into a title: first non-empty line, no label, Markdown, quotes or trailing period; empty → undefined. */
export function cleanGeneratedTitle(out: string): string | undefined {
  let t = out.split('\n').map((l) => l.trim()).find(Boolean) ?? '';
  t = t.replace(/^title\s*:\s*/i, '').replace(/^[*_#`\s]+|[*_`\s]+$/g, '');
  t = t.replace(/^["'“”‘’]+|["'“”‘’]+$/g, '').replace(/[.。]+$/, '');
  t = t.replace(/\s+/g, ' ').trim().slice(0, TITLE_MAX_CHARS).trim();
  return t || undefined;
}
