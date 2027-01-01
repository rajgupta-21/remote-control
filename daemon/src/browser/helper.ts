// The browser's own process (started by manager.ts): a browser that crashes or hangs can't take rc and the chats down.
// It ends with rc: when rc goes away the channel closes, the browser is closed and this process exits.
import { existsSync } from 'node:fs';
import type { BrowserContext, Dialog } from 'playwright-core';
import { chromium } from 'playwright-core';
import { Live, type LiveOpts } from './live.ts';
import { PageTools, type Field } from './page.ts';

const say = (m: object) => { if (process.connected) process.send!(m, () => {}); };
const answers = new Map<number, (v: any) => void>();
let asks = 0;
/** A question to rc; its answer comes back with the same number. */
const ask = (m: object) => new Promise<any>((r) => { const ask = ++asks; answers.set(ask, r); say({ ...m, ask }); });

let ctx: BrowserContext | null = null, tools: PageTools, live: Live;
let person = false, dialog: Dialog | null = null, closing = false;

const ready: Record<string, (a: any) => unknown> = {
  async start(o: { profile: string; ports: number[] }) {
    const exe = chromium.executablePath();
    if (!existsSync(exe)) return { missing: true };
    ctx = await chromium.launchPersistentContext(o.profile, {
      executablePath: exe, headless: true, chromiumSandbox: true, viewport: { width: 412, height: 800 }, deviceScaleFactor: 1, isMobile: true, hasTouch: true,
      acceptDownloads: false, handleSIGINT: false, handleSIGTERM: false, handleSIGHUP: false, timeout: 20_000,
      ignoreDefaultArgs: ['--enable-unsafe-swiftshader'], // with it nothing is drawn on computers without a graphics card
    });
    ctx.on('close', () => { if (!closing) { say({ t: 'gone' }); setTimeout(() => process.exit(0), 50); } });
    live = new Live(ctx, (data, facts) => ask({ t: 'picture', data, facts }) as Promise<LiveOpts>);
    const moved = () => { const p = tools.page; void p.title().catch(() => '').then((title) => say({ t: 'page', url: p.url(), title: tools.clean(title) })); };
    tools = new PageTools(ctx, {
      gate: (tool, args, target, url) => ask({ t: 'gate', tool, args: { submit: args.submit, key: args.key }, target, url }),
      step: (text) => say({ t: 'step', text: tools.clean(text) }),
      page: (p) => { void live.follow(p).catch(() => {}); moved(); },
      moved,
      mark: (x, y) => void live.point(x, y).catch(() => {}),
      dialog: (d) => { if (!person) return false; dialog = d; say({ t: 'dialog', text: d.message().slice(0, 300), choice: d.type() !== 'alert' }); return true; },
    }, (url) => {
      try { const u = new URL(url); return o.ports.includes(Number(u.port)) && /^(localhost|127\.\d+\.\d+\.\d+|0\.0\.0\.0|\[::1?\])$/.test(u.hostname); } catch { return false; }
    });
    await tools.page.screenshot({ timeout: 8_000 }); // proves that this computer can draw a page at all
    return {};
  },
  async tool(m: { name: string; args: object }) {
    const r = await tools.run(m.name, m.args);
    if (m.name === 'browser_size') await live.resized();
    return r;
  },
  /** A small picture of the page for the step history. */
  /** Taken through the live view, which then doesn't send the shot's own drawing to the phone as a change. */
  thumb() {
    return live.shot(async () => {
      const c = await ctx!.newCDPSession(tools.page);
      try {
        const m: any = await c.send('Page.getLayoutMetrics'), v = m.cssVisualViewport;
        const r = await c.send('Page.captureScreenshot', { format: 'webp', quality: 40, clip: { x: v.pageX, y: v.pageY, width: v.clientWidth, height: v.clientHeight, scale: Math.min(1, 200 / v.clientWidth) } });
        return { data: r.data };
      } finally { await c.detach().catch(() => {}); }
    });
  },
  async watch(m: { on: boolean; opts: LiveOpts; ratio?: number }) { if (m.ratio) await tools.fit({ ratio: m.ratio }); await (m.on ? live.start(tools.page, m.opts) : live.stop()); },
  async fit(m: { ratio: number }) { await tools.fit(m); await live.resized(); },
  control(m: { person: boolean }) { person = m.person; if (!person && dialog) { void dialog.dismiss().catch(() => {}); dialog = null; } },
  /** The person's hands. Points are shares (0 to 1) of the picture they see. */
  async input(m: any): Promise<Field | object> {
    const x = (Number(m.x) * live.view.w) / live.view.scale, y = (Number(m.y) * live.view.h) / live.view.scale;
    switch (m.kind) {
      case 'tap': await tools.page.mouse.click(x, y); await new Promise((r) => setTimeout(r, 120)); return tools.field();
      case 'scroll': await tools.scroll(Number(m.x), Number(m.y), Number(m.pages)); return {};
      case 'text': return tools.typeForPerson(String(m.text));
      case 'clear': await tools.clearField(); return {};
      case 'key': await tools.key(String(m.key)); await new Promise((r) => setTimeout(r, 120)); return tools.field();
      case 'back': await tools.page.goBack({ timeout: 10_000 }); return {};
      case 'reload': await tools.page.reload({ waitUntil: 'domcontentloaded', timeout: 20_000 }); return {};
      case 'dialog': { const d = dialog; dialog = null; await (m.ok ? d?.accept() : d?.dismiss()); return {}; }
      default: throw new Error('unknown input');
    }
  },
  async close() { await shut(); },
};
async function shut(): Promise<void> {
  if (closing) return;
  closing = true;
  await Promise.race([ctx?.close().catch(() => {}), new Promise((r) => setTimeout(r, 5_000))]); // a proper close saves logins that are seconds old
}

process.on('message', async (m: any) => {
  if (m.ask) { answers.get(m.ask)?.(m.value); answers.delete(m.ask); return; }
  try { say({ id: m.id, ok: true, value: (await ready[m.fn]!(m.args)) ?? {} }); } catch (e) { say({ id: m.id, ok: false, error: String((e as Error).message).split('\n')[0] }); }
});
process.on('disconnect', () => void shut().then(() => process.exit(0)));
process.on('unhandledRejection', () => {}); // a page that closed in the middle of something
