import type { AwakeMethod, AwakeStatus } from './types/index.ts';

/** One OS's way of keeping the computer awake (and, where allowed, awake with the lid closed). */
export interface AwakeBackend {
  method: AwakeMethod;
  /** Undo anything a crashed previous run left switched on. */
  recover(): Promise<void>;
  /** [lid] false = open-lid only: keep awake but leave lid-close sleep alone. */
  engage(lid?: boolean): Promise<{ holding: boolean; lidProtected: boolean }>;
  release(): Promise<void>;
}

/** Keeps the computer awake while sessions are active. Calls are serialised; each reconciles to the latest wish. */
export class Awake {
  private readonly backend: AwakeBackend | null;
  private want = false;
  private engaged = false;
  private state = { holding: false, lidProtected: false };
  private queue: Promise<void> = Promise.resolve();
  private lid: boolean;

  constructor(backend: AwakeBackend | null, o: { lid?: boolean } = {}) {
    this.backend = backend;
    this.lid = o.lid ?? true;
  }

  /** Close-lid protection on/off. Applied right away if the computer is being kept awake. */
  setLid(on: boolean): Promise<void> {
    this.queue = this.queue.then(async () => {
      if (this.lid === on) return;
      this.lid = on;
      if (this.engaged && this.backend) {
        await this.backend.release().catch(() => {});
        this.state = await this.backend.engage(on).catch(() => ({ holding: false, lidProtected: false }));
      }
    }).catch(() => {});
    return this.queue;
  }

  async init(): Promise<void> {
    await this.backend?.recover().catch(() => {});
  }

  set(active: boolean): Promise<void> {
    this.want = active;
    this.queue = this.queue.then(() => this.reconcile()).catch(() => {});
    return this.queue;
  }

  private async reconcile(): Promise<void> {
    const b = this.backend;
    if (!b) return;
    if (this.want && !this.engaged) {
      this.engaged = true;
      this.state = await b.engage(this.lid).catch(() => ({ holding: false, lidProtected: false }));
    } else if (!this.want && this.engaged) {
      this.engaged = false;
      await b.release().catch(() => {});
      this.state = { holding: false, lidProtected: false };
    }
  }

  status(): AwakeStatus {
    return { ...this.state, lidWanted: this.lid, method: this.backend?.method ?? null };
  }
}
