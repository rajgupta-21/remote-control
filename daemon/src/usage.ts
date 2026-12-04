import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';

import type { UsageDay } from './types/index.ts';
import { ACTIVE_STATES, EDIT_TOOL_KINDS as EDIT } from './constants/index.ts';

const ACTIVE = new Set<string>(ACTIVE_STATES);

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
  const first = new Date(now);
  first.setDate(first.getDate() - (days - 1));
  first.setHours(0, 0, 0, 0);
  const windowStart = first.getTime();
  for (const f of readdirSync(dir)) {
    if (!f.endsWith('.jsonl')) continue;
    if (statSync(join(dir, f)).mtimeMs < windowStart) continue; // nothing in this file can fall inside the window
    let activeSince: number | null = null;
    const maxTokens = new Map<string, number>(); // per day: this session's peak context size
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
      if (ev.kind === 'acp' && ev.update?.sessionUpdate === 'tool_call_update' && EDIT.has(toolKinds.get(ev.update.toolCallId) ?? '')) {
        for (const l of ev.update.locations ?? []) day.files.add(`${f}:${l.path}`);
      }
      if (ev.kind === 'acp' && ev.update?.sessionUpdate === 'usage_update') {
        const amount = Number(ev.update.cost?.amount);
        if (!Number.isNaN(amount) && (ev.update.cost?.currency ?? 'USD') === 'USD') day.costUsd = (day.costUsd ?? 0) + amount;
        const used = Number(ev.update.used);
        if (!Number.isNaN(used)) maxTokens.set(day.date, Math.max(maxTokens.get(day.date) ?? 0, used));
      }
      const credits = ev.kind === 'usage' ? Number(ev.credits) : NaN;
      if (!Number.isNaN(credits)) day.credits = (day.credits ?? 0) + credits;
    }
    for (const [date, t] of maxTokens) {
      const d = out.get(date)!;
      d.tokens = (d.tokens ?? 0) + t;
    }
  }
  return [...out.values()].map(strip);
}

function strip(d: UsageDay & { files: Set<string> }): UsageDay {
  const { files, ...rest } = d;
  return { ...rest, filesChanged: files.size };
}
