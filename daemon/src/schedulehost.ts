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
    // A run keeps the id of the session it started; after a usage limit its task may live on in another session
    // (sessions.current), so every call follows it there.
    async prompt(id, text) {
      const cur = sessions.current(id);
      await sessions.whenFree(cur); // e.g. rc compacting the context after the last step
      try {
        await sessions.prompt(cur, text);
      } catch {
        // Out of usage: the task continues in another CLI's session, or here once the limit resets.
        return sessions.current(cur) !== cur || sessions.waiting(cur) ? sessions.nextTurn(cur) : 'failed';
      }
      if (sessions.current(cur) !== cur || sessions.waiting(cur)) return sessions.nextTurn(cur); // a limit reported during the turn (Kiro)
      return sessions.get(cur)?.state === 'done' ? 'done' : 'failed';
    },
    cancel: (id) => { try { sessions.cancel(sessions.current(id)); } catch { /* already gone */ } },
    onState(cb) {
      // The session that handed its task over ends: that is not the run's end, so it isn't reported.
      const on = (sid: string, _seq: number, ev: any) => { if (ev?.kind === 'state' && sessions.current(sid) === sid) cb(sessions.origin(sid), ev.state); };
      sessions.on('event', on);
      return () => sessions.off('event', on);
    },
    cost: (id) => {
      const costs = sessions.chain(id).map((x) => { try { return sessionCost(sessions.log(x).since(0)); } catch { return undefined; } }).filter((c): c is number => c !== undefined);
      return costs.length ? costs.reduce((a, b) => a + b, 0) : undefined;
    },
    filesChanged: (id) => sessions.get(sessions.current(id))?.filesChanged ?? 0,
    lastReply: (id) => lastReply(sessions.log(sessions.current(id)).since(0)),
  };
}
