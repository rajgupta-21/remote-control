import { REQUEST_ID_KEEP_MS } from './constants/index.ts';

const MAX = 500;

/** Runs an action once per id. A repeat (also while the first is still running) gets the same answer. A failed action can be tried again. */
export class Once {
  private readonly done = new Map<string, { at: number; result: Promise<unknown> }>();
  private readonly now: () => number;
  constructor(now: () => number = Date.now) { this.now = now; }

  run<T>(id: unknown, action: () => Promise<T>): Promise<T> {
    if (typeof id !== 'string' || !id || id.length > 100) return action();
    for (const [k, v] of this.done) { if (this.now() - v.at < REQUEST_ID_KEEP_MS && this.done.size <= MAX) break; this.done.delete(k); } // oldest first
    const before = this.done.get(id);
    if (before) return before.result as Promise<T>;
    const result = action();
    this.done.set(id, { at: this.now(), result });
    result.catch(() => this.done.delete(id));
    return result;
  }
}
