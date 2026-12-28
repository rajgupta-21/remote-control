// Power: keep-awake, the lid switch, battery, and the sleep/wake timeline.
import { h, clear, dayTime, clock, span } from './dom.js';
import { store, onChange, call } from './api.js';
import { card, pill, awakeText, batteryText, loadInto, copyButton, empty, confirmDialog, serverConfirm, errorBox } from './ui.js';

const ERRORS = {
  unavailable: 'Windows could not be reached from here (PowerShell is missing or WSL interop is off).',
  timeout: 'Reading the Windows history took too long and was stopped.',
  'too-large': 'The Windows history was too large to read.',
  failed: 'Reading the Windows history failed.',
  'no-permission': 'Windows did not allow reading the history.',
  parse: 'The Windows history was in a form rc did not understand.',
  unsupported: 'Sleep history is only read on Windows (including WSL) in this version.',
};
const REASONS = {
  battery: 'The battery reached the critical level.',
  application: 'A program asked Windows to sleep.',
  idle: 'Windows slept because nothing was using the computer.',
  hibernate_timeout: 'Windows moved from sleep to hibernate.',
  lid: 'The lid was closed.',
  other: 'Windows did not give a reason.',
};

export function power(root) {
  const awakeBox = h('div');
  const lidMsg = h('div');
  const batteryBox = h('div');
  const histBox = h('div');
  const policyBox = h('div');

  function paint() {
    const s = store.snap;
    if (!s) { clear(awakeBox, h('div', { class: 'skeleton-block' })); return; }
    const a = awakeText(s.awake), b = batteryText(s.battery);
    clear(awakeBox,
      h('div', { class: 'row' }, pill(a.level, a.title), h('span', { class: 'grow' }, a.text)),
      h('div', { class: 'row' },
        h('label', { class: 'switch' },
          h('input', { type: 'checkbox', checked: s.awake.lidWanted !== false ? '' : null, onchange: toggleLid, id: 'lid' }),
          h('span', null, 'Keep running when the lid is closed')),
        s.awake.method ? h('span', { class: 'muted' }, `method: ${s.awake.method}`) : null));
    const box = awakeBox.querySelector('input');
    if (box) box.checked = s.awake.lidWanted !== false;
    clear(batteryBox, h('div', { class: 'row' }, pill(b.level, b.title), h('span', { class: 'grow' }, b.text), s.battery ? null : h('span', { class: 'muted' }, 'Not shown as 0%: rc simply cannot read it.')));
  }

  async function toggleLid(ev) {
    const on = ev.target.checked;
    clear(lidMsg);
    try {
      if (!on) {
        await serverConfirm('lid-off').then(async (c) => {
          const ok = await confirmDialog({ title: 'Turn off close-lid protection?', confirm: 'Turn off', danger: true, body: h('p', null, 'With protection off, closing the lid puts the computer to sleep. Running tasks stop and the phone loses its connection.') });
          if (!ok) throw new Error('cancelled');
          await call('POST', '/api/awake/lid', { on: false, confirmId: c.confirmId });
        });
      } else {
        await call('POST', '/api/awake/lid', { on: true });
      }
    } catch (e) {
      ev.target.checked = !on;
      if (e.message !== 'cancelled') clear(lidMsg, errorBox(e));
    }
  }

  const hist = loadInto(histBox, async () => ({ hist: await call('GET', '/api/power-history'), tl: await call('GET', '/api/timeline') }), ({ hist: r, tl }, reload, at) => h('div', null,
    r.ok
      ? (r.events.length
        ? h('div', null, ...r.events.map((e) => h('div', { class: 'row' }, pill(e.reason === 'battery' ? 'bad' : 'warn', 'Slept'), h('span', { class: 'grow' }, `${dayTime(Date.parse(e.at))}${e.wokeAt ? ` to ${dayTime(Date.parse(e.wokeAt))}` : ''}`), h('span', { class: 'muted' }, REASONS[e.reason] || ''), e.criticalBattery ? pill('bad', 'Critical battery') : null)))
        : empty('Windows recorded no sleep in the last 7 days.'))
      : h('div', { class: 'problem warn' }, ERRORS[r.error] || 'The sleep history is not available.'),
    h('h4', null, 'Times rc itself was paused'),
    ...(tl.pauses.length ? tl.pauses.map((p) => h('div', { class: 'row' }, pill('off', 'Paused'), h('span', { class: 'grow' }, `${clock(p.from)} to ${clock(p.to)}`), h('span', { class: 'muted' }, span((p.to - p.from) / 1000)))) : [empty('rc has not been paused in the last 24 hours.')]),
    h('div', { class: 'row' }, h('button', { class: 'btn', onclick: reload }, 'Refresh'), h('span', { class: 'asof' }, `as of ${clock(at)}`))));

  const ACTION = { nothing: 'does nothing', sleep: 'goes to sleep', hibernate: 'hibernates', shutdown: 'shuts down' };
  const pol = loadInto(policyBox, () => call('GET', '/api/battery-policy'), (r) => r.ok
    ? h('div', null,
      h('div', { class: 'row' }, pill(r.policy.criticalAction === 'nothing' ? 'warn' : 'ok', 'Read from Windows'), h('span', { class: 'grow' }, `On battery, at ${r.policy.criticalLevel ?? '?'}% the computer ${ACTION[r.policy.criticalAction] ?? 'does something unknown'}.`)),
      r.policy.criticalAction === 'sleep' || r.policy.criticalAction === 'hibernate' || r.policy.criticalAction === 'shutdown' ? h('p', { class: 'muted' }, 'rc stops running when that happens. Keep the charger plugged in during long tasks.') : h('p', { class: 'warn-text' }, 'With "do nothing" the battery can run empty and lose unsaved work.'))
    : h('p', { class: 'muted' }, r.error === 'unsupported' ? 'The critical battery level is only read on Windows (including WSL).' : 'Windows did not give the critical battery level.'));

  const cmd = 'powercfg /query SCHEME_CURRENT SUB_BATTERY';
  clear(root,
    h('div', { class: 'page-head' }, h('h2', null, 'Power')),
    h('div', { class: 'two' },
      card('Keep awake', 'Whether closing the lid stops your tasks. The same wording as the phone app.', awakeBox, lidMsg),
      card('Battery', 'Read by rc every minute.', batteryBox)),
    card('Sleep and wake history', 'Read from the Windows System log, only when this page is open. It cannot see a sleep that is happening right now.', histBox),
    card('Critical battery level', 'What Windows does when the battery gets very low. Read with powercfg /query, read-only.', policyBox,
      h('p', { class: 'warn-text' }, 'You run this yourself, in a Windows terminal. The portal never runs it.'),
      h('pre', { class: 'code', 'data-copy-source': '' }, cmd),
      copyButton('Copy command', () => cmd)));
  paint();
  const off = onChange(paint);
  return () => { off(); hist.stop(); pol.stop(); };
}
