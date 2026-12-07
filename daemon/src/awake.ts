import type { AwakeMethod, AwakeStatus, LidReason } from './types/index.ts';

export type EngageResult = { holding: boolean; lidProtected: boolean; /** why the lid isn't protected, in plain words */ detail?: string };

/** One OS's way of keeping the computer awake (and, where allowed, awake with the lid closed). */
export interface AwakeBackend {
  method: AwakeMethod;
  /** Undo anything a crashed previous run left switched on. */
  recover(): Promise<void>;
  /** [lid] false = open-lid only: keep awake but leave lid-close sleep alone. */
  engage(lid?: boolean): Promise<EngageResult>;
  release(): Promise<void>;
}

const NOTHING: EngageResult = { holding: false, lidProtected: false };

/**
 * Keeps the computer awake. Two modes, chosen by the close-lid switch:
 * - switch on: always engaged with lid protection while the daemon runs, so the phone can reach it at any time;
 * - switch off: engaged without the lid, only while an agent is working.
 * Calls are serialised; each one reconciles the backend with the latest wish.
 */
export class Awake {
  private readonly backend: AwakeBackend | null;
  private active = false;
  private lid: boolean;
  /** what the backend currently holds: null = released, else the lid mode it was engaged with */
  private engagedLid: boolean | null = null;
  private state: EngageResult = NOTHING;
  private queue: Promise<void> = Promise.resolve();
  private stopped = false;

  constructor(backend: AwakeBackend | null, o: { lid?: boolean } = {}) {
    this.backend = backend;
    this.lid = o.lid ?? true;
  }

  /** Recover leftovers from a crash, then engage right away if the lid switch is on. */
  init(): Promise<void> {
    return this.enqueue(async () => {
      await this.backend?.recover().catch(() => {});
      await this.reconcile();
    });
  }

  /** Close-lid protection on/off. Takes effect at once. */
  setLid(on: boolean): Promise<void> {
    this.lid = on;
    return this.enqueue(() => this.reconcile());
  }

  /** Whether an agent is working right now. */
  set(active: boolean): Promise<void> {
    this.active = active;
    return this.enqueue(() => this.reconcile());
  }

  /** Daemon exit: release whatever is held (restoring the lid setting) and ignore later wishes. */
  shutdown(): Promise<void> {
    this.stopped = true;
    return this.enqueue(() => this.reconcile());
  }

  private enqueue(f: () => Promise<void>): Promise<void> {
    this.queue = this.queue.then(f).catch(() => {});
    return this.queue;
  }

  private async reconcile(): Promise<void> {
    const b = this.backend;
    if (!b) return;
    const want = !this.stopped && (this.lid || this.active) ? this.lid : null;
    if (want === this.engagedLid) return;
    if (this.engagedLid !== null) {
      await b.release().catch(() => {});
      this.engagedLid = null;
      this.state = NOTHING;
    }
    if (want !== null) {
      this.engagedLid = want;
      this.state = await b.engage(want).catch((e) => ({ ...NOTHING, detail: `Couldn't keep awake: ${e?.message ?? e}` }));
    }
  }

  private reason(): { reason: LidReason; detail?: string } {
    if (!this.lid) return { reason: 'off' };
    if (!this.backend) return { reason: 'refused', detail: "Keeping awake isn't supported on this computer" };
    if (this.engagedLid === null) return { reason: 'idle' };
    if (this.state.lidProtected) return { reason: 'protected' };
    return { reason: 'refused', ...(this.state.detail ? { detail: this.state.detail } : {}) };
  }

  status(): AwakeStatus {
    return { holding: this.state.holding, lidProtected: this.state.lidProtected, lidWanted: this.lid, method: this.backend?.method ?? null, ...this.reason() };
  }
}
