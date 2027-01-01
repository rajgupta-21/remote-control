import type { BrowserContext, CDPSession, Page } from 'playwright-core';

export type LiveOpts = { quality: number; width: number; gapMs: number };
/** What the phone needs to know about a picture. [mark]: where the agent clicked, as a share of the picture. */
export type PictureFacts = { n: number; w: number; h: number; mark?: { x: number; y: number; n: number } };
export const PICTURE_MAX = 64 * 1024;
/** A phone page at full size. Wider pages are sent smaller, so every picture costs about the same. */
const FULL_WIDTH = 412, AREA_MAX = 412 * 900;

/**
 * The live picture: off until start(). One picture is on its way at a time. Chrome keeps at most 3 unconfirmed pictures and
 * DROPS later ones, also the last state of the page. So when the page changed while a picture was on its way, the screencast
 * is started again, which gives the page as it is now (about 6 ms). When nothing changed we confirm and wait.
 */
export class Live {
  /** The last picture's geometry: turns a point on the picture into a point on the page. */
  view = { w: 412, h: 800, scale: 1 };
  private readonly ctx: BrowserContext;
  private readonly deliver: (jpeg: Buffer, f: PictureFacts) => Promise<LiveOpts>;
  private opts: LiveOpts = { quality: 40, width: 412, gapMs: 200 };
  private on = false;
  private page?: Page;
  private cdp?: CDPSession;
  private gen = 0;
  private busy = false;
  private changed = false;
  private unacked: number[] = [];
  private prev?: Buffer;
  private n = 0;
  private mark?: PictureFacts['mark'];
  private marks = 0;

  /** [deliver] ends when the phone has the picture, and says how the next one should be. */
  constructor(ctx: BrowserContext, deliver: (jpeg: Buffer, f: PictureFacts) => Promise<LiveOpts>) { this.ctx = ctx; this.deliver = deliver; }

  async start(page: Page, o: LiveOpts): Promise<void> { this.opts = o; this.on = true; this.prev = undefined; await this.attach(page); }
  async stop(): Promise<void> { this.on = false; this.mark = undefined; await this.detach(); }
  /** The page has another size now: the picture's size follows. */
  async resized(): Promise<void> { if (this.on && this.cdp) { this.prev = undefined; if (this.busy) this.changed = true; else await this.again(this.cdp, this.gen); } }
  /** The agent moved to another tab. */
  async follow(page: Page): Promise<void> { if (this.on && page !== this.page) { this.prev = undefined; await this.attach(page); } }
  /** Show where the agent acts, also when the page itself doesn't change. */
  async point(x: number, y: number): Promise<void> {
    this.mark = { x: (x * this.view.scale) / this.view.w, y: (y * this.view.scale) / this.view.h, n: ++this.marks };
    if (!this.on || !this.cdp) return;
    this.prev = undefined;
    if (this.busy) { this.changed = true; return; }
    await this.again(this.cdp, this.gen);
  }

  private async detach(): Promise<void> {
    const c = this.cdp;
    this.cdp = undefined; this.page = undefined; this.gen++;
    if (c) { await c.send('Page.stopScreencast').catch(() => {}); await c.detach().catch(() => {}); }
  }
  private async attach(page: Page): Promise<void> {
    await this.detach();
    const gen = this.gen, c = await this.ctx.newCDPSession(page);
    if (gen !== this.gen) return void c.detach().catch(() => {});
    this.cdp = c; this.page = page; this.busy = false; this.unacked = [];
    c.on('Page.screencastFrame', (f: any) => void this.frame(c, gen, f));
    await this.begin(c);
  }
  private begin(c: CDPSession) {
    const v = this.page?.viewportSize() ?? { width: FULL_WIDTH, height: 800 };
    const f = Math.min(1, Math.sqrt(AREA_MAX / (v.width * v.height))) * (this.opts.width / FULL_WIDTH);
    return c.send('Page.startScreencast', { format: 'jpeg', quality: this.opts.quality, maxWidth: Math.round(v.width * f), maxHeight: Math.round(v.height * f) });
  }
  private async again(c: CDPSession, gen: number): Promise<void> {
    this.unacked = [];
    await c.send('Page.stopScreencast').catch(() => {});
    if (gen === this.gen) await this.begin(c).catch(() => {});
  }
  private async frame(c: CDPSession, gen: number, f: any): Promise<void> {
    if (gen !== this.gen) return;
    this.unacked.push(f.sessionId);
    if (this.busy) { this.changed = true; return; }
    const jpeg = Buffer.from(f.data, 'base64');
    if (this.prev?.equals(jpeg)) return this.ack(c);
    this.busy = true; this.changed = false;
    if (jpeg.length > PICTURE_MAX) { // too heavy for one message: the same page again, lighter
      this.opts = { ...this.opts, quality: Math.max(10, Math.floor(this.opts.quality / 2)), width: this.opts.quality <= 20 ? Math.floor(this.opts.width * 0.7) : this.opts.width };
      this.busy = false;
      return this.again(c, gen);
    }
    this.prev = jpeg;
    const m = f.metadata;
    this.view = { w: m.deviceWidth, h: m.deviceHeight, scale: m.pageScaleFactor || 1 };
    const at = Date.now(), before = this.opts;
    try { this.opts = await this.deliver(jpeg, { n: ++this.n, w: m.deviceWidth, h: m.deviceHeight, ...(this.mark ? { mark: this.mark } : {}) }); } catch { /* the phone is gone; stop() follows */ }
    const wait = at + this.opts.gapMs - Date.now();
    if (wait > 0) await new Promise((r) => setTimeout(r, wait));
    if (gen !== this.gen) return;
    this.busy = false;
    if (this.changed || before.quality !== this.opts.quality || before.width !== this.opts.width) {
      if (before.width !== this.opts.width) this.prev = undefined;
      return this.again(c, gen);
    }
    this.ack(c);
  }
  private ack(c: CDPSession): void { for (const sessionId of this.unacked.splice(0)) c.send('Page.screencastFrameAck', { sessionId }).catch(() => {}); }
}
