import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { SessionManager } from '../src/sessions.ts';
import { cleanGeneratedTitle, titlePrompt } from '../src/sessiontitle.ts';
import { fakeAdapter, until, tempDir } from './helpers.ts';
import { TITLE_PROMPT_MAX } from '../src/constants/index.ts';

const managers: SessionManager[] = [];
after(() => managers.forEach((m) => m.endAll()));

function setup(titler?: (prompt: string) => Promise<string>) {
  const m = new SessionManager({ adapters: [fakeAdapter], dir: tempDir('rc-sess-') });
  managers.push(m);
  const calls: string[] = [];
  if (titler) m.setTitler((p) => { calls.push(p); return titler(p); });
  return { m, calls, cwd: tempDir('rc-cwd-') };
}

test('cleanGeneratedTitle: first line, no quotes or trailing period, collapsed, capped', () => {
  assert.equal(cleanGeneratedTitle('\n  "Fix note editor  regex crash."  \nmore'), 'Fix note editor regex crash');
  assert.equal(cleanGeneratedTitle("Title: 'Session auto titles'"), 'Session auto titles');
  assert.equal(cleanGeneratedTitle('**Bold title**'), 'Bold title');
  assert.equal(cleanGeneratedTitle('   \n  '), undefined);
  assert.equal(cleanGeneratedTitle('x'.repeat(200))!.length, 60);
});

test('titlePrompt caps the prompt text it sends', () => {
  const p = titlePrompt('a'.repeat(TITLE_PROMPT_MAX + 500));
  assert.ok(p.includes('a'.repeat(TITLE_PROMPT_MAX)));
  assert.ok(!p.includes('a'.repeat(TITLE_PROMPT_MAX + 1)));
});

test('unnamed session with a prompt gets a generated title, not its prompt or folder', async () => {
  const { m, calls, cwd } = setup(async () => 'Echo greeting test\n');
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
  assert.equal(s.title, 'New session'); // neither the folder nor the prompt, until the title arrives
  await until(() => m.get(s.id)!.title === 'Echo greeting test');
  await until(() => m.get(s.id)!.state === 'done');
  await m.prompt(s.id, 'echo again');
  await until(() => m.get(s.id)!.state === 'done');
  assert.equal(calls.length, 1); // prompt 2: no rewrite yet
  assert.ok(calls[0].includes('echo hi'));
  m.end(s.id);
});

test('a typed name is never replaced and no call is made', async () => {
  const { m, calls, cwd } = setup(async () => 'Generated');
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo hi', title: 'My name' });
  await until(() => m.get(s.id)!.state === 'done');
  assert.equal(m.get(s.id)!.title, 'My name');
  assert.equal(calls.length, 0);
  m.end(s.id);
});

test('session started without a prompt is titled from its first prompt', async () => {
  const { m, calls, cwd } = setup(async () => 'From first prompt');
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  assert.equal(calls.length, 0);
  await m.prompt(s.id, 'echo first');
  await until(() => m.get(s.id)!.title === 'From first prompt');
  assert.ok(calls[0].includes('echo first'));
  m.end(s.id);
});

test('a rename while the title is being made wins', async () => {
  let release!: (v: string) => void;
  const { m, calls, cwd } = setup(() => new Promise((r) => { release = r; }));
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
  await until(() => calls.length === 1);
  m.rename(s.id, 'Picked by me');
  release('Generated late');
  await new Promise((r) => setTimeout(r, 50));
  assert.equal(m.get(s.id)!.title, 'Picked by me');
  m.end(s.id);
});

test('the title is written again after the 3rd and 6th prompt, from the prompts so far and the current title', async () => {
  let n = 0;
  const { m, calls, cwd } = setup(async () => `Title ${++n}`);
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo one' });
  await until(() => m.get(s.id)!.title === 'Title 1');
  for (const t of ['echo two', 'echo three', 'echo four', 'echo five', 'echo six', 'echo seven']) {
    await until(() => m.get(s.id)!.state === 'done');
    await m.prompt(s.id, t);
  }
  await until(() => m.get(s.id)!.title === 'Title 3');
  assert.equal(calls.length, 3);
  assert.ok(calls[1].includes('echo one') && calls[1].includes('echo three') && calls[1].includes('The current title is "Title 1"'));
  assert.ok(!calls[0].includes('current title'));
  m.end(s.id);
});

test('a failed or empty answer is retried on the next prompt', async () => {
  let fail = true;
  const { m, calls, cwd } = setup(async () => { if (fail) throw new Error('boom'); return 'Works now'; });
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
  await until(() => calls.length === 1 && m.get(s.id)!.state === 'done');
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(m.get(s.id)!.title, 'New session');
  fail = false;
  await m.prompt(s.id, 'echo again');
  await until(() => m.get(s.id)!.title === 'Works now');
  assert.equal(calls.length, 2);
  m.end(s.id);
});

test('a failed or empty answer keeps the current title', async () => {
  for (const titler of [async () => { throw new Error('boom'); }, async () => '  ']) {
    const { m, calls, cwd } = setup(titler);
    const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
    await until(() => calls.length === 1 && m.get(s.id)!.state === 'done');
    await new Promise((r) => setTimeout(r, 20));
    assert.equal(m.get(s.id)!.title, 'New session');
    m.end(s.id);
  }
});

test('no titler: the title stays New session', async () => {
  const { m, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
  await until(() => m.get(s.id)!.state === 'done');
  assert.equal(m.get(s.id)!.title, 'New session');
  m.end(s.id);
});
