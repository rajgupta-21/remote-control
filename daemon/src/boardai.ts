// Board AI helpers and "board to code". Each helper is an agent session that writes JSON to a file we name;
// when its turn ends we read the file, check it strictly and apply it. The agent never writes the board directly.
import { randomBytes } from 'node:crypto';
import { EventEmitter } from 'node:events';
import { existsSync, mkdirSync, readFileSync, rmSync, statSync } from 'node:fs';
import { writeStore } from './store.ts';
import { join, relative } from 'node:path';

import { Boards, type Frame, type Node, type Op } from './boards.ts';
import { BadRequest } from './errors.ts';
import { parseAttachments, validateAttachments } from './attachments.ts';
import { readVersion } from './artifacts.ts';
import type { Run, RunEngine } from './runs.ts';
import type { Schedule } from './schedules.ts';
import type { AskBefore } from './types/index.ts';
import { BOARD_AI_OUT_MAX, BOARD_AI_TIMEOUT_MS, BOARD_BUILD_MINUTES, SCHEDULE_MAX_CONCURRENT } from './constants/index.ts';

export type AiAction = 'fill' | 'hifi' | 'states' | 'review' | 'sitemap' | 'sketch' | 'components' | 'plan';
export const AI_ACTIONS: AiAction[] = ['fill', 'hifi', 'states', 'review', 'sitemap', 'sketch', 'components', 'plan'];

/** What the helpers need from the daemon (tests pass fakes). */
export type AiHost = {
  /** Starts a session with this prompt; resolves with its id. */
  start(o: { cwd: string; cli: string; title: string; prompt: string; askBefore: AskBefore; image?: { mime: string; dataB64: string } }): Promise<string>;
  /** Resolves when the session's current turn has ended (done, idle, error or ended). */
  turnEnded(sessionId: string): Promise<string>;
  /** Starts a design version (Design Studio); resolves with where it is being made. */
  startDesign(cwd: string, m: object): Promise<{ artifactId: string; version: number; sessionId: string }>;
  /** Stops the session's turn (timeout or cancel). */
  cancel?(sessionId: string): void;
};

export type AiEvent = { jobId: string; cwd: string; boardId: string; action: AiAction; ok: boolean; message?: string; frameIds?: string[]; plan?: { steps: { title: string; prompt: string }[] } };

const KIT_TEXT = 'Allowed node types: "rect" (props: label?), "text" (props: text, size 12–32, weight 400|600), "line", "arrow" (w/h = end offset), and "kit" with props.kind one of header, navbar, tabs, button, input, checkbox, card, list, table, image, modal, empty (props.label sets its text; tabs labels are comma separated). Every node: {"id": short unique string, "type", "x", "y", "w", "h", "props": {}} in pixels inside the frame.';

function wireText(nodes: Node[]): string {
  const walk = (ns: Node[], depth: number): string[] => ns.flatMap((n) => [`${'  '.repeat(depth)}- ${n.type === 'kit' ? String(n.props.kind) : n.type}${n.props.label ? ` "${String(n.props.label)}"` : ''}${n.props.text ? ` "${String(n.props.text)}"` : ''} at ${Math.round(n.x)},${Math.round(n.y)} size ${Math.round(n.w)}×${Math.round(n.h)}`, ...walk(n.children ?? [], depth + 1)]);
  return walk(nodes, 0).join('\n') || '(empty)';
}

/** The exact prompt for each helper (tests assert these). */
export function aiPrompt(action: AiAction, o: { out: string; frame?: Frame; frames?: Frame[]; request?: string }): string {
  const f = o.frame;
  const write = `Write ONLY valid JSON (no comments, no markdown) to the file ${o.out}. Do not change any other file.`;
  switch (action) {
    case 'fill':
      return `Design a low-fidelity wireframe for the screen "${f!.title}" (${f!.w}×${f!.h} px, ${f!.device}).\nRequest: ${o.request}\n${KIT_TEXT}\nUse the grey wireframe kit; keep it simple and realistic for this project.\n${write} Shape: {"nodes": Node[]}`;
    case 'states':
      return `The screen "${f!.title}" (${f!.w}×${f!.h} px) currently looks like this wireframe:\n${wireText(f!.source.kind === 'wireframe' ? f!.source.nodes : [])}\nMake three variants of it: loading, empty and error. ${KIT_TEXT}\n${write} Shape: {"frames": [{"state": "loading"|"empty"|"error", "title": string, "nodes": Node[]}]}`;
    case 'review':
      return `Review these screens for usability: low contrast, tap targets smaller than 44 px, inconsistent spacing, and missing loading, empty or error states.\n${(o.frames ?? []).map((x) => `Frame ${x.id} "${x.title}" (${x.w}×${x.h}, ${x.source.kind === 'html' ? `design file .rc/artifacts/${x.source.artifactId}/v${x.source.version}/index.html` : `wireframe:\n${wireText(x.source.kind === 'wireframe' ? x.source.nodes : [])}`})`).join('\n')}\nAt most 5 findings per frame, each short and specific.\n${write} Shape: {"comments": [{"frameId": string, "x": 0–1, "y": 0–1, "text": string}]}`;
    case 'sitemap':
      return `Read this project's code and find its pages or screens (routes, navigation, screen components). For each, make a simple wireframe of its main content. ${KIT_TEXT}\nAt most 30 pages.\n${write} Shape: {"pages": [{"id": short string, "title": string, "route": string, "device": "phone"|"desktop", "nodes": Node[]}], "links": [{"from": page id, "to": page id, "label"?: string}]}`;
    case 'sketch':
      return `The attached image is a sketch or screenshot of a screen. Turn it into a wireframe for a ${f ? `${f.w}×${f.h}` : '390×844'} px frame. ${KIT_TEXT}\n${write} Shape: {"title": string, "nodes": Node[]}`;
    case 'components':
      return `Find this project's reusable UI components (buttons, cards, inputs, list rows, headers…). For each give its name, one line on what it is, and a typical size in pixels. At most 40.\n${write} Shape: {"components": [{"name": string, "description": string, "w": number, "h": number}]}`;
    case 'plan':
      return `Plan how to build these screens in this project's code. Order the work: shared components first, then screens. Each step must be a self-contained prompt another coding agent can follow.\n${(o.frames ?? []).map((x) => `- "${x.title}" (${x.status}${x.source.kind === 'html' ? `, design .rc/artifacts/${x.source.artifactId}/v${x.source.version}/index.html` : ''})`).join('\n')}\n${write} Shape: {"steps": [{"title": string, "prompt": string}]}`;
    default:
      throw new BadRequest(`no prompt for ${action}`);
  }
}

const isObj = (v: unknown): v is Record<string, any> => !!v && typeof v === 'object' && !Array.isArray(v);
function nodesOf(v: unknown): Node[] {
  if (!Array.isArray(v)) throw new Error('expected a "nodes" list');
  return v as Node[]; // Boards.cleanFrame checks every node and the size limit
}

/** Implementation prompt for one board frame (board to code). */
export function buildPrompt(f: Frame, boardTitle: string, cwd: string): string {
  // absolute: the build runs in a fresh worktree, which has no .rc/ folder (it is not in git)
  const what = f.source.kind === 'html'
    ? `the approved design in ${join(cwd, '.rc', 'artifacts', f.source.artifactId, `v${f.source.version}`, 'index.html')} (open it and match its layout, content and states)`
    : `this approved wireframe:\n${wireText(f.source.kind === 'wireframe' ? f.source.nodes : [])}`;
  return `Implement the screen "${f.title}" from the board "${boardTitle}" in this project's real code, using ${what}.\nUse the project's existing components, styles and routing. Add loading, empty and error states where they make sense. Run the project's checks (tests, typecheck, lint) if it has them.`;
}
export const PR_STEP = 'Commit your work on this branch with a clear message, push it, and open a pull request with `gh pr create` (short title, body explaining what was built). Reply with the pull request URL alone on the last line.';

export class BoardAi extends EventEmitter {
  private readonly host: AiHost;
  private readonly runs: RunEngine;
  private readonly queue: { cwd: string; boardId: string; frameId: string; cli: string }[] = [];
  private readonly building = new Map<string, { cwd: string; boardId: string; frameId: string }>();
  private readonly jobs = new Map<string, { sessionId: string; timer: NodeJS.Timeout; settle: (e: Omit<AiEvent, 'jobId' | 'cwd' | 'boardId' | 'action'> & Partial<AiEvent>) => void }>();
  private readonly timeoutMs: number;

  constructor(o: { host: AiHost; runs: RunEngine; timeoutMs?: number }) {
    super();
    this.host = o.host;
    this.runs = o.runs;
    this.timeoutMs = o.timeoutMs ?? BOARD_AI_TIMEOUT_MS;
    this.runs.on('change', (r: Run) => this.onRun(r));
  }

  /** Every helper job has a time limit and can be cancelled; it reports exactly once. */
  private track(jobId: string, sessionId: string, base: { cwd: string; boardId: string; action: AiAction }, work: Promise<Partial<AiEvent> & { ok: boolean }>): void {
    let open = true;
    const settle = (r: Partial<AiEvent> & { ok: boolean }) => {
      if (!open) return;
      open = false;
      clearTimeout(timer);
      this.jobs.delete(jobId);
      this.done({ jobId, ...base, ...r } as AiEvent);
    };
    const timer = setTimeout(() => { this.host.cancel?.(sessionId); settle({ ok: false, message: `The agent took too long (over ${Math.round(this.timeoutMs / 60_000) || 1} min) and was stopped.` }); }, this.timeoutMs);
    timer.unref?.();
    this.jobs.set(jobId, { sessionId, timer, settle });
    work.then(settle, (e) => settle({ ok: false, message: (e as Error).message }));
  }

  /** Stops a running helper job. */
  cancel(jobId: string): void {
    const j = this.jobs.get(jobId);
    if (!j) throw new BadRequest('that helper is not running');
    this.host.cancel?.(j.sessionId);
    j.settle({ ok: false, message: 'Cancelled.' });
  }

  async run(cwd: string, boardId: string, m: { action: unknown; cli?: unknown; frameId?: unknown; prompt?: unknown; image?: unknown }): Promise<{ jobId: string; sessionId: string }> {
    const action = m.action as AiAction;
    if (!AI_ACTIONS.includes(action)) throw new BadRequest(`action must be one of ${AI_ACTIONS.join(', ')}`);
    const cli = String(m.cli || 'claude');
    const boards = new Boards(cwd);
    const { board } = boards.get(boardId);
    const frame = m.frameId ? board.frames.find((f) => f.id === String(m.frameId)) : undefined;
    if (m.frameId && !frame) throw new BadRequest('frame not found');
    const needsFrame: AiAction[] = ['fill', 'hifi', 'states'];
    if (needsFrame.includes(action) && !frame) throw new BadRequest('pick a frame first');
    if ((action === 'fill' || action === 'hifi') && frame!.source.kind !== 'wireframe') throw new BadRequest('this helper works on wireframe frames');
    const request = String(m.prompt ?? '').trim().slice(0, 2000);
    if (action === 'fill' && !request) throw new BadRequest('describe the screen');
    const jobId = randomBytes(6).toString('hex');

    if (action === 'hifi') {
      const f = frame!;
      const r = await this.host.startDesign(cwd, { request: `"${f.title}" — a polished, high-fidelity version of this wireframe (keep its layout and content):\n${wireText(f.source.kind === 'wireframe' ? f.source.nodes : [])}`, kind: 'screen', device: f.device, cli });
      this.track(jobId, r.sessionId, { cwd, boardId, action }, this.host.turnEnded(r.sessionId).then(() => {
        boards.apply(boardId, [{ op: 'addFrame', frame: { title: `${f.title} (hi-fi)`, x: f.x + f.w + 80, y: f.y, device: f.device, source: { kind: 'html', artifactId: r.artifactId, version: r.version } } }]);
        const added = boards.get(boardId).board.frames.at(-1)!;
        boards.apply(boardId, [{ op: 'addLink', link: { from: f.id, to: added.id, label: 'hi-fi' } }]);
        return { ok: true, frameIds: [added.id] };
      }));
      return { jobId, sessionId: r.sessionId };
    }

    const dir = join(cwd, '.rc', 'boards', boardId, 'ai');
    mkdirSync(dir, { recursive: true });
    const outAbs = join(dir, `${jobId}.json`);
    const out = relative(cwd, outAbs);
    let image: { mime: string; dataB64: string } | undefined;
    if (action === 'sketch') {
      const mm = /^data:(image\/(?:png|jpeg|webp|gif));base64,([A-Za-z0-9+/=]+)$/.exec(String(m.image ?? ''));
      if (!mm) throw new BadRequest('add a PNG, JPEG, WebP or GIF image');
      image = { mime: mm[1]!, dataB64: mm[2]! };
      validateAttachments(parseAttachments([{ kind: 'image', ...image }]), cwd);
    }
    const others = board.frames;
    const prompt = aiPrompt(action, { out, frame, frames: action === 'review' && frame ? [frame] : others, request });
    const sessionId = await this.host.start({ cwd, cli, title: `Board AI: ${action}`, prompt, askBefore: 'risky', ...(image ? { image } : {}) });
    this.track(jobId, sessionId, { cwd, boardId, action }, this.host.turnEnded(sessionId).then(() => this.finish({ cwd, boardId, action, outAbs, frame })));
    return { jobId, sessionId };
  }

  private finish(j: { cwd: string; boardId: string; action: AiAction; outAbs: string; frame?: Frame }): Partial<AiEvent> & { ok: boolean } {
    try {
      if (!existsSync(j.outAbs)) throw new Error(j.action === 'sketch' ? "the agent didn't write a result — it may not be able to read images" : "the agent didn't write a result");
      if (statSync(j.outAbs).size > BOARD_AI_OUT_MAX) throw new Error('the result is too large');
      const text = readFileSync(j.outAbs, 'utf8');
      let data: any;
      try { data = JSON.parse(text); } catch { throw new Error('the result was not valid JSON'); }
      if (!isObj(data)) throw new Error('the result was not a JSON object');
      return { ok: true, ...this.applyResult(j.cwd, j.boardId, j.action, data, j.frame) };
    } catch (e) {
      return { ok: false, message: (e as Error).message };
    } finally {
      rmSync(j.outAbs, { force: true });
    }
  }

  /** Checks an agent's JSON and applies it to the board. Exported through the class for tests. */
  applyResult(cwd: string, boardId: string, action: AiAction, data: any, frame?: Frame): { frameIds?: string[]; plan?: AiEvent['plan'] } {
    const boards = new Boards(cwd);
    const board = boards.get(boardId).board;
    const right = (f?: Frame) => (f ? { x: f.x + f.w + 80, y: f.y } : (() => { const xs = board.frames.map((x) => x.x + x.w); return { x: xs.length ? Math.max(...xs) + 80 : 0, y: 0 }; })());
    switch (action) {
      case 'fill':
        boards.apply(boardId, [{ op: 'updateFrame', frameId: frame!.id, set: { source: { kind: 'wireframe', nodes: nodesOf(data.nodes) } } }]);
        return { frameIds: [frame!.id] };
      case 'states': {
        if (!Array.isArray(data.frames) || !data.frames.length) throw new Error('expected a "frames" list');
        const f = frame!;
        const ops: Op[] = [];
        const ids: string[] = [];
        data.frames.slice(0, 3).forEach((v: any, i: number) => {
          const id = randomBytes(6).toString('hex');
          ids.push(id);
          const state = ['loading', 'empty', 'error'].includes(v?.state) ? v.state : ['loading', 'empty', 'error'][i];
          ops.push({ op: 'addFrame', frame: { id, title: String(v?.title || `${f.title} — ${state}`), x: f.x + (f.w + 80) * (i + 1), y: f.y + f.h + 160, device: f.device, w: f.w, h: f.h, source: { kind: 'wireframe', nodes: nodesOf(v?.nodes) } } });
          ops.push({ op: 'addLink', link: { from: f.id, to: id, label: state } });
        });
        boards.apply(boardId, ops);
        return { frameIds: ids };
      }
      case 'review': {
        if (!Array.isArray(data.comments)) throw new Error('expected a "comments" list');
        let n = 0;
        for (const c of data.comments.slice(0, 50)) {
          if (!board.frames.some((f) => f.id === c?.frameId) || !String(c?.text ?? '').trim()) continue;
          boards.addComment(boardId, { frameId: c.frameId, anchor: { x: c.x, y: c.y }, text: String(c.text), author: { name: 'Reviewer', role: 'reviewer' } });
          n++;
        }
        if (!n) throw new Error('the review found nothing to add');
        return {};
      }
      case 'sitemap': {
        if (!Array.isArray(data.pages) || !data.pages.length) throw new Error('expected a "pages" list');
        const start = right();
        const ids = new Map<string, string>();
        const ops: Op[] = [];
        data.pages.slice(0, 30).forEach((p: any, i: number) => {
          const id = randomBytes(6).toString('hex');
          ids.set(String(p?.id ?? i), id);
          const device = p?.device === 'desktop' ? 'desktop' : 'phone';
          const w = device === 'desktop' ? 1440 : 390;
          ops.push({ op: 'addFrame', frame: { id, title: String(p?.title || p?.route || `Page ${i + 1}`), x: start.x + (i % 6) * (w + 120), y: start.y + Math.floor(i / 6) * 1100, device, source: { kind: 'wireframe', nodes: Array.isArray(p?.nodes) ? p.nodes : [] } } });
        });
        for (const l of Array.isArray(data.links) ? data.links.slice(0, 200) : []) {
          const from = ids.get(String(l?.from)), to = ids.get(String(l?.to));
          if (from && to && from !== to) ops.push({ op: 'addLink', link: { from, to, ...(l.label ? { label: String(l.label) } : {}) } });
        }
        boards.apply(boardId, ops.slice(0, 100));
        return { frameIds: [...ids.values()] };
      }
      case 'sketch': {
        const id = randomBytes(6).toString('hex');
        const at = right(frame);
        boards.apply(boardId, [{ op: 'addFrame', frame: { id, title: String(data.title || 'From sketch'), ...at, device: frame?.device ?? 'phone', source: { kind: 'wireframe', nodes: nodesOf(data.nodes) } } }]);
        return { frameIds: [id] };
      }
      case 'components':
        if (!Array.isArray(data.components)) throw new Error('expected a "components" list');
        boards.apply(boardId, [{ op: 'setComponents', components: data.components }]);
        return {};
      case 'plan': {
        if (!Array.isArray(data.steps) || !data.steps.length) throw new Error('expected a "steps" list');
        const steps = data.steps.slice(0, 30).map((s: any) => ({ title: String(s?.title ?? '').slice(0, 200) || 'Step', prompt: String(s?.prompt ?? '').slice(0, 4000) })).filter((s: any) => s.prompt.trim());
        writeStore(join(cwd, '.rc', 'boards', boardId, 'plan.json'), 1, { steps });
        return { plan: { steps } };
      }
      default:
        throw new Error(`can't apply ${action}`);
    }
  }

  private done(e: AiEvent): void { this.emit('done', e); }

  // ---- board to code ----

  /** Queues one build run per frame (default: approved frames without a task). Runs go through the run engine. */
  build(cwd: string, boardId: string, o: { cli?: unknown; frameIds?: unknown } = {}): { queued: number } {
    const { board } = new Boards(cwd).get(boardId);
    const want = Array.isArray(o.frameIds) ? new Set(o.frameIds.map(String)) : null;
    const frames = board.frames.filter((f) => (want ? want.has(f.id) : f.status === 'approved' && !f.task));
    if (!frames.length) throw new BadRequest('there are no approved screens left to build');
    const cli = String(o.cli || 'claude');
    let queued = 0;
    for (const f of frames) {
      const key = `board:${boardId}:${f.id}`;
      if (this.building.has(key) || this.queue.some((q) => q.boardId === boardId && q.frameId === f.id)) continue;
      this.queue.push({ cwd, boardId, frameId: f.id, cli });
      queued++;
    }
    this.pump();
    return { queued };
  }

  queued(boardId: string): number { return this.queue.filter((q) => q.boardId === boardId).length; }

  /** Drops builds that have not started yet; returns how many. */
  cancelQueued(boardId: string): number {
    const before = this.queue.length;
    for (let i = this.queue.length - 1; i >= 0; i--) if (this.queue[i]!.boardId === boardId) this.queue.splice(i, 1);
    return before - this.queue.length;
  }

  private pump(): void {
    while (this.queue.length && this.runs.active().length < SCHEDULE_MAX_CONCURRENT) {
      const q = this.queue.shift()!;
      let f: Frame | undefined, title = '';
      try { const b = new Boards(q.cwd).get(q.boardId).board; f = b.frames.find((x) => x.id === q.frameId); title = b.title; } catch { /* board deleted */ }
      if (!f) continue;
      const id = `board:${q.boardId}:${f.id}`;
      const s: Schedule = {
        id, name: `Build: ${f.title}`.slice(0, 80), cwd: q.cwd, cli: q.cli, steps: [{ prompt: buildPrompt(f, title, q.cwd), continueOnFailure: false, passSummary: false }, { prompt: PR_STEP, continueOnFailure: false, passSummary: false }],
        askBefore: 'risky', worktree: true, rule: { kind: 'time', cron: '0 0 1 1 *' }, budget: { maxMinutes: BOARD_BUILD_MINUTES }, missed: 'skip', approvalTimeoutMin: 30, enabled: false, createdAt: '', updatedAt: '',
      };
      this.building.set(id, { cwd: q.cwd, boardId: q.boardId, frameId: f.id });
      void this.runs.execute(s, 'manual');
    }
  }

  private onRun(r: Run): void {
    const b = this.building.get(r.scheduleId);
    if (!b) { if (r.state !== 'running') this.pump(); return; } // any finished run frees a slot
    try {
      const boards = new Boards(b.cwd);
      const pr = r.steps[1]?.summary?.match(/https:\/\/\S+\/pull\/\d+/)?.[0];
      const task = { ...(r.sessionId ? { sessionId: r.sessionId } : {}), ...(pr ? { pr } : {}) };
      const cur = boards.get(b.boardId).board.frames.find((f) => f.id === b.frameId);
      if (cur && JSON.stringify(cur.task ?? {}) !== JSON.stringify(task) && (task.sessionId || task.pr)) {
        const board = boards.apply(b.boardId, [{ op: 'updateFrame', frameId: b.frameId, set: { task } }]);
        this.emit('changed', { cwd: b.cwd, boardId: b.boardId, version: board.version });
      }
    } catch { /* board or frame gone */ }
    if (r.state !== 'running') { this.building.delete(r.scheduleId); this.pump(); }
  }
}

/** One self-contained HTML file of the board: the board page in read-only mode with the data inside. */
export function exportSite(page: string, cwd: string, boardId: string): string {
  const { board } = new Boards(cwd).get(boardId);
  const designs: Record<string, Record<string, string>> = {};
  for (const f of board.frames) {
    if (f.source.kind !== 'html' || f.missing || f.pending) continue;
    try { designs[`${f.source.artifactId}@${f.source.version}`] = readVersion(cwd, f.source.artifactId, f.source.version).files; } catch { /* skip */ }
  }
  const data = JSON.stringify({ board: { ...board, frames: board.frames.map((f) => ({ ...f, task: undefined })) }, designs })
    .replace(/</g, '\\u003c').replace(new RegExp(String.fromCharCode(0x2028), 'g'), '\\u2028').replace(new RegExp(String.fromCharCode(0x2029), 'g'), '\\u2029');
  // a function, so `$'`, `$&` and the like in board text are not replacement patterns
  return page.replace('<script>', () => `<script>window.RC_STATIC = ${data};</script>\n<script>`);
}
