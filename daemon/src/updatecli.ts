// `rc update [--check] [--force] [-y]` on the computer. Talks to the running daemon over its local
// socket (so the phone sees the same progress), or updates the files directly when no daemon runs.
import { join } from 'node:path';
import WebSocket from 'ws';

import { loadConfig } from './config.ts';
import { LOCALHOST, PROTOCOL_VERSION, WS_PATH } from './constants/index.ts';
import { RcError } from './errors.ts';
import { Updater, healthCheck, runIn, type UpdateInfo, type UpdateProgress } from './update.ts';
import { DAEMON_DIR } from './version.ts';

export type UpdateArgs = { check: boolean; force: boolean; yes?: boolean };

export function parseUpdateArgs(argv: string[]): UpdateArgs {
  const o: UpdateArgs = { check: false, force: false };
  for (const a of argv) {
    if (a === '--check') o.check = true;
    else if (a === '--force') o.force = true;
    else if (a === '-y' || a === '--yes') o.yes = true;
    else throw new Error(`unknown option ${a} (use --check, --force, -y)`);
  }
  return o;
}

type Link = { req(type: string, body?: object): Promise<any>; onProgress(f: (p: UpdateProgress) => void): void; onClose(f: () => void): void; close(): void };

/** Connects to the local daemon; null when it is not running. */
function connectLocal(): Promise<Link | null> {
  const config = loadConfig();
  return new Promise((resolve) => {
    const ws = new WebSocket(`ws://${LOCALHOST}:${config.port}${WS_PATH}`);
    let id = 0;
    const waiting = new Map<number, (r: any) => void>();
    let progress: (p: UpdateProgress) => void = () => {};
    let closeHandler: () => void = () => {};
    ws.on('error', () => resolve(null));
    ws.on('close', () => { for (const w of waiting.values()) w({ ok: false, error: { code: 'internal', message: 'rc closed the connection' } }); waiting.clear(); closeHandler(); });
    ws.on('message', (d) => {
      const m = JSON.parse(String(d));
      if (m.replyTo !== undefined) waiting.get(m.replyTo)?.(m);
      else if (m.type === 'event' && m.event?.kind === 'update_progress') progress(m.event);
    });
    const req = (type: string, body: object = {}) => new Promise<any>((res, rej) => {
      const n = ++id;
      waiting.set(n, (r) => (r.ok ? res(r) : rej(new RcError(r.error.code, r.error.message, r.error))));
      ws.send(JSON.stringify({ id: n, type, ...body }));
    });
    ws.on('open', async () => {
      try {
        await req('hello', { token: config.token, protocol: PROTOCOL_VERSION, lastSeq: {} });
        resolve({ req, onProgress: (f) => { progress = f; }, onClose: (f) => { closeHandler = f; }, close: () => ws.close() });
      } catch { resolve(null); }
    });
  });
}

function describe(i: UpdateInfo): string {
  if (i.behind === 0) return `rc is up to date (${i.current}${i.branch ? ` on ${i.branch}` : ''}).`;
  const lines = [`${i.behind} update(s) available: ${i.current} → ${i.latest}${i.branch ? ` (${i.branch})` : ''}`];
  for (const c of i.commits.slice(0, 15)) lines.push(`  ${c.sha} ${c.subject}`);
  if (i.commits.length > 15) lines.push(`  … and ${i.commits.length - 15} more`);
  if (i.dirty) lines.push('⚠  The rc folder has local changes — commit or undo them before updating.');
  if (i.ahead) lines.push(`⚠  The rc folder has ${i.ahead} local commit(s); it can't fast-forward.`);
  if (i.busy) lines.push('⚠  An agent is working — the update restarts rc. Use --force to update anyway.');
  return lines.join('\n');
}

const LABEL: Record<string, string> = {
  fetch: 'Fetching', pull: 'Pulling', install: 'Installing packages', typecheck: 'Checking the code', health: 'Starting the new version on a spare port',
  rollback: 'Going back to the previous version', restart: 'Restarting rc', done: 'Done',
};

export async function updateCommand(argv: string[], ask: (q: string) => Promise<string>): Promise<number> {
  const args = parseUpdateArgs(argv);
  const link = await connectLocal();
  let localProgress: (p: UpdateProgress) => void = () => {};
  const local = link ? null : new Updater({
    root: join(DAEMON_DIR, '..'), busy: () => false, restartable: () => false,
    run: runIn(DAEMON_DIR), health: healthCheck(DAEMON_DIR), restart: () => {}, progress: (p) => localProgress(p),
  });
  if (!link) console.log('rc is not running — updating the files only.');
  try {
    let info: UpdateInfo;
    try {
      info = link ? await link.req('updateCheck') : await local!.check();
    } catch (e) {
      if (link && /unknown request/.test((e as Error).message)) {
        console.error('The running rc is too old to update itself from here. Stop it, run rc update again (it then updates the files), and start rc.');
        return 1;
      }
      throw e;
    }
    console.log(describe(info));
    if (args.check || info.behind === 0) return 0;
    if (!args.yes) {
      const a = (await ask('Update now? [Y/n] ')).trim().toLowerCase();
      if (a === 'n' || a === 'no') return 0;
    }
    const finished = new Promise<UpdateProgress>((resolve) => {
      const on = (p: UpdateProgress) => {
        if (p.ok === false || p.step === 'done' || p.step === 'restart') console.log(`${p.ok === false ? '✗' : '✓'} ${LABEL[p.step] ?? p.step}${p.message ? `: ${p.message}` : ''}`);
        else console.log(`… ${LABEL[p.step] ?? p.step}`);
        if (p.step === 'done' || p.step === 'restart') resolve(p);
      };
      if (link) {
        link.onProgress(on);
        let restarting = false;
        const prev = on;
        link.onProgress((p) => { if (p.step === 'restart') restarting = true; prev(p); });
        link.onClose(() => resolve(restarting ? { step: 'restart', ok: true } : { step: 'done', ok: false, message: 'rc stopped answering during the update — run rc status' }));
      } else localProgress = on;
    });
    if (link) await link.req('updateApply', { force: args.force });
    else await local!.apply({ force: args.force });
    const end = await finished;
    if (end.step === 'restart') console.log(`Updated to ${end.to}. rc restarts by itself; the app reconnects.`);
    return end.ok === false ? 1 : 0;
  } catch (e) {
    console.error((e as Error).message);
    return 1;
  } finally {
    link?.close();
  }
}
