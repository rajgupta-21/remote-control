import { fork, type ChildProcess } from 'node:child_process';
import { mkdirSync, rmSync } from 'node:fs';
import { join } from 'node:path';

import { BROWSER_APPROVAL_MS, BROWSER_IDLE_MS, BROWSER_STEPS_KEEP, BROWSER_WAIT_IDLE_MS } from '../constants/index.ts';
import { BadRequest, ConflictError, NotFound, Unsupported } from '../errors.ts';
import type { LiveOpts, PictureFacts } from './live.ts';
import { pressed, siteOf, verdict, type Args, type Target } from './rules.ts';

/** The state the phone shows, sent whole with every change (session event `browser`, feature `browser`). */
export type BrowserView = {
  open: boolean; /** who acts */ control: 'agent' | 'you'; site: string; title: string;
  step?: { n: number; text: string; at: number };
  /** why the agent wants the person here */ ask?: string;
  /** the page's own question while the person is in control; [choice]: it can be refused */ dialog?: { text: string; choice: boolean };
  /** why it closed, when that was not planned */ why?: string;
};
export type Viewer = { send(facts: PictureFacts, jpeg: Uint8Array): void };
export type Reply = { text: string; image?: string };
type Deps = {
  /** rc's folder: the profile (logins) and a temp folder live in `browser/` below it */
  home: string;
  /** rc's own ports: never opened */
  ports: () => number[];
  event(sessionId: string, e: object): void;
  /** Shows an approval on the phone. */
  approve(sessionId: string, title: string, detail: string, timeoutMs: number): { answer: Promise<boolean>; cancel(): void };
  /** The agent's next turn, as if the person had written it. */
  prompt(sessionId: string, text: string): void;
  busy(sessionId: string): boolean;
  notify(sessionId: string, text: string): void;
  /** how to install Chromium, for the message when it is missing */
  setupCommand: string;
  log?: (line: string) => void;
};

const PERSON_HAS_IT = 'The person has control of the browser now. Do not use browser tools. End your turn with a short message; you will get a new message when they hand the browser back.';
export const HANDED_BACK = 'I am done in the browser. Take a new snapshot and continue from the page as it is now.';
/** By how long a picture needs to the phone and back. */
const LEVELS: { upToMs: number; o: LiveOpts }[] = [
  { upToMs: 350, o: { quality: 40, width: 412, gapMs: 200 } },
  { upToMs: 1_200, o: { quality: 20, width: 412, gapMs: 500 } },
  { upToMs: Infinity, o: { quality: 20, width: 288, gapMs: 1_000 } },
];

type Open = {
  owner: string; child: ChildProcess; view: BrowserView; steps: { n: number; text: string; at: number; pic?: string }[];
  waiting: Map<number, { ok: (v: any) => void; no: (e: Error) => void }>; ids: number; queue: Promise<unknown>;
  viewer: Viewer | null; sentAt: number; level: number; got: (() => void) | null;
  approval: { cancel(): void } | null; /** the agent was sent away, so it has to be called back */ sentAway: boolean;
  lastUse: number; closing: boolean;
  /** Set while it closes: everyone who closes it waits for the same end. */
  over?: Promise<void>;
};

/** One browser at a time, for one session. It is hidden; the phone sees it only while it watches. */
export class BrowserManager {
  private readonly d: Deps;
  private b: Open | null = null;
  private starting: Promise<Open> | null = null;
  private readonly sweeper: NodeJS.Timeout;

  constructor(d: Deps) {
    this.d = d;
    this.sweeper = setInterval(() => this.sweep(), 30_000);
    this.sweeper.unref();
  }

  private sweep(): void {
    const b = this.b;
    if (!b || b.viewer || b.approval) return;
    if (Date.now() - b.lastUse > (b.view.control === 'you' || b.view.ask ? BROWSER_WAIT_IDLE_MS : BROWSER_IDLE_MS)) void this.close(b);
  }

  // ---- the agent's side ----
  async tool(sessionId: string, name: string, args: Args): Promise<Reply> {
    let b = this.b;
    if (b && b.owner !== sessionId) {
      if (b.viewer || b.view.control === 'you' || b.view.ask || this.d.busy(b.owner)) return { text: 'Another rc session is using the browser. Only one can at a time. Tell the user, and try again later.' };
      await this.close(b);
      b = null;
    }
    if (!b) {
      if (name !== 'browser_open') return { text: 'No browser is open. Use browser_open first.' };
      try { b = await this.start(sessionId); } catch (e) { return { text: (e as Error).message }; }
    }
    if (b.owner !== sessionId) return { text: 'Another rc session has just opened the browser. Try again later.' };
    const mine = b;
    // One at a time: two clicks in parallel would race each other on the page.
    const run = mine.queue.then(async (): Promise<Reply> => {
      if (mine !== this.b) return { text: 'The browser was closed. Use browser_open to start again.' };
      if (mine.view.control === 'you' || mine.view.ask) { mine.sentAway = true; return { text: PERSON_HAS_IT }; }
      mine.lastUse = Date.now();
      try {
        const r = await this.call<Reply>(mine, 'tool', { name, args });
        void this.thumb(mine);
        return r;
      } catch (e) { return { text: `The browser stopped: ${(e as Error).message}. Use browser_open to start again.` }; } finally { mine.lastUse = Date.now(); }
    });
    mine.queue = run.catch(() => {});
    return run;
  }

  /** The agent needs a person: a login, a code, a payment. */
  askPerson(sessionId: string, reason: string): Reply {
    const b = this.b;
    if (!b || b.owner !== sessionId) return { text: 'No browser is open. Use browser_open first.' };
    const text = reason.replace(/\s+/g, ' ').trim().slice(0, 200) || 'Something only you can do';
    b.view.ask = text;
    b.sentAway = true;
    b.lastUse = Date.now();
    this.changed(b);
    this.d.notify(sessionId, text);
    return { text: 'The person was asked on their phone. End your turn now with a short message; you will get a new message when they hand the browser back.' };
  }

  private async gate(b: Open, m: { tool: string; args: Args; target?: Target; url: string }): Promise<{ allow: true } | { allow: false; why: string }> {
    if (b.view.control === 'you') { b.sentAway = true; return { allow: false, why: PERSON_HAS_IT }; }
    const v = verdict(m.tool, m.args, m.target);
    if (v === 'go') return { allow: true };
    const button = pressed(m.tool, m.args, m.target).replace(/\s+/g, ' ').trim().slice(0, 80), site = siteOf(m.url);
    if (v === 'person') return { allow: false, why: `Not done: “${button}” pays for something, and only the person may press it. Check that everything is filled in, then use browser_ask_person and say what they should press.` };
    const a = this.d.approve(b.owner, `Press “${button}” on ${site}`, `“${button}”\non ${site}`, BROWSER_APPROVAL_MS);
    b.approval = a;
    const ok = await a.answer;
    b.approval = null;
    b.lastUse = Date.now();
    if (ok) return { allow: true };
    if ((b.view.control as string) === 'you') { b.sentAway = true; return { allow: false, why: PERSON_HAS_IT }; }
    return { allow: false, why: `The person did not allow pressing “${button}”. Do not try it another way. Ask them what to do instead.` };
  }

  // ---- the phone's side ----
  private mine(sessionId: string): Open {
    if (!this.b || this.b.owner !== sessionId) throw new ConflictError('The browser is closed.');
    return this.b;
  }
  view(sessionId: string): BrowserView | null { return this.b?.owner === sessionId ? this.b.view : null; }

  /** [ratio]: width / height of the phone's view. */
  async watch(sessionId: string, viewer: Viewer, ratio?: unknown): Promise<void> {
    const b = this.mine(sessionId);
    b.viewer = viewer;
    b.level = 0;
    b.got?.();
    await this.call(b, 'watch', { on: true, opts: LEVELS[0]!.o, ratio: BrowserManager.ratio(ratio) });
  }
  /** The phone was turned while it watches. */
  async fit(viewer: Viewer, ratio: unknown): Promise<void> {
    const r = BrowserManager.ratio(ratio);
    if (this.b?.viewer === viewer && r) await this.call(this.b, 'fit', { ratio: r });
  }
  private static ratio(v: unknown): number | undefined { return typeof v === 'number' && v > 0.2 && v < 5 ? v : undefined; }
  async unwatch(viewer: Viewer): Promise<void> {
    const b = this.b;
    if (!b || b.viewer !== viewer) return;
    b.viewer = null;
    b.got?.();
    b.lastUse = Date.now();
    await this.call(b, 'watch', { on: false }).catch(() => {});
  }
  /** The phone has the picture: only now the next one is sent. */
  got(viewer: Viewer): void { if (this.b?.viewer === viewer) this.b.got?.(); }

  private picture(b: Open, jpeg: Uint8Array, facts: PictureFacts): Promise<LiveOpts> {
    if (!b.viewer) return Promise.resolve(LEVELS[b.level]!.o);
    b.sentAt = Date.now();
    b.viewer.send(facts, jpeg);
    return new Promise((done) => {
      const end = () => {
        clearTimeout(t);
        b.got = null;
        const took = Date.now() - b.sentAt, want = LEVELS.findIndex((l) => took <= l.upToMs);
        b.level = want > b.level ? want : Math.max(want, b.level - (took < LEVELS[b.level - 1]?.upToMs! * 0.6 ? 1 : 0)); // down at once, up only when clearly faster
        done(LEVELS[b.level]!.o);
      };
      const t = setTimeout(end, 15_000); // a lost answer must not stop the view for good
      b.got = end;
    });
  }

  async control(sessionId: string, take: boolean): Promise<void> {
    const b = this.mine(sessionId);
    b.lastUse = Date.now();
    if (take) {
      b.view.control = 'you';
      await this.call(b, 'control', { person: true });
      b.approval?.cancel();
      return this.changed(b);
    }
    const wake = b.sentAway;
    b.view.control = 'agent';
    b.sentAway = false;
    delete b.view.ask;
    delete b.view.dialog;
    await this.call(b, 'control', { person: false });
    this.changed(b);
    if (wake) this.d.prompt(sessionId, HANDED_BACK);
  }

  async input(sessionId: string, m: any): Promise<object> {
    const b = this.mine(sessionId);
    if (b.view.control !== 'you') throw new ConflictError('Take over first.');
    const share = (v: unknown) => typeof v === 'number' && v >= 0 && v <= 1;
    const ok = m.kind === 'tap' ? share(m.x) && share(m.y)
      : m.kind === 'scroll' ? share(m.x) && share(m.y) && typeof m.pages === 'number' && Math.abs(m.pages) <= 5
      : m.kind === 'text' ? typeof m.text === 'string' && m.text.length > 0 && m.text.length <= 5_000
      : m.kind === 'key' ? ['Enter', 'Tab', 'Backspace', 'Escape', 'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight'].includes(m.key)
      : ['clear', 'back', 'reload', 'dialog'].includes(m.kind);
    if (!ok) throw new BadRequest('that input is not complete');
    b.lastUse = Date.now();
    if (m.kind === 'dialog') { delete b.view.dialog; this.changed(b); }
    const r = await this.call<any>(b, 'input', { kind: m.kind, x: m.x, y: m.y, pages: m.pages, text: m.text, key: m.key, ok: m.ok === true });
    return r.kind ? { field: r } : {};
  }

  /** The steps so far, newest last, each with a small picture. They live in memory only. */
  steps(sessionId: string): { n: number; text: string; at: number; pic?: string }[] { return this.b?.owner === sessionId ? this.b.steps : []; }

  async closeFor(sessionId: string): Promise<void> { if (this.b?.owner === sessionId) await this.close(this.b); }
  /** Removes every login, cookie and saved page. */
  async clear(): Promise<void> {
    if (this.b) await this.close(this.b);
    rmSync(join(this.d.home, 'browser', 'profile'), { recursive: true, force: true });
  }
  async stop(): Promise<void> { clearInterval(this.sweeper); await this.starting?.catch(() => {}); if (this.b) await this.close(this.b); }

  // ---- the helper process ----
  private start(owner: string): Promise<Open> { return this.starting ??= this.launch(owner).finally(() => { this.starting = null; }); }
  private async launch(owner: string): Promise<Open> {
    const dir = join(this.d.home, 'browser'), profile = join(dir, 'profile'), tmp = join(dir, 'tmp');
    rmSync(tmp, { recursive: true, force: true }); // left over from a crash; nothing else uses it
    for (const p of [profile, tmp]) mkdirSync(p, { recursive: true, mode: 0o700 });
    const child = fork(join(import.meta.dirname, 'helper.ts'), [], { serialization: 'advanced', stdio: ['ignore', 'ignore', 'ignore', 'ipc'], env: { ...process.env, TMPDIR: tmp, TMP: tmp, TEMP: tmp } });
    const b: Open = {
      owner, child, view: { open: true, control: 'agent', site: '', title: '' }, steps: [], waiting: new Map(), ids: 0, queue: Promise.resolve(),
      viewer: null, sentAt: 0, level: 0, got: null, approval: null, sentAway: false, lastUse: Date.now(), closing: false,
    };
    child.on('message', (m: any) => this.hear(b, m));
    child.on('exit', () => this.gone(b));
    child.on('error', () => this.gone(b));
    try {
      const r = await this.call<{ missing?: true }>(b, 'start', { profile, ports: this.d.ports() });
      if (r.missing) throw new Unsupported(`Chromium is not installed on this computer yet. Tell the user to run this once on the computer: ${this.d.setupCommand}`);
    } catch (e) {
      b.closing = true;
      child.kill('SIGKILL');
      if (e instanceof Unsupported) throw e;
      this.d.log?.(`[rc] browser: could not start: ${(e as Error).message}`);
      throw new Error(`The browser could not start on this computer: ${(e as Error).message}`);
    }
    this.b = b;
    this.changed(b);
    return b;
  }
  private call<T = object>(b: Open, fn: string, args: object): Promise<T> {
    return new Promise((ok, no) => {
      if (!b.child.connected) return no(new NotFound('The browser is closed.'));
      const id = ++b.ids;
      b.waiting.set(id, { ok, no });
      b.child.send({ id, fn, args }, (e) => { if (e && b.waiting.delete(id)) no(new NotFound('The browser is closed.')); });
    });
  }
  private hear(b: Open, m: any): void {
    if (m.id) { const w = b.waiting.get(m.id); b.waiting.delete(m.id); return m.ok ? w?.ok(m.value) : w?.no(new Error(m.error)); }
    const answer = (p: Promise<unknown>) => void p.then((value) => { if (b.child.connected) b.child.send({ ask: m.ask, value }, () => {}); });
    switch (m.t) {
      case 'gate': return answer(this.gate(b, m));
      case 'picture': return answer(this.picture(b, m.data, m.facts));
      case 'step': {
        const s = { n: (b.steps.at(-1)?.n ?? 0) + 1, text: String(m.text), at: Date.now() };
        b.steps.push(s);
        if (b.steps.length > BROWSER_STEPS_KEEP) b.steps.shift();
        b.view.step = s && { n: s.n, text: s.text, at: s.at };
        return this.changed(b);
      }
      case 'page': {
        const site = siteOf(m.url);
        if (site === b.view.site && m.title === b.view.title) return;
        b.view.site = site; b.view.title = String(m.title).slice(0, 120);
        return this.changed(b);
      }
      case 'dialog': b.view.dialog = { text: String(m.text), choice: m.choice === true }; return this.changed(b);
      case 'gone': return this.gone(b);
    }
  }
  private async thumb(b: Open): Promise<void> {
    const s = b.steps.at(-1);
    if (!s) return;
    try { s.pic = (await this.call<{ data: string }>(b, 'thumb', {})).data; } catch { /* no picture for this step */ }
  }
  private changed(b: Open): void { if (!b.closing) this.d.event(b.owner, { kind: 'browser', ...structuredClone(b.view) }); }
  private gone(b: Open): void {
    for (const w of b.waiting.values()) w.no(new NotFound('The browser is closed.'));
    b.waiting.clear();
    b.approval?.cancel();
    b.got?.();
    if (this.b !== b) return;
    this.b = null;
    const why = b.closing ? undefined : 'The browser stopped unexpectedly.';
    if (why) this.d.log?.('[rc] browser: stopped unexpectedly');
    b.closing = true;
    this.d.event(b.owner, { kind: 'browser', ...b.view, open: false, control: 'agent', ask: undefined, dialog: undefined, ...(why ? { why } : {}) });
  }
  private close(b: Open): Promise<void> { return b.over ??= this.shut(b); }
  private async shut(b: Open): Promise<void> {
    if (b.closing) return;
    b.closing = true;
    const over = new Promise<void>((r) => b.child.once('exit', () => r()));
    await this.call(b, 'close', {}).catch(() => {});
    if (b.child.connected) b.child.disconnect();
    const t = setTimeout(() => b.child.kill('SIGKILL'), 3_000);
    await over;
    clearTimeout(t);
    this.gone(b);
  }
}
