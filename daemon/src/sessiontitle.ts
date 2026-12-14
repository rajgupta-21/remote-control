// A short name for a new session, written by Claude from the first prompt (see SessionManager.setTitler).
import { TITLE_MAX_CHARS, TITLE_PROMPT_MAX } from './constants/index.ts';

/** What the one-shot call is asked: one short title for the request, nothing else. */
export function titlePrompt(firstPrompt: string): string {
  return [
    'Write a title for a coding session that starts with the request below.',
    'Reply with the title alone on one line: 3 to 6 words, sentence case, no quotes, no trailing period.',
    'Name the task (for example "Fix note editor regex crash"), not the way the request is phrased.',
    '',
    '<request>',
    firstPrompt.trim().slice(0, TITLE_PROMPT_MAX),
    '</request>',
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
