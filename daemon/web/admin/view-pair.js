// Pair a phone: a QR that is hidden until you ask for it, copy-able code, and "rotate token".
import { h, clear } from './dom.js';
import { call, store, onChange } from './api.js';
import { card, copyButton, confirmDialog, serverConfirm, errorBox, pill } from './ui.js';

const CELL = 6;
const QUIET = 4;

function drawQr(matrix) {
  const n = matrix.length;
  const size = (n + QUIET * 2) * CELL;
  const canvas = h('canvas', { width: size, height: size, class: 'qr', role: 'img', 'aria-label': 'Pairing QR code' });
  const g = canvas.getContext('2d');
  g.fillStyle = '#fff';
  g.fillRect(0, 0, size, size);
  g.fillStyle = '#000';
  for (let r = 0; r < n; r++) for (let c = 0; c < n; c++) if (matrix[r][c]) g.fillRect((c + QUIET) * CELL, (r + QUIET) * CELL, CELL, CELL);
  return canvas;
}

export function pair(root, ctx) {
  const qrBox = h('div', { class: 'qr-box' });
  const codeBox = h('pre', { class: 'code', 'data-copy-source': '' });
  const notice = h('div');
  const rotateMsg = h('div');
  let payload = null;
  let shownAddress = null;
  let timer = null;
  let countdown = null;
  let revealed = false;
  let gone = false;

  function hide(reason) {
    revealed = false;
    clearInterval(timer);
    payload = null;
    shownAddress = null;
    clear(codeBox);
    codeBox.hidden = true;
    clear(qrBox,
      h('div', { class: 'qr-hidden' },
        h('p', null, reason || 'The code is hidden so nobody can read it off your screen.'),
        h('button', { class: 'btn primary', onclick: reveal }, 'Show for 60 seconds')));
  }

  async function reveal() {
    clear(qrBox, h('p', { class: 'muted' }, 'Loading…'));
    clear(notice);
    let r;
    try { r = await call('POST', '/api/pairing', {}); } catch (e) { clear(qrBox, errorBox(e, reveal)); return; }
    if (gone) return;
    if (r.down) { clear(qrBox, h('div', { class: 'error-box' }, h('p', null, r.why), h('p', { class: 'muted' }, 'Run rc status to see why, then try again.'), h('button', { class: 'btn', onclick: reveal }, 'Try again'))); return; }
    payload = r.payload;
    shownAddress = r.address;
    revealed = true;
    let left = Math.round(r.revealMs / 1000);
    countdown = h('span', { class: 'muted' }, `Hides in ${left} s`);
    clear(qrBox,
      drawQr(r.matrix),
      h('div', { class: 'qr-meta' },
        pill(r.tunnelHealthy ? 'ok' : 'warn', r.tunnelHealthy ? 'Tunnel reachable' : 'Tunnel not reachable yet'),
        h('span', { class: 'muted' }, r.address),
        countdown,
        h('button', { class: 'btn', onclick: () => hide('Hidden.') }, 'Hide now')));
    codeBox.hidden = false;
    codeBox.textContent = payload;
    clearInterval(timer);
    timer = setInterval(() => {
      left -= 1;
      if (left <= 0) return hide('Hidden again after 60 seconds.');
      countdown.textContent = `Hides in ${left} s`;
    }, 1000);
  }

  // Hide when the tab loses focus; refresh if the address changed while it is shown.
  const onVis = () => { if (document.hidden && revealed) hide('Hidden because you left this tab.'); };
  document.addEventListener('visibilitychange', onVis);
  const off = onChange(() => {
    if (store.link !== 'live') {
      if (revealed) clear(notice, h('div', { class: 'problem warn' }, 'The live link is down, so this code may be out of date.'));
      return;
    }
    if (revealed && store.snap && store.snap.tunnel.host && shownAddress && store.snap.tunnel.host !== shownAddress) {
      void reveal().then(() => { if (revealed) clear(notice, h('div', { class: 'problem warn' }, 'The address changed. This is the new code. Scan it again, even if you scanned before.')); });
    } else if (revealed) clear(notice);
  });

  async function rotate() {
    clear(rotateMsg);
    let c;
    try { c = await serverConfirm('rotate'); } catch (e) { clear(rotateMsg, errorBox(e)); return; }
    const ok = await confirmDialog({
      title: 'Make a new token?',
      confirm: 'Make a new token',
      danger: true,
      body: h('div', null,
        h('p', null, c.phones ? `This disconnects ${c.phones} phone${c.phones === 1 ? '' : 's'} right now. They must scan a new code to connect again.` : 'No phone is connected now. Every phone that was paired before must scan a new code.'),
        h('p', { class: 'muted' }, 'It does not reset: board share links, preview links, running terminals, webhook secrets.')),
    });
    if (!ok) return;
    try {
      const r = await call('POST', '/api/pairing/rotate', { confirmId: c.confirmId });
      hide();
      clear(rotateMsg, h('div', { class: 'problem ok' }, `Done. ${r.disconnected} phone${r.disconnected === 1 ? '' : 's'} disconnected. Show the code again and scan it with the app.`));
    } catch (e) {
      clear(rotateMsg, e.code === 'rotate_failed' ? h('div', { class: 'problem bad' }, e.body.message || 'The new token could not be saved, so the old one still works.') : errorBox(e));
    }
  }

  clear(root,
    h('div', { class: 'page-head' }, h('h2', null, 'Pair a phone')),
    notice,
    h('div', { class: 'two' },
      card('Scan with the app', 'Open the app, then Settings, then Scan a new pairing code.', qrBox,
        h('p', { class: 'warn-text' }, 'Anyone who scans this can control this computer. Show it only to your own phone.')),
      card('Or paste the code', 'The same text as rc pair prints. It is not a link.', codeBox,
        h('div', { class: 'row' },
          copyButton('Copy code', () => payload || '', { note: 'Copied the pairing code (not a link). Your clipboard is cleared in 60 seconds, but clipboard history may keep it.', clearAfterMs: 60_000 })))),
    card('Revoke access', 'Use this if a phone is lost or the code leaked.', h('p', null, 'A new token disconnects every phone now. The old code stops working.'), h('button', { class: 'btn danger', onclick: rotate }, 'Rotate token…'), rotateMsg));
  hide();
  return () => { gone = true; clearInterval(timer); off(); document.removeEventListener('visibilitychange', onVis); payload = null; };
}
