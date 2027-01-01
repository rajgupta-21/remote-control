import type { BrowserContext, CDPSession, Page } from 'playwright-core';

export type LiveOpts = { quality: number; width: number; gapMs: number };
/** What the phone needs to know about a picture. [mark]: where the agent clicked, as a share of the picture. */
export type PictureFacts = { n: number; w: number; h: number; mark?: { x: number; y: number; n: number } };
export const PICTURE_MAX = 64 * 1024;
/** A phone page at full size. Wider pages are sent smaller, so every picture costs about the same. */
const FULL_WIDTH = 412, AREA_MAX = 412 * 900;
/**
 * The sharp picture. The screencast is always in CSS pixels (412 px wide), which a 1080 px phone stretches 2.6 times: soft text.
 * When the page has been still for a moment, one picture at twice the size follows (824 x 1600, about 90 KB for text). Chrome
 * draws it at that size for the shot alone (the page keeps density 1), so the text is really sharp, not enlarged.
 * It is bigger than PICTURE_MAX, but it is sent once per stop, while nothing else of the picture is on its way.
 */
export const SHARP_MAX = 160 * 1024;
const SHARP_AREA = 824 * 1600, SHARP_SCALE = 2;
/** How long the page must be still first. Longer after a sharp picture was replaced at once (a blinking caret, a slow animation): otherwise sharp and soft take turns. */
const SHARP_AFTER_MS = 400, SHARP_AFTER_RESTLESS_MS = 2_000, RESTLESS_WITHIN_MS = 1_000;
/** A shot's own drawing can arrive after the shot, when the computer is busy. Frames are ignored this long after it, then checked once. */
const SHOT_GRACE_MS = 300;
/** Chrome sometimes never answers a shot (while the page is resized or replaced). The live view doesn't wait longer than this. */
const SHOT_MAX_MS = 2_000, SHARP_SHOT_MAX_MS = 3_000;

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
  /** The sharp picture waits for this timer; every new picture of the page stops it. */
  private sharpTimer?: NodeJS.Timeout;
  private sharpAt = 0;
  private stillMs = SHARP_AFTER_MS;
  /** While a shot of the page is taken, and a moment after: Chrome then sends frames of the page at the shot's size, which are not changes. */
  private shooting = 0;
  private quietUntil = 0;
  /** Frames were ignored: once the quiet time is over, the screencast starts again to see whether the page really changed. */
  private missed = false;
  private recheck?: NodeJS.Timeout;
  /** The picture on the phone is the sharp one; a still frame then needs nothing more. */
  private sharpShown = false;

  /** [deliver] ends when the phone has the picture, and says how the next one should be. */
  constructor(ctx: BrowserContext, deliver: (jpeg: Buffer, f: PictureFacts) => Promise<LiveOpts>) { this.ctx = ctx; this.deliver = deliver; }

  async start(page: Page, o: LiveOpts): Promise<void> { this.opts = o; this.on = true; this.prev = undefined; await this.attach(page); }
  async stop(): Promise<void> { this.on = false; this.mark = undefined; await this.detach(); }
  /**
   * Takes a shot of the page (the step history's small picture) without the live view taking it for a change. A shot with a
   * scaled clip makes Chrome draw the page once at that size, and the screencast sends that drawing too.
   */
  async shot<T>(take: () => Promise<T>): Promise<T> {
    this.shooting++;
    let over = false;
    const end = () => {
      if (over) return;
      over = true;
      this.shooting--;
      this.quietUntil = Date.now() + SHOT_GRACE_MS;
      clearTimeout(this.recheck);
      const gen = this.gen;
      this.recheck = setTimeout(() => this.checkAfterShot(gen), SHOT_GRACE_MS + 10);
    };
    const limit = setTimeout(end, SHOT_MAX_MS); // a shot that never ends must not freeze the live view
    try { return await take(); } finally { clearTimeout(limit); end(); }
  }
  /**
   * Chrome's frames during the quiet time were not sent. Start the screencast again: its first frame is the page as it is now,
   * which is skipped when it is the same as the picture on the phone, and sent when the page really changed meanwhile.
   */
  private checkAfterShot(gen: number): void {
    this.recheck = undefined;
    if (!this.missed || gen !== this.gen || !this.on || !this.cdp || this.shooting) return; // another shot still runs: its end checks again
    this.missed = false;
    if (this.busy) { this.changed = true; return; }
    void this.again(this.cdp, gen);
  }
  /** Arms the sharp picture, unless it is already on the phone or on its way. */
  private arm(c: CDPSession, gen: number): void {
    if (this.sharpShown || this.sharpTimer || this.busy) return;
    this.sharpTimer = setTimeout(() => void this.sharp(c, gen), this.stillMs);
  }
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
    this.unsharp();
    clearTimeout(this.recheck); this.recheck = undefined; this.missed = false; this.sharpShown = false;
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
    this.unsharp();
    this.unacked = [];
    await c.send('Page.stopScreencast').catch(() => {});
    if (gen === this.gen) await this.begin(c).catch(() => {});
  }
  private async frame(c: CDPSession, gen: number, f: any): Promise<void> {
    if (gen !== this.gen) return;
    if (this.shooting || Date.now() < this.quietUntil) { // perhaps the shot's own drawing: checked once the quiet time is over
      this.missed = true;
      // Watching that starts in the quiet time has no check waiting, and a still page sends no second frame.
      if (!this.shooting && !this.recheck) this.recheck = setTimeout(() => this.checkAfterShot(gen), this.quietUntil - Date.now() + 10);
      return void c.send('Page.screencastFrameAck', { sessionId: f.sessionId }).catch(() => {});
    }
    this.unacked.push(f.sessionId);
    const jpeg = Buffer.from(f.data, 'base64');
    if (this.busy) { if (!this.prev?.equals(jpeg)) this.changed = true; return; }
    if (this.prev?.equals(jpeg)) { this.ack(c); return this.arm(c, gen); } // after a shot Chrome sends the page as it was: no change
    this.unsharp();
    if (Date.now() - this.sharpAt < RESTLESS_WITHIN_MS) this.stillMs = SHARP_AFTER_RESTLESS_MS;
    this.busy = true; this.changed = false;
    if (jpeg.length > PICTURE_MAX) { // too heavy for one message: the same page again, lighter
      this.opts = { ...this.opts, quality: Math.max(10, Math.floor(this.opts.quality / 2)), width: this.opts.quality <= 20 ? Math.floor(this.opts.width * 0.7) : this.opts.width };
      this.busy = false;
      return this.again(c, gen);
    }
    this.prev = jpeg; this.sharpShown = false;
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
    this.arm(c, gen);
  }
  private unsharp(): void { clearTimeout(this.sharpTimer); this.sharpTimer = undefined; }

  /** The page has been still: the same picture again, sharp. Not on a very slow connection (the small level), where it would take seconds. */
  private async sharp(c: CDPSession, gen: number): Promise<void> {
    this.sharpTimer = undefined;
    if (!this.on || gen !== this.gen || this.busy || !this.prev) return;
    this.sharpShown = true; // one try per still page, also when it fails: a failed try must not repeat itself
    if (this.opts.width < FULL_WIDTH) return;
    this.busy = true;
    const facts: PictureFacts = { n: ++this.n, w: this.view.w, h: this.view.h, ...(this.mark ? { mark: this.mark } : {}) }; // the soft picture's shape: taps land the same
    let jpeg: Buffer | undefined;
    try {
      let timer: NodeJS.Timeout | undefined;
      const late = new Promise<undefined>((r) => { timer = setTimeout(() => r(undefined), SHARP_SHOT_MAX_MS); });
      jpeg = await Promise.race([late, this.shot(async () => {
        const v = ((await c.send('Page.getLayoutMetrics')) as any).cssVisualViewport;
        const scale = Math.min(SHARP_SCALE, Math.sqrt(SHARP_AREA / (v.clientWidth * v.clientHeight)));
        for (const quality of [...new Set([Math.max(this.opts.quality, 20), 20])]) {
          const r = await c.send('Page.captureScreenshot', { format: 'jpeg', quality, clip: { x: v.pageX, y: v.pageY, width: v.clientWidth, height: v.clientHeight, scale } });
          const b = Buffer.from(r.data, 'base64');
          if (b.length <= SHARP_MAX) return b;
        }
        return undefined; // too heavy even at the lowest quality: the soft picture stays
      })]).finally(() => clearTimeout(timer));
    } catch { /* the page went away; the soft picture stays */ }
    if (gen !== this.gen) return;
    if (!jpeg || !this.on) { // no sharp picture (the page moved on, or it was too heavy): a change seen meanwhile must still be sent
      this.busy = false;
      if (this.on && this.changed) return this.again(c, gen);
      return;
    }
    this.sharpAt = Date.now(); this.stillMs = SHARP_AFTER_MS;
    const before = this.opts;
    try { this.opts = await this.deliver(jpeg, facts); } catch { /* the phone is gone; stop() follows */ }
    if (gen !== this.gen) return;
    this.busy = false;
    // A change while it was on its way, or the connection got slower: the screencast starts again, which sends the page as it is now.
    if (this.changed || before.quality !== this.opts.quality || before.width !== this.opts.width) return this.again(c, gen);
    this.ack(c);
  }
  private ack(c: CDPSession): void { for (const sessionId of this.unacked.splice(0)) c.send('Page.screencastFrameAck', { sessionId }).catch(() => {}); }
}
