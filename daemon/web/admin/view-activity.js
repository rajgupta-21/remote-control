// Activity: the AI sessions on this computer and how much they were used. Loaded only when this screen opens.
import { h, clear, ago, clock } from './dom.js';
import { call } from './api.js';
import { card, pill, empty, loadInto, stateLevel, STATE_WORDS } from './ui.js';

function bar(value, max) {
  const w = max > 0 ? Math.max(2, Math.round((value / max) * 100)) : 0;
  const inner = h('span', { class: 'bar-fill' });
  inner.style.width = `${w}%`;
  return h('span', { class: 'bar' }, inner);
}

export function activity(root) {
  const sess = h('div');
  const use = h('div');
  clear(root,
    h('div', { class: 'page-head' }, h('h2', null, 'Activity')),
    card('Sessions', 'The newest 100 sessions. Titles come from the AI and are shown as plain text.', sess),
    card('Usage, last days', 'Prompts, tool calls and active time per day, read from the session files.', use));
  const a = loadInto(sess, () => call('GET', '/api/sessions'), (d, reload, at) => h('div', null,
    ...(d.sessions.length
      ? d.sessions.map((s) => h('div', { class: 'row' },
        pill(stateLevel(s.state), STATE_WORDS[s.state] || s.state),
        h('span', { class: 'grow ellipsis', title: s.title }, s.title || '(untitled)'),
        s.waiting ? pill('warn', `${s.waiting} waiting`) : null,
        h('span', { class: 'muted' }, s.project), h('span', { class: 'muted' }, s.cli),
        s.added || s.removed ? h('span', { class: 'muted' }, `+${s.added} −${s.removed}`) : null,
        h('span', { class: 'muted' }, ago(Date.parse(s.updatedAt)))))
      : [empty('No sessions yet. Start one from the phone app.')]),
    h('div', { class: 'row' }, h('button', { class: 'btn', onclick: reload }, 'Refresh'), h('span', { class: 'asof' }, `as of ${clock(at)}`))));
  const u = loadInto(use, () => call('GET', '/api/usage'), (d, reload) => {
    const days = d.days.slice().sort((x, y) => y.date.localeCompare(x.date));
    const max = Math.max(1, ...days.map((x) => x.prompts));
    return h('div', null,
      ...(days.length
        ? days.map((x) => h('div', { class: 'row' }, h('span', { class: 'day' }, x.date), bar(x.prompts, max), h('span', { class: 'grow' }, `${x.prompts} prompts · ${x.toolCalls} tool calls · ${x.filesChanged} files`), h('span', { class: 'muted' }, `${x.activeMinutes} min active`), x.costUsd ? h('span', { class: 'muted' }, `$${x.costUsd.toFixed(2)}`) : null))
        : [empty('No usage recorded yet.')]),
      h('div', { class: 'row' }, h('button', { class: 'btn', onclick: reload }, 'Refresh'), h('span', { class: 'asof' }, `as of ${clock(d.at)} (kept for 30 s)`)));
  });
  return () => { a.stop(); u.stop(); };
}
