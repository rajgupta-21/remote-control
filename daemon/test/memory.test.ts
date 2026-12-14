import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { tempDir } from './helpers.ts';
import { claudeSlug, MEMORY_MAX, projectMemory, withLine } from '../src/memory.ts';

function project() {
  const home = tempDir('rc-mem-home-');
  const cwd = join(tempDir('rc-mem-proj-'), 'shop');
  mkdirSync(join(cwd, '.kiro', 'steering'), { recursive: true });
  writeFileSync(join(cwd, 'CLAUDE.md'), '# Shop\nRun tests with npm test.');
  const mem = join(home, '.claude', 'projects', claudeSlug(cwd), 'memory');
  mkdirSync(mem, { recursive: true });
  writeFileSync(join(mem, 'MEMORY.md'), '- [Temp](temp.md) index only');
  writeFileSync(join(mem, 'temp.md'), '---\nname: Temp folder hygiene\ndescription: keep /tmp clean\ntype: feedback\n---\nNever fill /tmp; clean temp dirs in finally.');
  writeFileSync(join(cwd, '.kiro', 'steering', 'style.md'), '---\ninclusion: always\n---\nUse tabs.');
  writeFileSync(join(cwd, '.kiro', 'steering', 'manual.md'), '---\ninclusion: manual\n---\nOnly when asked.');
  return { home, cwd };
}

const notes = [{ title: 'Stop rules', text: 'Stop by sending count 0', from: 'decision' as const }, { title: 'Colours', text: 'Brand palette', from: 'note' as const }];

test("kiro gets rc notes and Claude's memory (CLAUDE.md, memory files, never the index)", () => {
  const { home, cwd } = project();
  const m = projectMemory({ cwd, cli: 'kiro', notes, home });
  assert.deepEqual(m.items, [
    { title: 'Stop rules', from: 'decision' }, { title: 'Colours', from: 'note' },
    { title: 'CLAUDE.md', from: 'claude' }, { title: 'Temp folder hygiene', from: 'claude' },
  ]);
  assert.match(m.text, /^What rc remembers about this project/);
  assert.match(m.text, /Never fill \/tmp/);
  assert.ok(!m.text.includes('index only'));
  assert.ok(!m.text.includes('Use tabs'), "Kiro's own files are not repeated");
});

test('claude gets rc notes and Kiro steering (not manual ones), never its own files', () => {
  const { home, cwd } = project();
  const m = projectMemory({ cwd, cli: 'claude', notes: [], home });
  assert.deepEqual(m.items, [{ title: 'style', from: 'kiro' }]);
  assert.ok(!m.text.includes('Only when asked'));
  assert.ok(!m.text.includes('npm test'));
});

test('nothing to remember → empty; the budget holds and rc notes cannot crowd out the other CLI', () => {
  const empty = tempDir('rc-mem-proj-');
  assert.deepEqual(projectMemory({ cwd: empty, cli: 'claude', notes: [], home: empty }), { text: '', items: [] });
  const { home, cwd } = project();
  const many = Array.from({ length: 60 }, (_, i) => ({ title: `Note ${i}`, text: 'x'.repeat(400), from: 'note' as const }));
  const m = projectMemory({ cwd, cli: 'kiro', notes: many, home });
  assert.ok(m.text.length <= MEMORY_MAX, String(m.text.length));
  assert.ok(m.items.some((i) => i.from === 'claude'));
  assert.ok(m.items.filter((i) => i.from === 'note').length > 5, 'the rest of the budget goes back to notes');
});

test('withLine: adds the code map line after the memory, or alone; nothing to add leaves it as it was', () => {
  const mem = { text: 'What rc remembers:\n- Note: x', items: [{ title: 'x', from: 'note' as const }] };
  assert.deepEqual(withLine(mem, ''), mem);
  assert.deepEqual(withLine(mem, 'This project has an rc code map.'), { text: 'What rc remembers:\n- Note: x\n\nThis project has an rc code map.', items: mem.items });
  assert.deepEqual(withLine({ text: '', items: [] }, 'Map.'), { text: 'Map.', items: [] });
});
