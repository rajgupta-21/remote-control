import { appendFileSync, existsSync, mkdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

import type { LoggedEvent as Logged } from './types/index.ts';
import { EVENT_LOG_MEM_CAP } from './constants/index.ts';

/** Append-only per-session event log: in memory (bounded) + JSONL on disk, for phone replay. */
export class EventLog {
  lastSeq = 0;
  private mem: Logged[] = [];
  private readonly file: string;
  readonly sessionId: string;
  private readonly memCap: number;

  constructor(sessionId: string, dir: string, memCap = EVENT_LOG_MEM_CAP) {
    this.sessionId = sessionId;
    this.memCap = memCap;
    if (!existsSync(dir)) mkdirSync(dir, { recursive: true });
    this.file = join(dir, `${sessionId}.jsonl`);
  }

  append(event: object): number {
    const rec: Logged = { seq: ++this.lastSeq, ts: Date.now(), event };
    appendFileSync(this.file, JSON.stringify(rec) + '\n');
    this.mem.push(rec);
    if (this.mem.length > this.memCap) this.mem.splice(0, this.mem.length - this.memCap);
    return rec.seq;
  }

  since(seq: number): Logged[] {
    const first = this.mem[0]?.seq ?? this.lastSeq + 1;
    if (seq + 1 >= first) return this.mem.filter((e) => e.seq > seq);
    return readAll(this.file).filter((e) => e.seq > seq);
  }

  all(): Logged[] {
    return this.since(0);
  }

  static load(sessionId: string, dir: string, memCap = EVENT_LOG_MEM_CAP): EventLog {
    const l = new EventLog(sessionId, dir, memCap);
    if (!existsSync(l.file)) return l;
    const raw = readFileSync(l.file, 'utf8');
    if (raw.length && !raw.endsWith('\n')) appendFileSync(l.file, '\n'); // seal a torn last line
    const recs = parse(raw);
    l.mem = recs.slice(-memCap);
    l.lastSeq = recs.at(-1)?.seq ?? 0;
    return l;
  }
}

function readAll(file: string): Logged[] {
  return existsSync(file) ? parse(readFileSync(file, 'utf8')) : [];
}

function parse(raw: string): Logged[] {
  const out: Logged[] = [];
  for (const line of raw.split('\n')) {
    if (!line) continue;
    try {
      const r = JSON.parse(line);
      if (typeof r.seq === 'number') out.push(r);
    } catch {
      /* torn line */
    }
  }
  return out;
}
