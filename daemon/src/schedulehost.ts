// Connects the scheduler's run engine to real sessions (SessionManager).
import type { SessionManager } from './sessions.ts';
import type { RunHost } from './runs.ts';
import { createWorktree, finishWorktree, rememberWorktree } from './worktrees.ts';

/** Text of the agent's reply in the last turn (message chunks after the last prompt). */
export function lastReply(events: { event: any }[]): string {
  let out = '';
  for (const { event: e } of events) {
    if (e.kind === 'user') out = '';
    else if (e.kind === 'acp' && e.update?.sessionUpdate === 'agent_message_chunk' && e.update.content?.type === 'text') out += e.update.content.text;
  }
  return out.trim();
}

/** The session's cumulative cost (ACP `usage_update.cost` is a running total, so the last one counts). */
export function sessionCost(events: { event: any }[]): number | undefined {
  let cost: number | undefined;
  for (const { event: e } of events) {
    if (e.kind !== 'acp' || e.update?.sessionUpdate !== 'usage_update') continue;
    const amount = Number(e.update.cost?.amount);
    if (!Number.isNaN(amount) && (e.update.cost?.currency ?? 'USD') === 'USD') cost = amount;
  }
  return cost;
}

export function sessionHost(sessions: SessionManager): RunHost {
  return {
    async start(o) {
      const wt = o.worktree ? await createWorktree(o.cwd, o.title) : undefined;
      try {
        const s = await sessions.create({ cwd: wt?.cwd ?? o.cwd, cli: o.cli, model: o.model, askBefore: o.askBefore, title: o.title, worktree: wt, schedule: o.schedule });
        if (wt) rememberWorktree(wt, s.title);
        return s.id;
      } catch (e) {
        if (wt) await finishWorktree(wt, 'delete').catch(() => {});
        throw e;
      }
    },
    async prompt(id, text) {
      try {
        await sessions.prompt(id, text);
      } catch {
        return 'failed';
      }
      return sessions.get(id)?.state === 'done' ? 'done' : 'failed';
    },
    cancel: (id) => { try { sessions.cancel(id); } catch { /* already gone */ } },
    onState(cb) {
      const on = (sid: string, _seq: number, ev: any) => { if (ev?.kind === 'state') cb(sid, ev.state); };
      sessions.on('event', on);
      return () => sessions.off('event', on);
    },
    cost: (id) => sessionCost(sessions.log(id).since(0)),
    filesChanged: (id) => sessions.get(id)?.filesChanged ?? 0,
    lastReply: (id) => lastReply(sessions.log(id).since(0)),
  };
}
