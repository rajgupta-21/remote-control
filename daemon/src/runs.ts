// The scheduler's run engine: one run = one session that gets each step's prompt in turn.
// Every run has a time budget, an optional cost budget, and an approval timeout, so it never waits forever.
import { randomUUID } from 'node:crypto';
import { EventEmitter } from 'node:events';

import { readStore, storePath, writeStore } from './store.ts';
import { RUNS_FILE, RUNS_KEEP, RUN_COST_POLL_MS, RUN_SUMMARY_MAX } from './constants/index.ts';
import type { AskBefore } from './types/index.ts';
import type { Schedule } from './schedules.ts';

export type RunState = 'running' | 'done' | 'failed' | 'cancelled' | 'needs_you' | 'interrupted' | 'skipped';
export type RunTrigger = 'time' | 'manual' | 'commit' | 'files' | 'testFail' | 'missed' | 'webhook';
export type StepState = 'pending' | 'running' | 'done' | 'failed' | 'skipped';
export type Run = {
  id: string; scheduleId: string; scheduleName: string; trigger: RunTrigger; startedAt: string; endedAt?: string;
  state: RunState; sessionId?: string; step: number; steps: { state: StepState; summary?: string }[];
  costUsd?: number; filesChanged: number; message?: string;
};

/** What the engine needs from the daemon's sessions (tests pass a fake). */
export type RunHost = {
  start(o: { cwd: string; cli: string; model?: string; askBefore: AskBefore; worktree: boolean; title: string; schedule: { id: string; name: string; runId: string } }): Promise<string>;
  /** Sends one prompt and resolves when the turn ends. */
  prompt(sessionId: string, text: string): Promise<'done' | 'failed'>;
  cancel(sessionId: string): void;
  onState(cb: (sessionId: string, state: string) => void): () => void;
  /** The session's cumulative cost in USD, if the agent reports it. */
  cost(sessionId: string): number | undefined;
  filesChanged(sessionId: string): number;
  lastReply(sessionId: string): string;
};

type Live = { run: Run; schedule: Schedule; timers: NodeJS.Timeout[]; approval?: NodeJS.Timeout; offState: () => void };

const STORE = { schema: 1, empty: (): Run[] => [] };
const sameDay = (a: Date, b: Date) => a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();

export class RunEngine extends EventEmitter {
  private runs: Run[];
  private readonly live = new Map<string, Live>();
  private readonly host: RunHost;
  private readonly costPollMs: number;
  private readonly minuteMs: number;
  private readonly file: string | null;

  constructor(o: { host: RunHost; costPollMs?: number; minuteMs?: number; /** null: keep runs in memory only */ file?: string | null }) {
    super();
    this.host = o.host;
    this.costPollMs = o.costPollMs ?? RUN_COST_POLL_MS;
    this.minuteMs = o.minuteMs ?? 60_000;
    this.file = o.file === undefined ? storePath(RUNS_FILE) : o.file;
    this.runs = this.file ? readStore(this.file, STORE) : [];
    let changed = false;
    for (const r of this.runs) {
      if (r.state === 'running') {
        Object.assign(r, { state: 'interrupted', endedAt: new Date().toISOString(), message: 'rc stopped while this run was going.' });
        changed = true;
      }
    }
    if (changed) this.save();
  }

  get(id: string): Run | undefined { return this.runs.find((r) => r.id === id); }

  list(o: { scheduleId?: string; limit?: number } = {}): Run[] {
    return this.runs.filter((r) => !o.scheduleId || r.scheduleId === o.scheduleId).slice(-(o.limit ?? RUNS_KEEP)).reverse();
  }

  active(): Run[] { return [...this.live.values()].map((l) => l.run); }

  /** Records a run that did not start (already running, limit reached, missed while asleep). */
  skip(s: Schedule, trigger: RunTrigger, message: string): Run {
    const now = new Date().toISOString();
    const run: Run = { id: randomUUID(), scheduleId: s.id, scheduleName: s.name, trigger, startedAt: now, endedAt: now, state: 'skipped', step: 0, steps: s.steps.map(() => ({ state: 'skipped' })), filesChanged: 0, message };
    this.add(run);
    return run;
  }

  /** Starts a run. Resolves as soon as it is recorded; progress arrives as 'change' events. */
  async execute(s: Schedule, trigger: RunTrigger, context?: string): Promise<Run> {
    const run: Run = {
      id: randomUUID(), scheduleId: s.id, scheduleName: s.name, trigger, startedAt: new Date().toISOString(),
      state: 'running', step: 0, steps: s.steps.map(() => ({ state: 'pending' })), filesChanged: 0,
    };
    this.add(run);
    const l: Live = { run, schedule: s, timers: [], offState: () => {} };
    this.live.set(run.id, l);
    const limit = setTimeout(() => this.stop(l, 'cancelled', `Stopped: reached the ${s.budget.maxMinutes}-minute limit.`), s.budget.maxMinutes * this.minuteMs);
    limit.unref?.();
    l.timers.push(limit);
    void this.drive(l, context);
    return structuredClone(run);
  }

  cancel(runId: string): void {
    const l = this.live.get(runId);
    if (l) this.stop(l, 'cancelled', 'Stopped by you.');
  }

  private async drive(l: Live, context?: string): Promise<void> {
    const { run, schedule: s } = l;
    try {
      const sid = await this.host.start({ cwd: s.cwd, cli: s.cli, model: s.model, askBefore: s.askBefore, worktree: s.worktree, title: s.name, schedule: { id: s.id, name: s.name, runId: run.id } });
      run.sessionId = sid;
      if (run.state !== 'running') { this.host.cancel(sid); this.changed(run); return; } // stopped while it was starting
      this.watch(l, sid);
      this.changed(run);
      let prev = '';
      let failed = false;
      for (let i = 0; i < s.steps.length; i++) {
        if (run.state !== 'running') break;
        const step = s.steps[i]!;
        run.step = i;
        run.steps[i]!.state = 'running';
        this.changed(run);
        let text = step.passSummary && i > 0 && prev ? `Result of the previous step:\n${prev}\n\n${step.prompt}` : step.prompt;
        if (i === 0 && context) text = `${context}\n\n${text}`;
        const result = await this.host.prompt(sid, text);
        if (run.state !== 'running') { run.steps[i]!.state = 'failed'; break; }
        prev = this.host.lastReply(sid).slice(0, RUN_SUMMARY_MAX);
        run.steps[i] = { state: result, ...(prev ? { summary: prev } : {}) };
        this.changed(run);
        if (result === 'failed') {
          failed = true;
          if (!step.continueOnFailure) {
            for (let j = i + 1; j < s.steps.length; j++) run.steps[j]!.state = 'skipped';
            break;
          }
        }
      }
      if (run.state === 'running') this.finish(l, failed ? 'failed' : 'done', failed ? 'A step did not finish.' : undefined);
    } catch (e) {
      if (run.state === 'running') this.finish(l, 'failed', (e as Error).message);
    }
  }

  private watch(l: Live, sid: string): void {
    const s = l.schedule;
    l.offState = this.host.onState((id, state) => {
      if (id !== sid) return;
      if (state === 'needs_you' && !l.approval) {
        l.approval = setTimeout(() => this.stop(l, 'needs_you', `Waited ${s.approvalTimeoutMin} minutes for an approval, so the run was cancelled. Open the session to continue it.`), s.approvalTimeoutMin * this.minuteMs);
        l.approval.unref?.();
      } else if (state !== 'needs_you' && l.approval) {
        clearTimeout(l.approval);
        l.approval = undefined;
      }
    });
    if (s.budget.maxCostUsd === undefined && s.budget.maxCostUsdPerDay === undefined) return;
    const poll = setInterval(() => {
      const cost = this.host.cost(sid);
      if (cost === undefined) return;
      l.run.costUsd = cost;
      if (s.budget.maxCostUsd !== undefined && cost > s.budget.maxCostUsd) {
        return this.stop(l, 'cancelled', `Stopped: cost reached the $${s.budget.maxCostUsd.toFixed(2)} limit for one run.`);
      }
      if (s.budget.maxCostUsdPerDay !== undefined) {
        const today = new Date();
        const earlier = this.runs.filter((r) => r.scheduleId === s.id && r.id !== l.run.id && sameDay(new Date(r.startedAt), today)).reduce((a, r) => a + (r.costUsd ?? 0), 0);
        if (earlier + cost > s.budget.maxCostUsdPerDay) this.stop(l, 'cancelled', `Stopped: this schedule reached its $${s.budget.maxCostUsdPerDay.toFixed(2)} limit for today.`);
      }
    }, this.costPollMs);
    poll.unref?.();
    l.timers.push(poll);
  }

  /** Ends a live run early and cancels the agent's turn. */
  private stop(l: Live, state: RunState, message: string): void {
    if (l.run.state !== 'running') return;
    this.finish(l, state, message);
    if (l.run.sessionId) this.host.cancel(l.run.sessionId);
  }

  private finish(l: Live, state: RunState, message?: string): void {
    const { run } = l;
    l.timers.forEach((t) => clearTimeout(t));
    if (l.approval) clearTimeout(l.approval);
    l.offState();
    this.live.delete(run.id);
    run.state = state;
    run.endedAt = new Date().toISOString();
    if (message) run.message = message;
    for (const st of run.steps) if (st.state === 'running' || (st.state === 'pending' && state !== 'done')) st.state = st.state === 'running' ? 'failed' : 'skipped';
    if (run.sessionId) {
      run.filesChanged = this.host.filesChanged(run.sessionId);
      const cost = this.host.cost(run.sessionId);
      if (cost !== undefined) run.costUsd = cost;
    }
    this.changed(run);
  }

  private add(run: Run): void {
    this.runs.push(run);
    if (this.runs.length > RUNS_KEEP) this.runs = this.runs.filter((r) => r.state === 'running' || this.runs.indexOf(r) >= this.runs.length - RUNS_KEEP);
    this.changed(run);
  }

  private changed(run: Run): void {
    this.save();
    this.emit('change', structuredClone(run));
  }

  private save(): void {
    if (this.file) writeStore(this.file, STORE.schema, this.runs);
  }
}
