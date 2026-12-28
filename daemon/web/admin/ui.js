// Shared pieces: cards, loading / error / stale states, confirm dialog, copy button, plain-words text.
import { h, clear, clock } from './dom.js';
import { ApiError, call } from './api.js';

export const LEVELS = { ok: 'ok', warn: 'warn', bad: 'bad', off: 'off' };

export function dot(level) { return h('span', { class: `dot ${level}`, 'aria-hidden': 'true' }); }

export function pill(level, text) { return h('span', { class: `pill ${level}` }, dot(level), text); }

export function card(title, hint, ...body) {
  return h('section', { class: 'card' },
    h('header', { class: 'card-head' }, h('h3', null, title), hint ? h('span', { class: 'hint', title: hint }, '?') : null),
    h('div', { class: 'card-body' }, ...body));
}

export function skeleton(lines = 3) {
  return h('div', { class: 'skeleton', 'aria-busy': 'true', 'aria-label': 'Loading' }, Array.from({ length: lines }, () => h('div', { class: 'sk-line' })));
}

export function errorBox(err, retry) {
  const text = err instanceof ApiError
    ? (err.status === 0 ? 'rc is not answering.' : err.code === 'session_expired' ? 'Session ended.' : `The computer answered with an error (${err.code}).`)
    : 'Something went wrong while showing this.';
  return h('div', { class: 'error-box', role: 'alert' }, h('p', null, text), retry ? h('button', { class: 'btn', onclick: retry }, 'Retry') : null);
}

export function empty(text) { return h('p', { class: 'empty' }, text); }

/**
 * Fills [el] with a loading skeleton, calls [load], then [render](data). On failure shows the error with Retry
 * (only this block fails; the rest of the page keeps working). Returns { reload, update(data) }.
 */
export function loadInto(el, load, render) {
  let alive = true;
  let seq = 0;
  async function reload() {
    const mine = ++seq;
    clear(el, skeleton());
    try {
      const data = await load();
      if (!alive || mine !== seq) return;
      clear(el, render(data, reload, new Date()));
    } catch (e) {
      if (!alive || mine !== seq) return;
      clear(el, errorBox(e, reload));
    }
  }
  void reload();
  return { reload, stop() { alive = false; } };
}

export function asOf(t) { return h('p', { class: 'asof' }, `as of ${clock(t)}`); }

/** Native <dialog>: resolves true on the confirm button, false otherwise. [body] is text or nodes. */
export function confirmDialog({ title, body, confirm, danger }) {
  return new Promise((resolve) => {
    const dlg = h('dialog', { class: 'dialog' });
    const done = (v) => { dlg.close(); dlg.remove(); resolve(v); };
    dlg.addEventListener('cancel', () => done(false));
    clear(dlg,
      h('h3', null, title),
      h('div', { class: 'dialog-body' }, body),
      h('div', { class: 'dialog-actions' },
        h('button', { class: 'btn', onclick: () => done(false) }, 'Cancel'),
        h('button', { class: `btn ${danger ? 'danger' : 'primary'}`, onclick: () => done(true) }, confirm)));
    document.body.append(dlg);
    dlg.showModal();
  });
}

/** Asks the daemon for a one-time confirmation for a risky action (the check that counts happens on the server). */
export async function serverConfirm(action) {
  const r = await call('POST', '/api/confirm', { action });
  return r;
}

/** Copies [getText()] and says so. If the browser refuses, the text is selected for a manual copy. */
export function copyButton(label, getText, { note, clearAfterMs } = {}) {
  const status = h('span', { class: 'copy-status', role: 'status' });
  const btn = h('button', {
    class: 'btn',
    onclick: async () => {
      const text = getText();
      if (!text) { status.textContent = 'Nothing to copy yet. Show the code first.'; return; }
      try {
        await navigator.clipboard.writeText(text);
        status.textContent = note || 'Copied.';
        if (clearAfterMs) setTimeout(() => navigator.clipboard.writeText('').catch(() => {}), clearAfterMs);
      } catch {
        status.textContent = 'Your browser blocked copying. Select the text and copy it yourself.';
        const sel = document.querySelector('[data-copy-source]');
        if (sel) { const r = document.createRange(); r.selectNodeContents(sel); const s = getSelection(); s.removeAllRanges(); s.addRange(r); }
      }
    },
  }, label);
  return h('span', { class: 'copy' }, btn, status);
}

/** What each keep-awake state means, in the words the phone uses. [a] is the daemon's awake status. */
export function awakeText(a) {
  if (!a) return { level: 'off', title: 'Unknown', text: 'rc has not reported yet.' };
  if (a.method === null && a.reason !== 'protected') return { level: 'off', title: 'Not supported', text: 'Keeping this computer awake is not supported here.' };
  switch (a.reason) {
    case 'protected': return { level: 'ok', title: 'Protected', text: 'Closing the lid will not stop your tasks.' };
    case 'idle': return { level: 'ok', title: 'Idle', text: a.holding ? 'Awake while tasks run.' : 'Waiting for a task or a phone, nothing to keep awake.' };
    case 'off': return { level: 'warn', title: 'Lid protection off', text: 'Closing the lid will put the computer to sleep and stop running tasks.' };
    case 'timed_out': return { level: 'warn', title: 'Paused', text: `Close-lid protection paused because no phone was connected${a.lidTimeoutMin ? ` for ${a.lidTimeoutMin} minutes` : ''}. It resumes when a phone connects.` };
    case 'refused': return { level: 'bad', title: 'Not working', text: a.detail || 'The system refused to keep the computer awake with the lid closed.' };
    default: return { level: 'off', title: String(a.reason), text: '' };
  }
}

export function tunnelText(t) {
  if (!t || !t.url) return { level: 'bad', title: 'No tunnel', text: 'rc has no public address yet. Run rc status to see why.' };
  if (!t.healthy) return { level: 'warn', title: 'Not reachable', text: 'The address exists, but it is not answering yet. cloudflared may be restarting, or this computer may be offline.' };
  return { level: 'ok', title: 'Reachable', text: t.host };
}

export function batteryText(b, now, snapNow) {
  if (!b) return { level: 'off', title: 'No battery information', text: 'rc cannot read a battery on this computer.' };
  const low = b.percent <= 20 && !b.charging;
  return { level: low ? 'bad' : b.percent <= 20 ? 'warn' : 'ok', title: `${b.percent}%`, text: b.charging ? 'Charging' : 'On battery' };
}

/** A session's state as a pill colour: working is fine, needs_you wants attention, error is a problem. */
export function stateLevel(state) {
  return state === 'working' || state === 'starting' ? 'ok' : state === 'needs_you' ? 'warn' : state === 'error' ? 'bad' : 'off';
}
export const STATE_WORDS = { starting: 'Starting', working: 'Working', needs_you: 'Needs you', idle: 'Idle', done: 'Done', error: 'Error', ended: 'Ended' };
