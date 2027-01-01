import { test, after, before } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { createServer, type Server } from 'node:http';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { BrowserManager, HANDED_BACK, type BrowserView, type Viewer } from '../src/browser/manager.ts';
import { PICTURE_MAX, SHARP_MAX } from '../src/browser/live.ts';
import { startShop } from './fixtures/shop.ts';
import { tempDir, until } from './helpers.ts';

// The real browser against a fake shop. Skipped where Chromium isn't installed (rc browser setup).
const skip = existsSync(chromium.executablePath()) ? false : 'Chromium is not installed';
const made: BrowserManager[] = [];
let shop: Awaited<ReturnType<typeof startShop>>, rc: Server, rcPort = 0, rcHits = 0;
before(async () => {
  shop = await startShop();
  rc = createServer((_q, s) => { rcHits++; s.end('rc'); });
  await new Promise<void>((r) => rc.listen(0, '127.0.0.1', r));
  rcPort = (rc.address() as any).port;
});
after(async () => { for (const m of made) await m.stop(); shop.stop(); rc.close(); });

function setup(home = tempDir('rc-browser-')) {
  const events: BrowserView[] = [], prompts: string[] = [], notices: string[] = [], asked: string[] = [];
  const o = { answer: async (_t: string) => true, busy: false };
  const m = new BrowserManager({
    home, ports: () => [rcPort], event: (_id, e) => events.push(e as BrowserView), prompt: (_id, t) => prompts.push(t), busy: () => o.busy, notify: (_id, t) => notices.push(t), setupCommand: 'x',
    approve: (_id, title) => { asked.push(title); let no!: (v: boolean) => void; const c = new Promise<boolean>((r) => { no = r; }); return { answer: Promise.race([o.answer(title), c]), cancel: () => no(false) }; },
  });
  made.push(m);
  const run = async (name: string, args: object = {}) => (await m.tool('s1', name, args)).text;
  const ref = (outline: string, label: string) => { const l = outline.split('\n').find((x) => x.includes(`"${label}"`)); assert.ok(l, `${label} in\n${outline}`); return /\[ref=(\w+)\]/.exec(l)![1]; };
  return { m, home, events, prompts, notices, asked, o, run, ref };
}
type Pic = { jpeg: Buffer; facts: any };
/** A JPEG's size in pixels, from its frame header. */
function pixels(jpeg: Buffer): { w: number; h: number } {
  for (let i = 2; i < jpeg.length - 8;) {
    const marker = jpeg[i + 1]!, len = jpeg.readUInt16BE(i + 2);
    if (marker >= 0xc0 && marker <= 0xc3) return { h: jpeg.readUInt16BE(i + 5), w: jpeg.readUInt16BE(i + 7) };
    i += 2 + len;
  }
  throw new Error('not a JPEG');
}
/** A sharp picture is drawn bigger than the page's CSS size; a soft one never is. */
const sharp = (p: Pic) => pixels(p.jpeg).w > p.facts.w;
const fitsItsLimit = (p: Pic) => p.jpeg.length <= (sharp(p) ? SHARP_MAX : PICTURE_MAX);
const watcher = (m: BrowserManager, pics: Pic[], auto = true) => { const v: Viewer = { send: (facts, jpeg) => { pics.push({ jpeg: Buffer.from(jpeg), facts }); if (auto) setTimeout(() => m.got(v), 5); } }; return v; };

test('the agent works: open, fill in, follow a new tab; the phone hears every step', { skip }, async () => {
  const { m, events, run, ref, asked } = setup();
  assert.match(await run('browser_snapshot'), /browser_open first/);
  let p = await run('browser_open', { url: shop.url });
  assert.match(p, /Title: Shop/);
  p = await run('browser_type', { ref: ref(p, 'From'), text: 'Pune', submit: true });
  assert.match(p, /Results for Pune/);
  p = await run('browser_back');
  p = await run('browser_click', { ref: ref(p, 'Details') });
  assert.match(p, /Title: Details tab/);
  assert.match(await run('browser_tabs', { select: 0 }), /0 \(current\) Shop/);
  assert.match(await run('browser_click', { ref: 'e999' }), /new snapshot/);
  assert.deepEqual(asked, []);
  const steps = events.filter((e, i) => e.step && e.step.n !== events[i - 1]?.step?.n).map((e) => e.step!.text);
  assert.deepEqual(steps.slice(0, 4), ['Opening 127.0.0.1', 'Filling in “From”', 'Going back', 'Opening “Details”']);
  await until(() => m.steps('s1').some((s) => !!s.pic));
  await m.closeFor('s1');
  assert.equal(events.at(-1)!.open, false);
  assert.equal(events.at(-1)!.why, undefined);
});

test('hard to undo: asked first, refused when the person says no; paying is only for the person', { skip }, async () => {
  const { run, ref, asked, o } = setup();
  let p = await run('browser_open', { url: `${shop.url}/book` });
  o.answer = async () => false;
  assert.match(await run('browser_click', { ref: ref(p, 'Confirm booking') }), /did not allow/);
  assert.match(await run('browser_snapshot'), /Title: Book/, 'nothing happened');
  const before = shop.posts.length;
  assert.match(await run('browser_type', { ref: ref(p, 'Name'), text: 'A', submit: true }), /did not allow/);
  assert.equal(shop.posts.length, before);
  o.answer = async () => true;
  assert.match(await run('browser_click', { ref: ref(p, 'Confirm booking') }), /Title: booked/);
  assert.deepEqual(asked, ['Press “Confirm booking” on 127.0.0.1', 'Press “Send request” on 127.0.0.1', 'Press “Confirm booking” on 127.0.0.1']);
  p = await run('browser_open', { url: `${shop.url}/pay` });
  assert.match(await run('browser_click', { ref: ref(p, 'Pay ₹499') }), /only the person/);
  assert.match(await run('browser_click', { ref: ref(p, 'Continue') }), /only the person/);
  assert.match(await run('browser_type', { ref: ref(p, 'Card number'), text: '4111' }), /browser_ask_person/);
  assert.equal(asked.length, 3);
});

test('the person logs in: the password reaches the site, and neither the agent nor the log', { skip }, async () => {
  const { m, run, events, prompts, notices, home } = setup();
  const PW = 'S3cret-pa$$ "9"';
  await run('browser_open', { url: `${shop.url}/login` });
  await assert.rejects(m.input('s1', { kind: 'tap', x: 0.5, y: 0.5 }), /Take over first/);
  assert.match(m.askPerson('s1', 'Log in to your account').text, /End your turn/);
  assert.deepEqual(notices, ['Log in to your account']);
  const pics: Pic[] = [], v = watcher(m, pics);
  await m.watch('s1', v);
  await until(() => pics.length > 0);
  await m.control('s1', true);
  assert.match(await run('browser_snapshot'), /person has control/);
  // find the field by tapping down the page, as a person sees it
  const tapField = async (label: string) => { for (let y = 0.02; y < 0.5; y += 0.02) { const r: any = await m.input('s1', { kind: 'tap', x: 0.2, y }); if (r.field?.label === label) return r.field; } throw new Error(`no ${label}`); };
  assert.equal((await tapField('Email')).kind, 'text');
  await m.input('s1', { kind: 'text', text: 'me@example.com' });
  assert.equal((await tapField('Password')).kind, 'secret');
  await m.input('s1', { kind: 'text', text: PW });
  await m.control('s1', false);
  assert.deepEqual(prompts, [HANDED_BACK]);
  const p = await run('browser_snapshot');
  assert.match(p, /"Password".*\[hidden\]/);
  assert.match(p, /"Email".*\[hidden\]/);
  await m.control('s1', true);
  await tapField('Password');
  await m.input('s1', { kind: 'key', key: 'Enter' });
  await until(() => shop.posts.some((x) => x.includes(PW)));
  await m.control('s1', false);
  assert.equal(prompts.length, 1, 'the agent was not sent away this time');
  for (const text of [p, JSON.stringify(events), JSON.stringify(m.steps('s1').map(({ pic: _, ...s }) => s))]) for (const s of [PW, 'S3cret', encodeURIComponent(PW)]) assert.equal(text.includes(s), false);
  await m.closeFor('s1');
  const files = (d: string): string[] => readdirSync(d, { withFileTypes: true }).flatMap((e) => (e.isDirectory() ? files(join(d, e.name)) : e.isFile() ? [join(d, e.name)] : []));
  for (const f of files(home)) assert.equal(readFileSync(f).includes('S3cret'), false, f);
});

test('live pictures: none until asked, one at a time, the last state always arrives, none after', { skip }, async () => {
  const { m, run } = setup();
  await run('browser_open', { url: `${shop.url}/move` });
  const pics: Pic[] = [], slow = watcher(m, pics, false);
  await new Promise((r) => setTimeout(r, 300));
  assert.equal(pics.length, 0);
  await m.watch('s1', slow);
  await until(() => pics.length === 1);
  await new Promise((r) => setTimeout(r, 500));
  assert.equal(pics.length, 1, 'the next one waits for the phone');
  m.got(slow);
  await until(() => pics.length === 2);
  assert.ok(pics.every((p) => p.jpeg.length <= PICTURE_MAX && p.jpeg[0] === 0xff && p.facts.w === 412 && !sharp(p)), 'a page that keeps moving gets no sharp picture');
  await m.unwatch(slow);
  const n = pics.length;
  await new Promise((r) => setTimeout(r, 400));
  assert.equal(pics.length, n);
  await run('browser_open', { url: `${shop.url}/book` }); // a still page: the picture comes at once, and the click marker too
  const v = watcher(m, pics);
  await m.watch('s1', v);
  await until(() => pics.length === n + 1);
  const p = await run('browser_snapshot');
  await run('browser_click', { ref: /"Confirm booking" \[ref=(\w+)\]/.exec(p)![1] });
  await until(() => pics.some((x) => x.facts.mark?.n === 1));
  const { mark } = pics.find((x) => x.facts.mark)!.facts;
  assert.ok(mark.x > 0 && mark.x < 0.5 && mark.y > 0 && mark.y < 0.1, JSON.stringify(mark));
});

test('a still page: one sharp picture after the soft one, the same shape, and no more until the page changes', { skip }, async () => {
  const { m, run } = setup();
  await run('browser_open', { url: `${shop.url}/book` });
  const pics: Pic[] = [], v = watcher(m, pics);
  await m.watch('s1', v);
  await until(() => pics.some(sharp));
  const [soft, sharp1] = [pics[0]!, pics.find(sharp)!];
  assert.equal(sharp(soft), false, 'the soft picture comes first');
  assert.deepEqual(pixels(soft.jpeg), { w: 412, h: 800 });
  assert.deepEqual(pixels(sharp1.jpeg), { w: 824, h: 1600 }, 'twice the size');
  assert.deepEqual([sharp1.facts.w, sharp1.facts.h], [soft.facts.w, soft.facts.h], 'taps land the same');
  assert.ok(pics.every(fitsItsLimit));
  // Taking the sharp picture (and the step history's small one) makes Chrome draw the page again: that must not loop.
  const n = pics.length;
  await run('browser_snapshot');
  await new Promise((r) => setTimeout(r, 1_500));
  assert.equal(pics.length, n, 'nothing changed, so nothing was sent: ' + JSON.stringify(pics.map((x, i) => ({ i, ...pixels(x.jpeg), kb: Math.round(x.jpeg.length / 1024), same: i > 0 && x.jpeg.equals(pics[i - 1]!.jpeg) }))));
  // A click: the marker comes at once (soft), then sharp with the same marker, so its ring keeps going.
  const p = await run('browser_snapshot');
  await run('browser_click', { ref: /"Confirm booking" \[ref=(\w+)\]/.exec(p)![1] });
  await until(() => pics.slice(n).some((x) => sharp(x) && x.facts.mark?.n === 1));
  assert.equal(sharp(pics.slice(n).find((x) => x.facts.mark)!), false, 'the marker is not held back for the sharp picture');
  await m.unwatch(v);
  const k = pics.length;
  await new Promise((r) => setTimeout(r, 700));
  assert.equal(pics.length, k, 'none after the phone stops watching');
});

test('taking over stops an approval that waits, and the agent is called back afterwards', { skip }, async () => {
  const { m, run, ref, o, prompts } = setup();
  const p = await run('browser_open', { url: `${shop.url}/book` });
  o.answer = () => new Promise(() => {});
  const waiting = run('browser_click', { ref: ref(p, 'Confirm booking') });
  await new Promise((r) => setTimeout(r, 600));
  await m.control('s1', true);
  assert.match(await waiting, /person has control/);
  await m.control('s1', false);
  assert.equal(prompts.length, 1);
});

test('a question of the page goes to the person in control, and is refused for the agent', { skip }, async () => {
  const { m, run, ref, events } = setup();
  const p = await run('browser_open', { url: `${shop.url}/ask` });
  const after = await run('browser_click', { ref: ref(p, 'Ask me') });
  assert.match(after, /Really\?/); assert.match(after, /Title: no/);
  const pics: Pic[] = [], v = watcher(m, pics);
  await m.watch('s1', v); await until(() => pics.length > 0);
  await m.control('s1', true);
  const tap = m.input('s1', { kind: 'tap', x: 0.1, y: 0.04 });
  await until(() => events.at(-1)?.dialog?.text === 'Really?');
  await m.input('s1', { kind: 'dialog', ok: true });
  await tap;
  await until(() => events.at(-1)?.title === 'yes' || events.at(-1)?.dialog === undefined);
  await m.control('s1', false);
  assert.match(await run('browser_snapshot'), /Title: yes/);
});

test('rc itself can not be opened, also through a redirect', { skip }, async () => {
  const { run } = setup();
  assert.match(await run('browser_open', { url: `http://127.0.0.1:${rcPort}/` }), /belongs to rc/);
  assert.match(await run('browser_open', { url: 'file:///etc/passwd' }), /Only web addresses/);
  const p = await run('browser_open', { url: `${shop.url}/into?to=${encodeURIComponent(`http://localhost:${rcPort}/`)}` });
  assert.doesNotMatch(await run('browser_snapshot') + p.replace(/Page: .*/, ''), /rc"/);
});

test('one session at a time; a busy one keeps it, an idle one gives it up', { skip }, async () => {
  const { m, run, o } = setup();
  await run('browser_open', { url: shop.url });
  o.busy = true;
  assert.match((await m.tool('s2', 'browser_open', { url: shop.url })).text, /Another rc session/);
  o.busy = false;
  assert.match((await m.tool('s2', 'browser_open', { url: shop.url })).text, /Title: Shop/);
  assert.equal(m.view('s1'), null);
});

test('the browser dies: said in plain words, and it opens again with the same logins', { skip }, async () => {
  const { m, run, events } = setup();
  await run('browser_open', { url: shop.url });
  await m.closeFor('s1'); // saves the cookie
  await run('browser_open', { url: shop.url });
  (m as any).b.child.kill('SIGKILL');
  await until(() => events.at(-1)?.open === false);
  assert.equal(events.at(-1)!.why, 'The browser stopped unexpectedly.');
  await new Promise((r) => setTimeout(r, 300));
  assert.match(await run('browser_open', { url: shop.url }), /Title: Shop/);
  await m.clear();
  assert.equal(m.view('s1'), null);
});

test('the page takes the shape of the phone, upright and turned, and a tap still lands', { skip }, async () => {
  const { m, run } = setup();
  await run('browser_open', { url: `${shop.url}/long` });
  const pics: Pic[] = [], v = watcher(m, pics);
  await m.watch('s1', v, 0.6);
  await until(() => pics.some((p) => p.facts.w === 412 && p.facts.h === 687));
  await m.fit(v, 2.1);
  await until(() => pics.some((p) => p.facts.w === 865 && p.facts.h === 412));
  await run('browser_size', { wide: true });
  await until(() => pics.some((p) => p.facts.w === 1280));
  assert.ok(pics.every(fitsItsLimit));
  await m.fit(v, 'x'); // nonsense is ignored
  await run('browser_open', { url: `${shop.url}/book` });
  await run('browser_size', { wide: false });
  await until(() => pics.at(-1)!.facts.w === 865);
  await m.control('s1', true);
  const r: any = await m.input('s1', { kind: 'tap', x: 80 / 865, y: 30 / 412 });
  assert.equal(r.field.kind, 'none');
  await m.control('s1', false);
  assert.match(await run('browser_snapshot'), /Title: booked/);
});

test('rc stops while the browser is already closing: it waits until the logins are saved and nothing writes any more', { skip }, async () => {
  const { m, run } = setup();
  await run('browser_open', { url: shop.url });
  const child = (m as any).b.child;
  const ended = m.closeFor('s1'); // the session ended a moment before
  await m.stop();
  assert.ok(child.exitCode !== null || child.signalCode !== null, 'the browser is really gone');
  await ended;
});

test('watching starts just after a step: the first picture still comes, also when the page is still', { skip }, async () => {
  const { m, run } = setup();
  await run('browser_open', { url: `${shop.url}/book` });
  await until(() => m.steps('s1').some((s) => !!s.pic)); // the step's small picture was just taken: Chrome's frames are ignored for a moment
  const pics: Pic[] = [], v = watcher(m, pics);
  await m.watch('s1', v);
  await until(() => pics.length > 0);
  await m.unwatch(v);
});
