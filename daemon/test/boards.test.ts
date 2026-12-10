import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { Boards, commentsPrompt } from '../src/boards.ts';
import { RcError } from '../src/errors.ts';

function project() {
  const cwd = mkdtempSync(join(tmpdir(), 'rc-board-'));
  // one design with two ready versions
  const dir = join(cwd, '.rc', 'artifacts', 'login-abc123');
  mkdirSync(join(dir, 'v1'), { recursive: true });
  mkdirSync(join(dir, 'v2'), { recursive: true });
  writeFileSync(join(dir, 'meta.json'), JSON.stringify({ id: 'login-abc123', title: 'Login', kind: 'screen', createdAt: '', updatedAt: '', versions: [1, 2] }));
  writeFileSync(join(dir, 'v1', 'index.html'), '<p>v1</p>');
  writeFileSync(join(dir, 'v2', 'index.html'), '<p>v2</p>');
  return { cwd, b: new Boards(cwd) };
}
const owner = { name: 'Owner', role: 'owner' as const };

test('create, list, get, delete', () => {
  const { b } = project();
  const board = b.create('Checkout flow');
  assert.equal(board.version, 1);
  assert.deepEqual(b.list().map((x) => [x.title, x.frames, x.openComments]), [['Checkout flow', 0, 0]]);
  assert.equal(b.get(board.id).board.title, 'Checkout flow');
  b.delete(board.id);
  assert.deepEqual(b.list(), []);
  assert.throws(() => b.get(board.id), (e) => e instanceof RcError && e.code === 'not_found');
});

test('board ids cannot escape the boards folder', () => {
  const { b } = project();
  for (const id of ['../x', '..', 'a/b', '']) assert.throws(() => b.get(id), /board/);
});

test('apply: ops run in order, all or nothing, version +1, snapshots kept', () => {
  const { b } = project();
  const { id } = b.create('Flow');
  const r = b.apply(id, [
    { op: 'addFrame', frame: { id: 'f1', title: 'Login', source: { kind: 'html', artifactId: 'login-abc123', version: 1 } } },
    { op: 'addFrame', frame: { id: 'f2', title: 'Home', source: { kind: 'wireframe', nodes: [] } } },
    { op: 'addLink', link: { from: 'f1', to: 'f2', label: 'sign in' } },
    { op: 'updateFrame', frameId: 'f1', set: { x: 100, y: 40 } },
  ]);
  assert.equal(r.version, 2);
  assert.equal(r.frames.length, 2);
  assert.equal(r.frames[0]!.x, 100);
  assert.equal(r.frames[0]!.status, 'draft');
  assert.equal(r.frames[0]!.device, 'phone');
  assert.equal(r.links[0]!.label, 'sign in');
  // a bad op in the middle → nothing applied
  assert.throws(() => b.apply(id, [{ op: 'updateFrame', frameId: 'f1', set: { title: 'Changed' } }, { op: 'removeFrame', frameId: 'nope' }]), /frame/);
  const again = b.get(id).board;
  assert.equal(again.version, 2);
  assert.equal(again.frames[0]!.title, 'Login');
  assert.deepEqual(b.history(id).map((v) => v.version), [2, 1]);
});

test('two quick edits to different frames both survive', () => {
  const { b } = project();
  const { id } = b.create('Flow');
  b.apply(id, [{ op: 'addFrame', frame: { id: 'f1' } }, { op: 'addFrame', frame: { id: 'f2' } }]);
  b.apply(id, [{ op: 'updateFrame', frameId: 'f1', set: { x: 1 } }]);
  b.apply(id, [{ op: 'updateFrame', frameId: 'f2', set: { x: 2 } }]);
  const f = b.get(id).board.frames;
  assert.deepEqual(f.map((x) => x.x), [1, 2]);
});

test('removing a frame removes its links', () => {
  const { b } = project();
  const { id } = b.create('Flow');
  b.apply(id, [{ op: 'addFrame', frame: { id: 'f1' } }, { op: 'addFrame', frame: { id: 'f2' } }, { op: 'addLink', link: { from: 'f1', to: 'f2' } }]);
  const r = b.apply(id, [{ op: 'removeFrame', frameId: 'f2' }]);
  assert.equal(r.links.length, 0);
});

test('limits and field checks', () => {
  const { b } = project();
  const { id } = b.create('Flow');
  assert.throws(() => b.apply(id, [{ op: 'addLink', link: { from: 'x', to: 'y' } }]), /frame/);
  assert.throws(() => b.apply(id, [{ op: 'nope' } as any]), /unknown op/);
  assert.throws(() => b.apply(id, Array.from({ length: 101 }, () => ({ op: 'rename', title: 'x' }))), /100/);
  assert.throws(() => b.apply(id, [{ op: 'addFrame', frame: { source: { kind: 'image', dataUrl: 'javascript:alert(1)' } } }]), /image/);
  assert.throws(() => b.apply(id, [{ op: 'addFrame', frame: { source: { kind: 'html', artifactId: '../../etc', version: 1 } } }]), /design/);
  const big = { op: 'addFrame' as const, frame: { source: { kind: 'wireframe' as const, nodes: Array.from({ length: 2001 }, (_, i) => ({ id: `n${i}`, type: 'rect', x: 0, y: 0, w: 1, h: 1, props: {} })) } } };
  assert.throws(() => b.apply(id, [big]), /2000/);
  const r = b.apply(id, [{ op: 'rename', title: 'x'.repeat(500) }]);
  assert.equal(r.title.length, 200);
});

test('a deleted design leaves the frame marked missing, not a crash', () => {
  const { b, cwd } = project();
  const { id } = b.create('Flow');
  b.apply(id, [{ op: 'addFrame', frame: { id: 'f1', source: { kind: 'html', artifactId: 'login-abc123', version: 2 } } }]);
  assert.equal(b.get(id).board.frames[0]!.missing, undefined);
  rmSync(join(cwd, '.rc', 'artifacts', 'login-abc123'), { recursive: true });
  assert.equal(b.get(id).board.frames[0]!.missing, true);
});

test('restore makes an old state the newest version', () => {
  const { b } = project();
  const { id } = b.create('Flow');
  b.apply(id, [{ op: 'rename', title: 'Two' }]);
  b.apply(id, [{ op: 'rename', title: 'Three' }]);
  const r = b.restore(id, 2);
  assert.equal(r.title, 'Two');
  assert.equal(r.version, 4);
});

test('comments: add, reply, resolve; text cleaned and capped; frameVersion recorded', () => {
  const { b } = project();
  const { id } = b.create('Flow');
  b.apply(id, [{ op: 'addFrame', frame: { id: 'f1', source: { kind: 'html', artifactId: 'login-abc123', version: 1 } } }]);
  const c = b.addComment(id, { frameId: 'f1', anchor: { selector: 'button.primary', x: 0.5, y: 2 }, text: '  Make it bigger‮  ', author: { name: 'Ana\u0007', role: 'commenter' } });
  assert.equal(c.text, 'Make it bigger');
  assert.equal(c.author.name, 'Ana');
  assert.equal(c.anchor.y, 1); // clamped into the frame
  assert.equal(c.frameVersion, 1);
  b.reply(id, c.id, 'Agreed', owner);
  const r = b.resolve(id, c.id, true);
  assert.equal(r.resolved, true);
  assert.equal(r.replies[0]!.text, 'Agreed');
  assert.equal(b.list()[0]!.openComments, 0);
  assert.throws(() => b.addComment(id, { frameId: 'nope', anchor: { x: 0, y: 0 }, text: 'x', author: owner }), /frame/);
  assert.throws(() => b.addComment(id, { frameId: 'f1', anchor: { x: 0, y: 0 }, text: '   ', author: owner }), /empty/);
  assert.equal(b.addComment(id, { frameId: 'f1', anchor: { x: 0, y: 0 }, text: 'y'.repeat(5000), author: owner }).text.length, 4000);
});

test('script and HTML in comments are stored as plain text (the page shows text only)', () => {
  const { b } = project();
  const { id } = b.create('Flow');
  b.apply(id, [{ op: 'addFrame', frame: { id: 'f1' } }]);
  const c = b.addComment(id, { frameId: 'f1', anchor: { x: 0, y: 0 }, text: '<script>alert(1)</script><img src=x onerror=alert(2)>', author: owner });
  assert.equal(c.text, '<script>alert(1)</script><img src=x onerror=alert(2)>');
  const html = b.exportHtml(id);
  assert.ok(!html.includes('<script>alert'));
});

test('commentsPrompt builds the exact notes for the agent', () => {
  const notes = commentsPrompt([
    { text: 'Make the button bigger', anchor: { selector: 'button.primary', x: 0.5, y: 0.8 }, author: { name: 'Ana', role: 'commenter' } },
    { text: 'Use our blue', anchor: { x: 0.1, y: 0.1 }, author: { name: 'Owner', role: 'owner' } },
  ] as any);
  assert.deepEqual(notes, [
    'Ana (client) about `button.primary`: Make the button bigger',
    'Owner at 10% from the left, 10% from the top: Use our blue',
  ]);
});

test('markSent moves the frame to the new version and marks open comments sent', () => {
  const { b } = project();
  const { id } = b.create('Flow');
  b.apply(id, [{ op: 'addFrame', frame: { id: 'f1', source: { kind: 'html', artifactId: 'login-abc123', version: 1 } } }]);
  b.addComment(id, { frameId: 'f1', anchor: { x: 0, y: 0 }, text: 'a', author: owner });
  const done = b.addComment(id, { frameId: 'f1', anchor: { x: 0, y: 0 }, text: 'b', author: owner });
  b.resolve(id, done.id, true);
  assert.equal(b.openComments(id, 'f1').length, 1);
  b.markSent(id, 'f1', 3);
  const g = b.get(id);
  assert.equal((g.board.frames[0]!.source as any).version, 3);
  assert.equal(g.board.frames[0]!.status, 'in_review');
  assert.ok(g.comments.find((c) => c.text === 'a')!.sentAt);
  assert.equal(g.comments.find((c) => c.text === 'b')!.sentAt, undefined);
});

test('decisions are appended (never edited) and set the frame status; export lists them', () => {
  const { b } = project();
  const { id } = b.create('Flow');
  b.apply(id, [{ op: 'addFrame', frame: { id: 'f1', title: 'Login', source: { kind: 'html', artifactId: 'login-abc123', version: 2 } } }]);
  b.decide(id, 'f1', 'changes_requested', 'Ana', 'too small');
  const { approval, board } = b.decide(id, 'f1', 'approved', 'Ana', 'looks good');
  assert.equal(approval.version, 2);
  assert.equal(board.frames[0]!.status, 'approved');
  assert.deepEqual(b.get(id).approvals.map((a) => a.decision), ['changes_requested', 'approved']);
  const html = b.exportHtml(id);
  assert.match(html, /Login/);
  assert.match(html, /approved/);
  assert.match(html, /looks good/);
  assert.match(html, /version 2/);
});

test('comment task link is saved', () => {
  const { b } = project();
  const { id } = b.create('Flow');
  b.apply(id, [{ op: 'addFrame', frame: { id: 'f1' } }]);
  const c = b.addComment(id, { frameId: 'f1', anchor: { x: 0, y: 0 }, text: 'x', author: owner });
  assert.deepEqual(b.setTask(id, c.id, { kind: 'issue', url: 'https://github.com/o/r/issues/1' }).task, { kind: 'issue', url: 'https://github.com/o/r/issues/1' });
});

test('only the last 50 versions are kept', () => {
  const { b, cwd } = project();
  const { id } = b.create('Flow');
  for (let i = 0; i < 60; i++) b.apply(id, [{ op: 'rename', title: `t${i}` }]);
  assert.equal(readdirSync(join(cwd, '.rc', 'boards', id, 'versions')).length, 50);
});

test('boards are kept out of git by default (.git/info/exclude), once', async () => {
  const { execFileSync } = await import('node:child_process');
  const { readFileSync } = await import('node:fs');
  const { cwd, b } = project();
  execFileSync('git', ['init', '-q'], { cwd });
  b.create('One');
  b.create('Two');
  const lines = readFileSync(join(cwd, '.git', 'info', 'exclude'), 'utf8').split('\n');
  assert.equal(lines.filter((l) => l === '.rc/boards/').length, 1);
});
