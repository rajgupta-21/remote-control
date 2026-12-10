import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { tempHome, until } from './helpers.ts';
import { BoardAi, PR_STEP, aiPrompt, buildPrompt, exportSite, type AiEvent, type AiHost } from '../src/boardai.ts';
import { Boards } from '../src/boards.ts';
import { RunEngine, type RunHost } from '../src/runs.ts';

function project() {
  tempHome();
  const cwd = mkdtempSync(join(tmpdir(), 'rc-ai-'));
  const art = join(cwd, '.rc', 'artifacts', 'login-abc123');
  mkdirSync(join(art, 'v1'), { recursive: true });
  writeFileSync(join(art, 'meta.json'), JSON.stringify({ id: 'login-abc123', title: 'Login', kind: 'screen', createdAt: '', updatedAt: '', versions: [1] }));
  writeFileSync(join(art, 'v1', 'index.html'), '<p>login</p>');
  const boards = new Boards(cwd);
  const b = boards.create('App');
  boards.apply(b.id, [
    { op: 'addFrame', frame: { id: 'w1', title: 'Home', source: { kind: 'wireframe', nodes: [{ id: 'n1', type: 'kit', x: 0, y: 0, w: 390, h: 56, props: { kind: 'header', label: 'Home' } }] } } },
    { op: 'addFrame', frame: { id: 'h1', title: 'Login', status: 'approved', source: { kind: 'html', artifactId: 'login-abc123', version: 1 } } },
  ]);
  return { cwd, boards, boardId: b.id };
}

/** A fake agent: on start, writes `result` (JSON or raw text) to the file named in the prompt. */
function fakeHost(result: unknown, o: { write?: boolean } = {}) {
  const started: any[] = [];
  let end!: () => void;
  const ended = new Promise<void>((r) => { end = r; });
  const host: AiHost = {
    start: async (s) => {
      started.push(s);
      const file = /to the file (\S+)\./.exec(s.prompt)![1]!;
      if (o.write !== false) writeFileSync(join(s.cwd, file), typeof result === 'string' ? result : JSON.stringify(result));
      setTimeout(end, 5);
      return 'sess1';
    },
    turnEnded: async () => { await ended; return 'done'; },
    startDesign: async () => ({ artifactId: 'login-abc123', version: 1, sessionId: 'd1' }),
  };
  return { host, started };
}
function engineFor(h: AiHost) {
  const runHost: RunHost = { start: async () => 's', prompt: async () => 'done', cancel: () => {}, onState: () => () => {}, cost: () => undefined, filesChanged: () => 0, lastReply: () => '' };
  return new BoardAi({ host: h, runs: new RunEngine({ host: runHost }) });
}
const nextDone = (ai: BoardAi) => new Promise<AiEvent>((r) => ai.once('done', r));

test('fill: the prompt names the output file; valid nodes replace the wireframe', async () => {
  const p = project();
  const { host, started } = fakeHost({ nodes: [{ id: 'a', type: 'kit', x: 16, y: 80, w: 358, h: 44, props: { kind: 'input', label: 'Email' } }] });
  const ai = engineFor(host);
  const done = nextDone(ai);
  await ai.run(p.cwd, p.boardId, { action: 'fill', frameId: 'w1', prompt: 'a login form' });
  const e = await done;
  assert.equal(e.ok, true, e.message);
  assert.match(started[0].prompt, /^Design a low-fidelity wireframe for the screen "Home" \(390×844 px, phone\)\.\nRequest: a login form\n/);
  assert.equal(started[0].title, 'Board AI: fill');
  const f = p.boards.get(p.boardId).board.frames.find((x) => x.id === 'w1')!;
  assert.equal((f.source as any).nodes[0].props.label, 'Email');
});

test('bad or missing output fails with a readable reason and changes nothing', async () => {
  const p = project();
  for (const [result, write, why] of [['not json', true, /not valid JSON/], [{ nodes: 'x' }, true, /nodes/], [{}, false, /didn't write/]] as const) {
    const ai = engineFor(fakeHost(result, { write }).host);
    const done = nextDone(ai);
    await ai.run(p.cwd, p.boardId, { action: 'fill', frameId: 'w1', prompt: 'x' });
    const e = await done;
    assert.equal(e.ok, false);
    assert.match(e.message!, why);
  }
  assert.equal((p.boards.get(p.boardId).board.frames[0]!.source as any).nodes.length, 1);
});

test('sketch without a result says the agent may not read images', async () => {
  const p = project();
  const ai = engineFor(fakeHost({}, { write: false }).host);
  const done = nextDone(ai);
  await ai.run(p.cwd, p.boardId, { action: 'sketch', image: 'data:image/png;base64,iVBORw0KGgo=' });
  assert.match((await done).message!, /may not be able to read images/);
  await assert.rejects(ai.run(p.cwd, p.boardId, { action: 'sketch', image: 'data:text/html;base64,PGI+' }), /PNG/);
});

test('states adds three frames linked from the original', () => {
  const p = project();
  const ai = engineFor(fakeHost({}).host);
  const frame = p.boards.get(p.boardId).board.frames[0]!;
  const r = ai.applyResult(p.cwd, p.boardId, 'states', { frames: ['loading', 'empty', 'error'].map((s) => ({ state: s, title: `Home — ${s}`, nodes: [] })) }, frame);
  const b = p.boards.get(p.boardId).board;
  assert.equal(r.frameIds!.length, 3);
  assert.deepEqual(b.links.map((l) => l.label), ['loading', 'empty', 'error']);
  assert.ok(b.links.every((l) => l.from === 'w1'));
});

test('review adds Reviewer comments only on real frames', () => {
  const p = project();
  const ai = engineFor(fakeHost({}).host);
  ai.applyResult(p.cwd, p.boardId, 'review', { comments: [{ frameId: 'w1', x: 0.5, y: 0.1, text: 'Header text is low contrast' }, { frameId: 'nope', x: 0, y: 0, text: 'x' }] });
  const cs = p.boards.get(p.boardId).comments;
  assert.equal(cs.length, 1);
  assert.deepEqual(cs[0]!.author, { name: 'Reviewer', role: 'reviewer' });
});

test('sitemap makes one frame per page and arrows between them', () => {
  const p = project();
  const ai = engineFor(fakeHost({}).host);
  const r = ai.applyResult(p.cwd, p.boardId, 'sitemap', { pages: [{ id: 'home', title: 'Home', route: '/' }, { id: 'set', title: 'Settings', route: '/settings', device: 'desktop' }], links: [{ from: 'home', to: 'set', label: 'gear' }, { from: 'home', to: 'ghost' }] });
  const b = p.boards.get(p.boardId).board;
  assert.equal(r.frameIds!.length, 2);
  assert.equal(b.frames.length, 4);
  assert.equal(b.links.length, 1);
  assert.equal(b.frames.at(-1)!.device, 'desktop');
});

test('components and plan', () => {
  const p = project();
  const ai = engineFor(fakeHost({}).host);
  ai.applyResult(p.cwd, p.boardId, 'components', { components: [{ name: 'PrimaryButton', description: 'Main call to action', w: 160, h: 44 }] });
  assert.equal(p.boards.get(p.boardId).board.components![0]!.name, 'PrimaryButton');
  const r = ai.applyResult(p.cwd, p.boardId, 'plan', { steps: [{ title: 'Button', prompt: 'Make a shared button' }, { title: 'Empty', prompt: '' }] });
  assert.deepEqual(r.plan!.steps, [{ title: 'Button', prompt: 'Make a shared button' }]);
});

test('hifi asks Design Studio for a polished version and links the new frame', async () => {
  const p = project();
  const { host } = fakeHost({});
  let asked: any;
  host.startDesign = async (_cwd, m) => { asked = m; return { artifactId: 'login-abc123', version: 1, sessionId: 'd1' }; };
  host.turnEnded = async () => 'done';
  const ai = engineFor(host);
  const done = nextDone(ai);
  await ai.run(p.cwd, p.boardId, { action: 'hifi', frameId: 'w1' });
  const e = await done;
  assert.equal(e.ok, true, e.message);
  assert.match(asked.request, /high-fidelity version of this wireframe[\s\S]*header "Home"/);
  const b = p.boards.get(p.boardId).board;
  assert.equal(b.links.at(-1)!.label, 'hi-fi');
  assert.equal(b.frames.at(-1)!.source.kind, 'html');
});

test('helpers check their inputs', async () => {
  const p = project();
  const ai = engineFor(fakeHost({}).host);
  await assert.rejects(ai.run(p.cwd, p.boardId, { action: 'nope' }), /action must be/);
  await assert.rejects(ai.run(p.cwd, p.boardId, { action: 'fill' }), /pick a frame/);
  await assert.rejects(ai.run(p.cwd, p.boardId, { action: 'fill', frameId: 'h1', prompt: 'x' }), /wireframe/);
  await assert.rejects(ai.run(p.cwd, p.boardId, { action: 'fill', frameId: 'w1' }), /describe/);
});

test('aiPrompt for review lists design files and wireframes', () => {
  const p = project();
  const frames = p.boards.get(p.boardId).board.frames;
  const t = aiPrompt('review', { out: 'out.json', frames });
  assert.match(t, /Frame h1 "Login" \(390×844, design file \.rc\/artifacts\/login-abc123\/v1\/index\.html\)/);
  assert.match(t, /Frame w1 "Home"[\s\S]*- header "Home" at 0,0 size 390×56/);
  assert.match(t, /Write ONLY valid JSON .* to the file out\.json\./);
});

test('build: one worktree run per approved frame, 2 at a time; frame gets the session and PR', async () => {
  const p = project();
  p.boards.apply(p.boardId, [{ op: 'addFrame', frame: { id: 'h2', status: 'approved', title: 'Two' } }, { op: 'addFrame', frame: { id: 'h3', status: 'approved', title: 'Three' } }]);
  const started: any[] = [];
  const finishers: (() => void)[] = [];
  const runHost: RunHost = {
    start: async (o) => { started.push(o); return `s${started.length}`; },
    prompt: (_sid, text) => new Promise((r) => { finishers.push(() => r('done')); void text; }),
    cancel: () => {}, onState: () => () => {}, cost: () => undefined, filesChanged: () => 2,
    lastReply: () => 'Opened it.\nhttps://github.com/o/r/pull/42',
  };
  const ai = new BoardAi({ host: fakeHost({}).host, runs: new RunEngine({ host: runHost }) });
  assert.deepEqual(ai.build(p.cwd, p.boardId), { queued: 3 });
  await until(() => started.length === 2);
  assert.equal(started[0].worktree, true);
  assert.match(started[0].title, /^Build: /);
  // finish whatever step is waiting until a run completes and the third build starts
  await until(() => { while (finishers.length) finishers.shift()!(); return started.length === 3; }, 5000);
  await until(() => p.boards.get(p.boardId).board.frames.find((f) => f.id === 'h1')!.task?.pr === 'https://github.com/o/r/pull/42');
  assert.throws(() => ai.build(p.cwd, p.boardId, { frameIds: [] }), /no approved/);
});

test('buildPrompt and the PR step', () => {
  const p = project();
  const f = p.boards.get(p.boardId).board.frames.find((x) => x.id === 'h1')!;
  assert.match(buildPrompt(f, 'App', p.cwd), /^Implement the screen "Login" from the board "App" in this project's real code, using the approved design in \/.*\/\.rc\/artifacts\/login-abc123\/v1\/index\.html/);
  assert.match(PR_STEP, /gh pr create/);
});

test('exportSite embeds the board safely: a </script> in a title cannot break out', () => {
  const p = project();
  p.boards.apply(p.boardId, [{ op: 'rename', title: '</script><script>alert(1)</script>' }]);
  const html = exportSite('<html><body><script>/*app*/</script></body></html>', p.cwd, p.boardId);
  assert.ok(!html.includes('</script><script>alert(1)'));
  assert.match(html, /window\.RC_STATIC = \{/);
  assert.match(html, /"login-abc123@1"/);
});

test('I7: $-patterns in board text cannot break the exported page', () => {
  const p = project();
  p.boards.apply(p.boardId, [{ op: 'rename', title: "$'$&alert(1)//" }]);
  const page = '<html><body><script>/*app*/</script></body></html>';
  const html = exportSite(page, p.cwd, p.boardId);
  assert.equal(html.match(/<script>/g)!.length, 2);
  assert.ok(html.includes("$'$&alert(1)//"));
  assert.ok(html.endsWith('<script>/*app*/</script></body></html>'));
});

test('I4: the build prompt names the design by its absolute path (worktrees lack .rc/)', () => {
  const p = project();
  const f = p.boards.get(p.boardId).board.frames.find((x) => x.id === 'h1')!;
  assert.ok(buildPrompt(f, 'App', p.cwd).includes(join(p.cwd, '.rc', 'artifacts', 'login-abc123', 'v1', 'index.html')));
});

test('I3: queued builds start when any run (not only a build) finishes; the queue can be cleared', async () => {
  const p = project();
  const finishers: (() => void)[] = [];
  const started: any[] = [];
  const runHost: RunHost = { start: async (o) => { started.push(o); return `s${started.length}`; }, prompt: () => new Promise((r) => finishers.push(() => r('done'))), cancel: () => {}, onState: () => () => {}, cost: () => undefined, filesChanged: () => 0, lastReply: () => '' };
  const runs = new RunEngine({ host: runHost });
  const sched = (id: string) => ({ id, name: id, cwd: p.cwd, cli: 'x', steps: [{ prompt: 'p', continueOnFailure: false, passSummary: false }], askBefore: 'risky', worktree: false, rule: { kind: 'time', cron: '0 0 1 1 *' }, budget: { maxMinutes: 30 }, missed: 'skip', approvalTimeoutMin: 30, enabled: true, createdAt: '', updatedAt: '' }) as any;
  await runs.execute(sched('a'), 'manual');
  await runs.execute(sched('b'), 'manual');
  const ai = new BoardAi({ host: fakeHost({}).host, runs });
  assert.deepEqual(ai.build(p.cwd, p.boardId), { queued: 1 });
  assert.equal(ai.queued(p.boardId), 1);
  await until(() => finishers.length === 2);
  finishers.shift()!(); // a scheduled (non-build) run finishes
  await until(() => started.some((s) => /^Build: /.test(s.title)));
  assert.equal(ai.queued(p.boardId), 0);
  // clearing
  p.boards.apply(p.boardId, [{ op: 'addFrame', frame: { id: 'h9', status: 'approved', title: 'Nine' } }]);
  ai.build(p.cwd, p.boardId, { frameIds: ['h9'] });
  assert.equal(ai.cancelQueued(p.boardId), 1);
  assert.equal(ai.queued(p.boardId), 0);
});

test('I5: a helper that never finishes times out and can be cancelled', async () => {
  const keepAlive = setInterval(() => {}, 1000); // the daemon's server keeps the loop alive; here we must
  const p = project();
  const cancelled: string[] = [];
  const host: AiHost = { start: async () => 'sess9', turnEnded: () => new Promise(() => {}), startDesign: async () => ({ artifactId: 'x', version: 1, sessionId: 'd' }), cancel: (id) => cancelled.push(id) };
  const ai = new BoardAi({ host, runs: new RunEngine({ host: { start: async () => 's', prompt: async () => 'done', cancel: () => {}, onState: () => () => {}, cost: () => undefined, filesChanged: () => 0, lastReply: () => '' } }), timeoutMs: 50 });
  const done = nextDone(ai);
  await ai.run(p.cwd, p.boardId, { action: 'components' });
  const e = await done;
  assert.equal(e.ok, false);
  assert.match(e.message!, /took too long/);
  assert.deepEqual(cancelled, ['sess9']);
  const ai2 = new BoardAi({ host, runs: new RunEngine({ host: { start: async () => 's', prompt: async () => 'done', cancel: () => {}, onState: () => () => {}, cost: () => undefined, filesChanged: () => 0, lastReply: () => '' } }) });
  const done2 = nextDone(ai2);
  const { jobId } = await ai2.run(p.cwd, p.boardId, { action: 'components' });
  ai2.cancel(jobId);
  assert.match((await done2).message!, /cancelled/i);
  clearInterval(keepAlive);
});
