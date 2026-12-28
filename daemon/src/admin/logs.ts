import { closeSync, fstatSync, openSync, readSync } from 'node:fs';

import { ADMIN_LOG_LINE_MAX, ADMIN_LOG_TAIL_BYTES, ADMIN_LOG_TAIL_LINES } from '../constants/index.ts';

export type LogLine = { text: string; /** rc's own lines start with "[rc]"; the rest come from cloudflared and other programs */ source: 'rc' | 'other' };
export type LogTail = { lines: LogLine[]; /** the file was longer than what was read */ truncated: boolean; missing?: boolean };

const CONTROL = /[\u0000-\u0008\u000b-\u001f\u007f]/g;

/**
 * The end of daemon.log, bounded three ways: the last 256 KB only, at most 1000 lines, each clipped to 2000 characters, control
 * characters removed. [file] is never taken from a request. [q] is a plain, case-insensitive text filter (not a pattern).
 */
export function tailLog(file: string, o: { lines?: number; q?: string } = {}): LogTail {
  const want = Math.min(Math.max(Math.floor(o.lines ?? 200) || 200, 1), ADMIN_LOG_TAIL_LINES);
  let fd: number;
  try { fd = openSync(file, 'r'); } catch { return { lines: [], truncated: false, missing: true }; }
  try {
    const size = fstatSync(fd).size;
    const start = Math.max(0, size - ADMIN_LOG_TAIL_BYTES);
    const buf = Buffer.alloc(size - start);
    let got = 0;
    while (got < buf.length) {
      const n = readSync(fd, buf, got, buf.length - got, start + got);
      if (n <= 0) break;
      got += n;
    }
    let text = buf.subarray(0, got).toString('utf8');
    if (start > 0) text = text.slice(text.indexOf('\n') + 1); // the first line is probably cut in half
    const all = text.split('\n').filter((l) => l.length > 0);
    const q = (o.q ?? '').trim().toLowerCase().slice(0, 100);
    const picked = (q ? all.filter((l) => l.toLowerCase().includes(q)) : all).slice(-want);
    return {
      lines: picked.map((l) => { const t = l.replace(CONTROL, ' ').slice(0, ADMIN_LOG_LINE_MAX); return { text: t, source: t.startsWith('[rc]') ? 'rc' : 'other' }; }),
      truncated: start > 0,
    };
  } finally {
    closeSync(fd);
  }
}
