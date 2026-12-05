// Terminals on the laptop: a real PTY when the prebuilt node-pty loads, else pipes ("basic").
// Output is kept in a ring buffer with absolute offsets so a reconnecting phone replays from where it stopped.
import { spawn } from 'node:child_process';
import { EventEmitter } from 'node:events';
import { createRequire } from 'node:module';
import { randomUUID } from 'node:crypto';
import { ConflictError, NotFound } from './errors.ts';
import { TERM_IDLE_MS, TERM_KEEP_EXITED, TERM_MAX, TERM_RING_BYTES } from './constants/index.ts';

export type Pty = {
  pid: number;
  onData(cb: (s: string) => void): void;
  onExit(cb: (e: { exitCode: number }) => void): void;
  write(s: string): void;
  resize(cols: number, rows: number): void;
  kill(): void;
};
export type PtyFactory = (file: string, args: string[], o: { cwd: string; cols: number; rows: number; env: NodeJS.ProcessEnv }) => Pty;

export type TermInfo = { termId: string; cwd: string; cmd?: string; title: string; sessionId?: string; basic: boolean; running: boolean; exitCode?: number; offset: number; pid: number };

function loadPty(): PtyFactory | null {
  try {
    const m = createRequire(import.meta.url)('@lydell/node-pty');
    return (file, args, o) => {
      const p = m.spawn(file, args, { name: 'xterm-256color', cwd: o.cwd, cols: o.cols, rows: o.rows, env: o.env });
      return { pid: p.pid, onData: (cb) => p.onData(cb), onExit: (cb) => p.onExit(cb), write: (s) => p.write(s), resize: (c, r) => p.resize(c, r), kill: () => p.kill() };
    };
  } catch {
    return null;
  }
}

/** Pipes instead of a PTY: no line editing or job control, but colours (FORCE_COLOR) and Ctrl-C still work. */
export const pipeFactory: PtyFactory = (file, args, o) => {
  const win = process.platform === 'win32';
  // Own process group, so Ctrl-C and close reach the shell's children too (no orphaned dev servers).
  const c = spawn(file, args, { cwd: o.cwd, env: { ...o.env, FORCE_COLOR: '1' }, stdio: ['pipe', 'pipe', 'pipe'], detached: !win });
  c.stdout?.setEncoding('utf8');
  c.stderr?.setEncoding('utf8');
  let onE: (e: { exitCode: number }) => void = () => {};
  c.on('exit', (code, sig) => onE({ exitCode: code ?? (sig ? 130 : 1) }));
  const signal = (sig: NodeJS.Signals) => {
    if (!c.pid) return;
    if (win) { if (sig !== 'SIGINT') spawn('taskkill', ['/T', '/F', '/PID', String(c.pid)], { stdio: 'ignore' }); return; }
    try { process.kill(-c.pid, sig); } catch { /* already gone */ }
  };
  return {
    pid: c.pid ?? 0,
    onData: (cb) => { c.stdout?.on('data', (d) => cb(String(d))); c.stderr?.on('data', (d) => cb(String(d))); },
    onExit: (cb) => { onE = cb; },
    write: (s) => { if (s === '\u0003') signal('SIGINT'); else c.stdin?.write(s.replace(/\r/g, '\n')); },
    resize: () => {},
    kill: () => { signal('SIGTERM'); setTimeout(() => signal('SIGKILL'), 2000).unref(); },
  };
};

function shellFor(cmd?: string): [string, string[]] {
  if (process.platform === 'win32') return ['powershell.exe', cmd ? ['-NoLogo', '-Command', cmd] : ['-NoLogo']];
  const sh = process.env.SHELL || '/bin/bash';
  return [sh, cmd ? ['-lc', cmd] : ['-l']];
}

type Term = { info: TermInfo; pty: Pty; buf: string; start: number; lastOutput: number };

export class TerminalManager extends EventEmitter {
  private readonly terms = new Map<string, Term>();
  private readonly factory: PtyFactory;
  private readonly basic: boolean;
  private readonly now: () => number;

  constructor(o: { spawnPty?: PtyFactory; now?: () => number } = {}) {
    super();
    const real = o.spawnPty ?? loadPty();
    this.factory = real ?? pipeFactory;
    this.basic = !real;
    this.now = o.now ?? Date.now;
  }

  open(o: { cwd: string; cmd?: string; cols: number; rows: number; sessionId?: string }): TermInfo {
    if ([...this.terms.values()].filter((t) => t.info.running).length >= TERM_MAX) throw new ConflictError(`at most ${TERM_MAX} terminals can run at once — close one first`);
    const [file, args] = shellFor(o.cmd);
    const pty = this.factory(file, args, { cwd: o.cwd, cols: Math.max(20, o.cols | 0), rows: Math.max(5, o.rows | 0), env: { ...process.env, TERM: 'xterm-256color' } });
    const termId = randomUUID().slice(0, 8);
    const info: TermInfo = { termId, cwd: o.cwd, cmd: o.cmd, title: o.cmd || 'shell', sessionId: o.sessionId, basic: this.basic, running: true, offset: 0, pid: pty.pid };
    const t: Term = { info, pty, buf: '', start: 0, lastOutput: this.now() };
    this.terms.set(termId, t);
    pty.onData((d) => {
      t.buf += d;
      t.info.offset += d.length;
      t.lastOutput = this.now();
      if (t.buf.length > TERM_RING_BYTES) { const cut = t.buf.length - TERM_RING_BYTES; t.buf = t.buf.slice(cut); t.start += cut; }
      this.emit('data', termId, t.info.offset, d);
    });
    pty.onExit(({ exitCode }) => {
      if (!t.info.running) return;
      t.info.running = false;
      t.info.exitCode = exitCode;
      this.emit('exit', termId, exitCode);
      this.pruneExited();
    });
    return { ...info };
  }

  private must(id: string): Term {
    const t = this.terms.get(id);
    if (!t) throw new NotFound('no such terminal');
    return t;
  }

  input(id: string, data: string): void { const t = this.must(id); if (t.info.running) t.pty.write(data); }
  resize(id: string, cols: number, rows: number): void { const t = this.must(id); if (t.info.running) t.pty.resize(Math.max(20, cols | 0), Math.max(5, rows | 0)); }
  kill(id: string): void { const t = this.must(id); if (t.info.running) t.pty.kill(); else this.terms.delete(id); }
  list(): TermInfo[] { return [...this.terms.values()].map((t) => ({ ...t.info })); }
  pids(): number[] { return [...this.terms.values()].filter((t) => t.info.running).map((t) => t.info.pid); }

  replay(id: string, fromOffset: number): { offset: number; data: string; dropped: boolean } {
    const t = this.must(id);
    const from = Math.max(0, fromOffset | 0);
    if (from < t.start) return { offset: t.info.offset, data: t.buf, dropped: true };
    return { offset: t.info.offset, data: t.buf.slice(from - t.start), dropped: false };
  }

  /** Keep only the newest few finished terminals (each holds up to 256 KB of output). */
  private pruneExited(): void {
    const done = [...this.terms.values()].filter((t) => !t.info.running);
    for (const t of done.slice(0, Math.max(0, done.length - TERM_KEEP_EXITED))) this.terms.delete(t.info.termId);
  }

  /** Kill terminals that printed nothing for 24 h. Called periodically by the server. */
  sweep(): void {
    for (const t of this.terms.values()) if (t.info.running && this.now() - t.lastOutput > TERM_IDLE_MS) t.pty.kill();
  }

  killAll(): void { for (const t of this.terms.values()) if (t.info.running) t.pty.kill(); }
}
