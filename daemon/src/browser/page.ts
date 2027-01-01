// The agent's browser tools on playwright-core's public API. Every action goes through [Gate] first.
import type { BrowserContext, Dialog, Frame, Locator, Page } from 'playwright-core';
import { SECRET_CSS, stepText, type Args, type Target } from './rules.ts';

export type Gate = (tool: string, args: Args, target: Target | undefined, url: string) => Promise<{ allow: true } | { allow: false; why: string }>;
export type Result = { text: string; image?: string };
/** The field the person's tap landed in. */
export type Field = { kind: 'none' | 'text' | 'secret'; label: string };
export type Hooks = {
  gate: Gate;
  step(text: string): void;
  page(p: Page): void;
  moved(): void;
  mark(x: number, y: number): void;
  /** The page asks something (alert / confirm / prompt). True: the phone will answer. */
  dialog(d: Dialog): boolean;
};
const PHONE = 412, DESKTOP = 1280;
const clamp = (v: number, lo: number, hi: number) => Math.round(Math.min(hi, Math.max(lo, v)));
/** The page's size. [ratio] is width / height of the phone's view, so the page fills it in portrait and in landscape. */
export function sizeFor(ratio: number, wide: boolean): { width: number; height: number } {
  if (wide) return { width: DESKTOP, height: clamp(DESKTOP / ratio, 600, 1600) };
  return ratio < 1 ? { width: PHONE, height: clamp(PHONE / ratio, 500, 1000) } : { width: clamp(PHONE * ratio, 600, 1100), height: PHONE };
}
const TYPED_SECRET_MIN = 4;

const describeEl = (el: Element, css: string): Target => {
  const e = el as HTMLInputElement, form = (e.form ?? el.closest?.('form')) as HTMLFormElement | null;
  const button = form?.querySelector('button:not([type=button]):not([type=reset]),input[type=submit],input[type=image]') as HTMLInputElement | null;
  const a = el.closest('a') as HTMLAnchorElement | null, b = el.closest('button') as HTMLButtonElement | null;
  const hit = (a ?? b ?? el) as HTMLInputElement;
  const text = (x: HTMLElement) => (x.getAttribute('aria-label') || (x as HTMLInputElement).labels?.[0]?.textContent || x.innerText || (['submit', 'button'].includes((x as HTMLInputElement).type) ? (x as HTMLInputElement).value : '') || x.getAttribute('placeholder') || x.getAttribute('title') || x.querySelector?.('img')?.alt || '').trim().slice(0, 120);
  return {
    tag: hit.tagName.toLowerCase(), type: hit.tagName === 'BUTTON' ? (form ? hit.type : 'button') : hit.getAttribute('type') ?? '', name: text(hit), href: a?.href ?? '', secret: el.matches(css),
    form: form ? form.action : '', method: form ? form.method.toLowerCase() : '', submits: button ? text(button) : '', card: !!form?.querySelector('[autocomplete*="cc-"]'),
  };
};

export class PageTools {
  page: Page;
  private readonly ctx: BrowserContext;
  private readonly h: Hooks;
  private readonly blocked: (url: string) => boolean;
  private readonly secrets = new Set<string>();
  private ratio = 412 / 800;
  private wide = false;
  /** What the page said in a dialog, for the agent's next look. */
  private said: string[] = [];

  constructor(ctx: BrowserContext, h: Hooks, blocked: (url: string) => boolean) {
    this.ctx = ctx; this.h = h; this.blocked = blocked;
    this.page = ctx.pages()[0]!;
    ctx.pages().forEach((p) => this.watch(p));
    ctx.on('page', (p) => { this.watch(p); this.use(p); }); // a new tab becomes the agent's tab
  }
  private watch(p: Page): void {
    p.on('close', () => { if (p === this.page) this.use(this.ctx.pages().at(-1)); });
    p.on('framenavigated', (f: Frame) => {
      if (f !== p.mainFrame()) return;
      if (this.blocked(p.url())) return void p.goto('about:blank').catch(() => {}); // a link or redirect into rc itself
      if (p === this.page) this.h.moved();
    });
    p.on('dialog', (d) => {
      this.said.push(`The page showed a message: “${d.message().slice(0, 300)}”`);
      if (!this.h.dialog(d)) { this.said.push('It was closed without agreeing.'); void d.dismiss().catch(() => {}); }
    });
  }
  private use(p?: Page): void { if (p) { this.page = p; this.h.page(p); } }
  /** The phone's view has another shape (turned, or another phone), or the agent wants the desktop page. */
  async fit(o: { ratio?: number; wide?: boolean }): Promise<void> {
    this.ratio = o.ratio ?? this.ratio; this.wide = o.wide ?? this.wide;
    const want = sizeFor(this.ratio, this.wide), now = this.page.viewportSize();
    if (now?.width !== want.width || now.height !== want.height) await this.page.setViewportSize(want);
  }

  // ---- what the person typed stays theirs ----
  private frames<T>(fn: (css: string) => T): Promise<(T | null)[]> { return Promise.all(this.page.frames().map((f) => f.evaluate(fn as any, SECRET_CSS).catch(() => null) as Promise<T | null>)); }
  /** The field that has the cursor now. */
  async field(): Promise<Field> {
    const all = await this.frames((css) => {
      const e = document.activeElement as HTMLInputElement | null;
      if (!e || e.tagName === 'IFRAME' || !e.matches('input:not([type=button]):not([type=submit]):not([type=checkbox]):not([type=radio]),textarea,[contenteditable=""],[contenteditable=true]')) return null;
      const label = (e.getAttribute('aria-label') || e.labels?.[0]?.textContent || e.placeholder || '').trim().slice(0, 60);
      const secret = (e.matches(css) && !e.hasAttribute('data-rc-hidden')) || e.hasAttribute('data-rc-secret') || /pass(word|code)?\b|otp|one.?time|cvv|cvc|\bpin\b|security code|card number/i.test([e.name, e.id, label].join(' '));
      return { kind: secret ? 'secret' as const : 'text' as const, label };
    });
    return all.find((x) => x) ?? { kind: 'none', label: '' };
  }
  /** Puts the person's text in the field. First the field is marked, so the agent never sees its content, also if the page changes the field's type. */
  async typeForPerson(text: string): Promise<Field> {
    const f = await this.field();
    if (f.kind === 'none') return f;
    if (f.kind === 'secret' && text.length >= TYPED_SECRET_MIN) this.secrets.add(text);
    await this.frames(() => {
      const e = document.activeElement;
      if (e?.matches('input,textarea,[contenteditable]')) { if (e.matches('[type=password]')) e.setAttribute('data-rc-secret', ''); e.setAttribute('data-rc-hidden', ''); }
    });
    await this.page.keyboard.insertText(text);
    return f;
  }
  /** Removes typed secrets from any text on its way to the agent, also in the forms an address or JSON gives them. */
  clean(t: string): string {
    for (const s of this.secrets) for (const v of new Set([s, encodeURIComponent(s), encodeURIComponent(s).replaceAll('%20', '+'), JSON.stringify(s).slice(1, -1)])) t = t.replaceAll(v, '[hidden]');
    return t;
  }

  // ---- looking ----
  private loc(ref: unknown): Locator {
    if (typeof ref !== 'string' || !/^(f\d+)?e\d+$/.test(ref)) throw new Error('Use a ref from the latest snapshot, like e12.');
    return this.page.getByRef(ref);
  }
  async outline(): Promise<string> {
    const lines = (await this.page.ariaSnapshot({ mode: 'ai', timeout: 8_000 })).split('\n'), out: string[] = [];
    let drop = -1;
    for (const l of lines) {
      const ind = l.search(/\S/);
      if (drop >= 0 && ind > drop) { if (/^\s*- \//.test(l)) out.push(l); continue; } // the hidden field's own value
      drop = -1;
      const m = /^(\s*- (?:textbox|spinbutton|combobox|searchbox)\b.*?\[ref=((?:f\d+)?e\d+)\][^:]*):(.*)$/.exec(l);
      const hide = m && await this.loc(m[2]).evaluate((e, css) => e.matches(css) && !!((e as HTMLInputElement).value ?? e.textContent), SECRET_CSS, { timeout: 2_000 }).catch(() => true);
      if (m && hide) { out.push(`${m[1]}: [hidden]`); drop = ind; } else out.push(l);
    }
    const said = this.said.splice(0).map((s) => `${s}\n`).join('');
    return this.clean(`${said}Page: ${this.page.url()}\nTitle: ${await this.page.title()}\n${out.join('\n')}`);
  }
  async picture(): Promise<string> {
    const mask = [...this.page.frames().map((f) => f.locator(SECRET_CSS)), ...[...this.secrets].map((s) => this.page.getByText(s))];
    return (await this.page.screenshot({ type: 'jpeg', quality: 50, mask, maskColor: '#000', timeout: 8_000 })).toString('base64');
  }

  // ---- acting ----
  private async act(tool: string, args: Args, run: (l?: Locator, t?: Target, at?: { x: number; y: number }) => Promise<unknown>): Promise<Result> {
    try {
      const info = (l: Locator) => l.evaluate(describeEl, SECRET_CSS, { timeout: 2_000 });
      const l = args.ref !== undefined ? this.loc(args.ref) : undefined;
      if (l) await l.scrollIntoViewIfNeeded({ timeout: 2_000 }).catch(() => { throw new Error('That element is not on the page any more. Take a new snapshot.'); });
      const target = l ? await info(l) : tool === 'browser_press' ? await info(this.page.locator(':focus').first()).catch(() => undefined) : undefined;
      const url = this.page.url();
      this.h.step(stepText(tool, args, target));
      const g = await this.gate(tool, args, target, url);
      if (!g.allow) return { text: g.why };
      let at: { x: number; y: number } | undefined;
      if (l) {
        const now = await info(l);
        if (this.page.url() !== url || now.name !== target!.name || now.form !== target!.form) return { text: 'Not done: the page changed while waiting. Take a new snapshot.' };
        // The middle of the element's first line: for a link over two lines the middle of its box can lie beside it.
        const b = await l.boundingBox({ timeout: 2_000 });
        at = await l.evaluate((e) => { const a = e.getBoundingClientRect(), r = e.getClientRects()[0] ?? a; return { x: r.x - a.x + r.width / 2, y: r.y - a.y + r.height / 2 }; });
        if (b) this.h.mark(b.x + at.x, b.y + at.y);
      }
      await run(l, target, at);
      await this.page.waitForLoadState('domcontentloaded', { timeout: 8_000 }).catch(() => {});
      await new Promise((r) => setTimeout(r, 300)); // scripts that draw after the click
      return { text: await this.outline() };
    } catch (e) { return { text: this.clean(`That didn't work: ${String((e as Error).message).split('\n')[0]}`) }; }
  }
  private gate(tool: string, args: Args, t: Target | undefined, url: string) { return this.h.gate(tool, args, t, url); }

  async run(tool: string, a: Args): Promise<Result> {
    switch (tool) {
      case 'browser_open': return this.act(tool, a, async () => {
        let u: URL;
        try { u = new URL(/^[a-z]+:/i.test(String(a.url)) && !/^[\w.-]+:\d+/.test(String(a.url)) ? String(a.url) : `https://${a.url}`); } catch { throw new Error('That is not a web address.'); }
        if (!/^https?:$/.test(u.protocol)) throw new Error('Only web addresses (http, https) can be opened.');
        if (this.blocked(u.href)) throw new Error('That address belongs to rc itself and can\'t be opened.');
        await this.page.goto(u.href, { waitUntil: 'domcontentloaded', timeout: 30_000 });
      });
      case 'browser_snapshot': this.h.step(stepText(tool, a)); try { return { text: await this.outline() }; } catch (e) { return { text: `The page can't be read right now: ${String((e as Error).message).split('\n')[0]}` }; }
      case 'browser_screenshot': this.h.step(stepText(tool, a)); return { text: this.clean(`Page: ${this.page.url()}`), image: await this.picture() };
      case 'browser_click': return this.act(tool, a, (l, _t, at) => l!.click({ timeout: 5_000, position: at }));
      case 'browser_type': return this.act(tool, a, async (l, t) => {
        if (t!.secret) throw new Error('this is a password, code or card field, or the person filled it in. Use browser_ask_person for it.');
        await l!.fill(String(a.text), { timeout: 5_000 });
        if (a.submit === true) await l!.press('Enter');
      });
      case 'browser_select': return this.act(tool, a, (l) => l!.selectOption(a.values, { timeout: 5_000 }));
      case 'browser_press': return this.act(tool, a, () => this.page.keyboard.press(String(a.key)));
      case 'browser_scroll': return this.act(tool, a, () => this.scroll(0.5, 0.5, a.direction === 'up' ? -0.8 : 0.8));
      case 'browser_back': return this.act(tool, a, () => this.page.goBack({ timeout: 10_000 }));
      case 'browser_wait': return this.act(tool, a, () => (a.text ? this.page.getByText(String(a.text)).first().waitFor({ timeout: 30_000 }) : new Promise((r) => setTimeout(r, Math.min(Number(a.seconds) || 1, 30) * 1000))));
      case 'browser_size': return this.act(tool, a, () => this.fit({ wide: a.wide === true }));
      case 'browser_tabs': {
        const tabs = this.ctx.pages();
        if (Number.isInteger(a.close) && tabs.length > 1) await tabs[a.close]?.close();
        if (Number.isInteger(a.select) && tabs[a.select]) { this.h.step(stepText(tool, a)); await tabs[a.select]!.bringToFront(); this.use(tabs[a.select]); }
        return { text: this.clean((await Promise.all(this.ctx.pages().map(async (p, i) => `${i}${p === this.page ? ' (current)' : ''} ${await p.title()} ${p.url()}`))).join('\n')) };
      }
      default: return { text: `There is no browser tool called ${tool}.` };
    }
  }

  // ---- the person's hands ----
  async scroll(fx: number, fy: number, pages: number): Promise<void> {
    const v = this.page.viewportSize() ?? sizeFor(this.ratio, this.wide);
    await this.page.mouse.move(v.width * fx, v.height * fy);
    await this.page.mouse.wheel(0, v.height * pages);
  }
  async key(key: string): Promise<void> { await this.page.keyboard.press(key); }
  async clearField(): Promise<void> { await this.page.keyboard.press('ControlOrMeta+A'); await this.page.keyboard.press('Backspace'); }
}
