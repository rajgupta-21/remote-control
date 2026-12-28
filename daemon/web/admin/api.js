// Talking to the daemon: login, JSON calls, and the live stream. The session secret lives in sessionStorage (per tab).

const KEY = 'rc-admin-session';
const WATCHDOG_MS = 35_000;

export const store = {
  session: sessionStorage.getItem(KEY),
  snap: null,
  snapAt: 0,
  /** 'connecting' | 'live' | 'offline' | 'ended' (login gone) */
  link: 'connecting',
  listeners: new Set(),
};

export function onChange(fn) {
  store.listeners.add(fn);
  return () => store.listeners.delete(fn);
}

function emit() {
  for (const fn of [...store.listeners]) {
    try { fn(store); } catch (e) { console.error(e); }
  }
}

export class ApiError extends Error {
  constructor(status, code, body) {
    super(code || `http_${status}`);
    this.status = status;
    this.code = code || `http_${status}`;
    this.body = body || {};
  }
}

function endSession() {
  store.session = null;
  sessionStorage.removeItem(KEY);
  store.link = 'ended';
  emit();
}

/** JSON call. `method` is GET or POST. A 401 means the login ended. */
export async function call(method, path, body) {
  const headers = {};
  if (store.session) headers['x-admin-session'] = store.session;
  const init = { method, headers, cache: 'no-store' };
  if (method !== 'GET') {
    headers['content-type'] = 'application/json';
    init.body = JSON.stringify(body || {});
  }
  let res;
  try {
    res = await fetch(path, init);
  } catch {
    if (store.link === 'live') { store.link = 'offline'; emit(); }
    throw new ApiError(0, 'unreachable');
  }
  let data = {};
  try { data = await res.json(); } catch { /* empty body */ }
  if (res.status === 401 && path !== '/api/session') { endSession(); throw new ApiError(401, 'session_expired', data); }
  if (!res.ok) throw new ApiError(res.status, data.error, data);
  return data;
}

/** Trades the one-time code in the address (#...) for a session. The fragment is removed from the address bar first. */
export async function login() {
  const frag = location.hash.slice(1);
  const m = /^([0-9a-f]{32})(?:\/([a-z]+))?$/.exec(frag); // other fragments are page routes
  const code = m ? m[1] : '';
  if (code) {
    history.replaceState(null, '', location.pathname + location.search + (m[2] ? `#/${m[2]}` : ''));
    try {
      const r = await call('POST', '/api/session', { code });
      store.session = r.session;
      sessionStorage.setItem(KEY, r.session);
    } catch (e) {
      store.link = 'ended';
      store.loginError = e.status === 429 ? 'Too many wrong codes. Wait a minute, then run rc admin again.' : 'That link has expired or was already used.';
    }
  }
  return !!store.session;
}

let abort = null;
let watchdog = null;
let stopped = false;

/** Opens the live stream with fetch (EventSource cannot send a header). The first message is always a full snapshot. */
export async function startStream() {
  stopped = false;
  while (!stopped && store.session) {
    abort = new AbortController();
    try {
      armWatchdog();
      const res = await fetch('/events', { headers: { 'x-admin-session': store.session }, cache: 'no-store', signal: abort.signal });
      if (res.status === 401) { endSession(); return; }
      if (res.status === 429) {
        store.link = 'offline';
        store.streamNote = 'Too many portal tabs are open. Close one and this one will reconnect.';
        emit();
        await sleep(10_000);
        continue;
      }
      if (!res.ok || !res.body) throw new Error('bad stream');
      store.streamNote = null;
      const reader = res.body.getReader();
      const dec = new TextDecoder();
      let buf = '';
      for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        armWatchdog();
        buf += dec.decode(value, { stream: true });
        let i;
        while ((i = buf.indexOf('\n\n')) >= 0) {
          const frame = buf.slice(0, i);
          buf = buf.slice(i + 2);
          const line = frame.split('\n').find((l) => l.startsWith('data: '));
          if (!line) continue; // heartbeat comment
          try {
            store.snap = JSON.parse(line.slice(6));
            store.snapAt = Date.now();
            store.link = 'live';
            emit();
          } catch { /* ignore a broken frame; the next full snapshot fixes it */ }
        }
      }
    } catch { /* fall through to the retry below */ }
    clearTimeout(watchdog);
    if (stopped) return;
    if (store.link === 'live' || store.link === 'connecting') { store.link = 'offline'; emit(); }
    await sleep(3_000);
  }
}

function armWatchdog() {
  clearTimeout(watchdog);
  watchdog = setTimeout(() => abort && abort.abort(), WATCHDOG_MS);
}

export function stopStream() {
  stopped = true;
  clearTimeout(watchdog);
  if (abort) abort.abort();
}

function sleep(ms) { return new Promise((r) => setTimeout(r, ms)); }

export async function signOut() {
  try { await call('POST', '/api/signout', {}); } catch { /* already gone */ }
  stopStream();
  store.session = null;
  sessionStorage.removeItem(KEY);
  store.link = 'ended';
  emit();
}
