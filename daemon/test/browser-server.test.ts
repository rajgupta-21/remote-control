import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, realpathSync } from 'node:fs';
import { join } from 'node:path';
import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { StreamableHTTPClientTransport } from '@modelcontextprotocol/sdk/client/streamableHttp.js';
import { chromium } from 'playwright-core';
import WebSocket from 'ws';
import { Awake } from '../src/awake.ts';
import { loadConfig } from '../src/config.ts';
import { RelaySeal } from '../src/relaycrypto.ts';
import { startServer } from '../src/server.ts';
import { SessionManager } from '../src/sessions.ts';
import { startShop } from './fixtures/shop.ts';
import { fakeAdapter, tempDir, tempHome, until } from './helpers.ts';

const skip = existsSync(chromium.executablePath()) ? false : 'Chromium is not installed';
const cleanups: (() => unknown)[] = [];
after(async () => { for (const c of cleanups) await c(); });

async function boot() {
  const home = tempHome(), config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const kHome = realpathSync(tempDir('rc-srv-home-'));
  const srv = await startServer({ config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', home, tunnel: () => ({ url: null, healthy: false }), knowledge: { home: kHome, claudeRoot: join(kHome, 'p') } });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  const s = await sessions.create({ cwd: realpathSync(tempDir('rc-cwd-')), cli: 'fake', askBefore: 'risky', title: 'Tickets' });
  const [entry] = (sessions as any).mcp.serverFor(s.id, s.cwd) as any[];
  const client = new Client({ name: 't', version: '0' });
  cleanups.unshift(() => client.close().catch(() => {}));
  await client.connect(new StreamableHTTPClientTransport(new URL(entry.url), { requestInit: { headers: { authorization: entry.headers[0].value } } }));
  const tool = async (name: string, args: object = {}) => ((await client.callTool({ name, arguments: args as any })) as any).content[0].text as string;
  return { config, sessions, srv, id: s.id, tool, client };
}
async function phone(port: number, token: string, sealed = true) {
  const ws = new WebSocket(`ws://127.0.0.1:${port}/v1`);
  cleanups.unshift(() => ws.terminate());
  const frames: any[] = [], blobs: any[] = [], hi = RelaySeal.greeting();
  let seal: RelaySeal | null = null, id = 0;
  ws.on('message', (d, bin) => {
    if (!bin) return void frames.push(JSON.parse(String(d)));
    if (!seal) { seal = RelaySeal.make('phone', token, hi, d as Buffer); return; }
    const m = seal.open(d as Buffer);
    if (m.kind === 'text') frames.push(JSON.parse(m.text)); if (m.kind === 'blob') blobs.push(m);
  });
  await new Promise((r) => ws.on('open', r));
  if (sealed) { ws.send(hi); await until(() => seal !== null); }
  const req = async (type: string, body: object = {}) => {
    const i = ++id, text = JSON.stringify({ id: i, type, ...body });
    if (seal) for (const r of seal.text(text)) ws.send(r); else ws.send(text);
    await until(() => frames.some((f) => f.replyTo === i), 8_000);
    return frames.find((f) => f.replyTo === i);
  };
  assert.equal((await req('hello', { token, protocol: 2 })).ok, true);
  const last = (kind: string) => frames.filter((f) => f.event?.kind === kind).at(-1)?.event;
  return { ws, req, frames, blobs, last };
}

test('from the agent\'s tool to the phone: step, live picture, approval card, take over, hand back', { skip }, async () => {
  const { config, srv, id, tool, client } = await boot();
  const shop = await startShop(); cleanups.push(() => shop.stop());
  assert.ok((await client.listTools()).tools.some((t) => t.name === 'browser_ask_person'));
  const p = await phone(srv.port, config.token);
  const page = await tool('browser_open', { url: `${shop.url}/book` });
  await until(() => p.last('browser')?.title === 'Book');
  assert.equal(p.blobs.length, 0, 'no picture before the phone asks');
  assert.equal((await p.req('browserWatch', { sessionId: id, on: true })).ok, true);
  await until(() => p.blobs.length === 1);
  assert.equal(p.blobs[0].meta.sessionId, id);
  assert.equal(p.blobs[0].data[0], 0xff);
  await p.req('browserGot');

  const ref = /"Confirm booking" \[ref=(\w+)\]/.exec(page)![1];
  const clicking = tool('browser_click', { ref });
  await until(() => p.last('permission') !== undefined, 5_000);
  const card = p.last('permission').request;
  assert.deepEqual([card.kind, card.detail], ['browser', '“Confirm booking”\non 127.0.0.1']);
  await p.req('permission', { sessionId: id, requestId: card.requestId, optionId: 'allow' });
  assert.match(await clicking, /Title: booked/);

  await tool('browser_ask_person', { reason: 'Log in' });
  await until(() => p.last('browser')?.ask === 'Log in' && p.last('notice')?.topic === 'browser');
  assert.equal((await p.req('browserControl', { sessionId: id, take: true })).ok, true);
  assert.deepEqual(Object.keys((await p.req('browserInput', { sessionId: id, kind: 'tap', x: 0.9, y: 0.9 })).field), ['kind', 'label']);
  await p.req('browserControl', { sessionId: id, take: false });
  await until(() => p.frames.some((f) => f.event?.kind === 'user' && /done in the browser/.test(f.event.text)), 5_000);

  const { steps } = await p.req('browserSteps', { sessionId: id });
  assert.ok(steps.length >= 2 && steps[0].pic === true, JSON.stringify(steps));
  assert.ok((await p.req('browserStepPic', { sessionId: id, n: steps[0].n })).pic.length > 500);
  await p.req('endSession', { sessionId: id });
  await until(() => p.last('browser')?.open === false, 8_000);
});

test('a phone without the protected connection gets no picture and can not type', { skip }, async () => {
  const { config, srv, id, tool } = await boot();
  const shop = await startShop(); cleanups.push(() => shop.stop());
  await tool('browser_open', { url: shop.url });
  const p = await phone(srv.port, config.token, false);
  assert.equal((await p.req('browserWatch', { sessionId: id, on: true })).error.code, 'unsupported');
  assert.equal((await p.req('browserInput', { sessionId: id, kind: 'text', text: 'x' })).error.code, 'unsupported');
});

test('a phone that goes away stops the pictures, and the agent works on', { skip }, async () => {
  const { config, srv, id, tool } = await boot();
  const shop = await startShop(); cleanups.push(() => shop.stop());
  await tool('browser_open', { url: `${shop.url}/move` });
  const p = await phone(srv.port, config.token);
  await p.req('browserWatch', { sessionId: id, on: true });
  await until(() => p.blobs.length > 0);
  p.ws.terminate();
  assert.match(await tool('browser_open', { url: `${shop.url}/long` }), /Title: Long/);
  const again = await phone(srv.port, config.token);
  assert.equal(again.last('browser') === undefined, false, 'the state comes with the replay');
  await again.req('browserWatch', { sessionId: id, on: true });
  await until(() => again.blobs.length > 0);
});

test('rc\'s own browser tools need no card of the CLI; others still do, and "ask for everything" means everything', async () => {
  const home = tempHome();
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  cleanups.push(() => sessions.endAll());
  const ask = async (askBefore: any, title: string, kind = 'other') => {
    const s = await sessions.create({ cwd: realpathSync(tempDir('rc-cwd-')), cli: 'fake', askBefore, title: 'x' });
    let got: string | null | undefined;
    (sessions as any).onPermission((sessions as any).sessions.get(s.id), { sessionId: 'x', toolCall: { toolCallId: 't', title, kind }, options: [{ optionId: 'y', name: 'y', kind: 'allow_once' }, { optionId: 'n', name: 'n', kind: 'reject_once' }] }, (o: string | null) => { got = o; });
    return got;
  };
  assert.equal(await ask('risky', 'mcp__rc-notes__browser_click'), 'y');
  assert.equal(await ask('everything', 'mcp__rc-notes__browser_click'), undefined);
  assert.equal(await ask('risky', 'mcp__rc-notes__design_add'), undefined);
  assert.equal(await ask('risky', 'mcp__rc-notes__browser_click', 'execute'), undefined, 'a shell command with that name');
});
