import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

export type UsageDay = { date: string; credits?: number; prompts: number; toolCalls: number; filesChanged: number; activeMinutes: number };

const ACTIVE = new Set(['working', 'needs_you']);
const EDIT = new Set(['edit', 'delete', 'move']);

function localDate(ts: number): string {
  const d = new Date(ts);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/**
 * Per-day usage from the daemon's own session logs. `credits` is only set if the CLI reports it
 * (see docs/kiro-acp-notes.md); otherwise the phone shows prompts instead.
 */
export function usageDays(dir: string, days: number, now = new Date()): UsageDay[] {
  const out = new Map<string, UsageDay & { files: Set<string> }>();
  for (let i = days - 1; i >= 0; i--) {
    const d = new Date(now);
    d.setDate(d.getDate() - i);
    const key = localDate(d.getTime());
    out.set(key, { date: key, prompts: 0, toolCalls: 0, filesChanged: 0, activeMinutes: 0, files: new Set() });
  }
  if (!existsSync(dir)) return [...out.values()].map(strip);
  for (const f of readdirSync(dir)) {
    if (!f.endsWith('.jsonl')) continue;
    let activeSince: number | null = null;
    const toolKinds = new Map<string, string>();
    for (const line of readFileSync(join(dir, f), 'utf8').split('\n')) {
      if (!line) continue;
      let rec: any;
      try {
        rec = JSON.parse(line);
      } catch {
        continue;
      }
      const ev = rec.event ?? {};
      const day = out.get(localDate(rec.ts));
      if (ev.kind === 'state') {
        if (ACTIVE.has(ev.state)) activeSince ??= rec.ts;
        else if (activeSince !== null) {
          const startDay = out.get(localDate(activeSince));
          if (startDay) startDay.activeMinutes += Math.round((rec.ts - activeSince) / 60_000);
          activeSince = null;
        }
      }
      if (!day) continue;
      if (ev.kind === 'user') day.prompts++;
      if (ev.kind === 'acp' && ev.update?.sessionUpdate === 'tool_call') {
        day.toolCalls++;
        toolKinds.set(ev.update.toolCallId, ev.update.kind);
        if (EDIT.has(ev.update.kind)) for (const l of ev.update.locations ?? []) day.files.add(`${f}:${l.path}`);
      }
      const credits = ev.kind === 'usage' ? Number(ev.credits) : NaN;
      if (!Number.isNaN(credits)) day.credits = (day.credits ?? 0) + credits;
    }
  }
  return [...out.values()].map(strip);
}

function strip(d: UsageDay & { files: Set<string> }): UsageDay {
  const { files, ...rest } = d;
  return { ...rest, filesChanged: files.size };
}
