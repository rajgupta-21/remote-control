import { EventEmitter } from 'node:events';
import type { ChildProcess } from 'node:child_process';
import { Readable, Writable } from 'node:stream';
import { client, ndJsonStream, methods, type ClientConnection } from '@agentclientprotocol/sdk/unstable';

import { Unsupported } from './errors.ts';
import type { ContentBlock } from './attachments.ts';
import type { AcpPermissionReq as PermissionReq, AgentSessionInfo as SessionInfo } from './types/index.ts';
import { CLIENT_INFO, STDERR_TAIL_BYTES } from './constants/index.ts';

export { Unsupported };
export type { PermissionReq };

/**
 * One ACP agent process. Wraps the official ACP library's client connection.
 * Events: 'update' (sessionId, update), 'permission' (req, respond), 'exit' (code).
 */
/** The user's reply to an elicitation (ACP CreateElicitationResponse). */
export type ElicitationAnswer = { action: 'accept'; content: Record<string, unknown> } | { action: 'decline' } | { action: 'cancel' };

export class AcpAgent extends EventEmitter {
  caps: { loadSession: boolean; raw: any } = { loadSession: false, raw: {} };
  /** The agent accepts image content blocks in prompts. */
  imageOk = false;
  readonly sessions = new Map<string, SessionInfo>();
  private conn!: ClientConnection;
  private child: ChildProcess;
  private exited = false;
  private exitWaiters: ((e: Error) => void)[] = [];
  private errTail = '';

  /** Last few KB the CLI wrote to stderr (it is always drained so the CLI can never block on it). */
  stderrTail(): string {
    return this.errTail;
  }

  private constructor(child: ChildProcess) {
    super();
    this.child = child;
  }

  static async start(child: ChildProcess): Promise<AcpAgent> {
    const a = new AcpAgent(child);
    const app = client({ name: 'rc' })
      .onNotification(methods.client.session.update, ({ params }) => {
        a.emit('update', params.sessionId, params.update);
      })
      .onRequest(methods.client.session.requestPermission, ({ params }) =>
        new Promise((resolve) => {
          let done = false;
          const respond = (optionId: string | null) => {
            if (done) return;
            done = true;
            resolve(optionId === null ? { outcome: { outcome: 'cancelled' } } : { outcome: { outcome: 'selected', optionId } });
          };
          if (a.listenerCount('permission') === 0) return respond(null);
          a.emit('permission', params as unknown as PermissionReq, respond);
        }),
      )
      // Questions with choices (Claude's AskUserQuestion, MCP forms). Without a listener, or for URL mode, cancel.
      .onRequest(methods.client.elicitation.create, ({ params }) =>
        new Promise((resolve) => {
          let done = false;
          const respond = (r: ElicitationAnswer) => {
            if (done) return;
            done = true;
            resolve(r as any);
          };
          const p: any = params;
          if (p?.mode !== 'form' || a.listenerCount('question') === 0) return respond({ action: 'cancel' });
          a.emit('question', p, respond);
        }),
      );
    child.stderr?.on('data', (d: Buffer) => {
      a.errTail = (a.errTail + d.toString('utf8')).slice(-STDERR_TAIL_BYTES);
    });
    a.conn = app.connect(
      ndJsonStream(Writable.toWeb(child.stdin!) as WritableStream<Uint8Array>, Readable.toWeb(child.stdout!) as ReadableStream<Uint8Array>),
    );
    child.on('exit', (code) => {
      a.exited = true;
      const err = new Error(`agent exited with code ${code}`);
      a.exitWaiters.splice(0).forEach((w) => w(err));
      a.conn.close(err);
      a.emit('exit', code);
    });
    child.on('error', (e) => {
      a.exitWaiters.splice(0).forEach((w) => w(e));
    });
    const init: any = await a.guard(
      a.conn.agent.request(methods.agent.initialize, {
        protocolVersion: 1,
        clientCapabilities: { fs: { readTextFile: false, writeTextFile: false }, terminal: false, elicitation: { form: {} } },
        clientInfo: CLIENT_INFO,
      } as any),
    );
    a.caps = { loadSession: !!init?.agentCapabilities?.loadSession, raw: init };
    a.imageOk = !!init?.agentCapabilities?.promptCapabilities?.image;
    return a;
  }

  /** Rejects as soon as the process exits, so callers never hang on a dead agent. */
  private guard<T>(p: Promise<T>): Promise<T> {
    if (this.exited) return Promise.reject(new Error('agent exited'));
    return new Promise<T>((resolve, reject) => {
      this.exitWaiters.push(reject);
      p.then(resolve, reject);
    });
  }

  /** The agent takes extra system prompt text on session/new and /load (`sessionCapabilities.systemPrompt`, Claude). */
  get systemPromptOk(): boolean {
    return !!this.caps.raw?.agentCapabilities?.sessionCapabilities?.systemPrompt;
  }

  /** ACP `systemPrompt` (append mode) for [text], when the agent takes one; else nothing is added. */
  private systemPrompt(text?: string): object {
    return text && this.systemPromptOk ? { systemPrompt: { mode: 'append', content: [{ type: 'text', text }] } } : {};
  }

  /** [mcpServers]: extra tool servers for the session (ACP `McpServer` entries), e.g. rc's note tools. [system]: text added to the system prompt (see systemPromptOk). */
  async newSession(cwd: string, mcpServers: object[] = [], system?: string): Promise<string> {
    const r: any = await this.guard(this.conn.agent.request(methods.agent.session.new, { cwd, mcpServers, ...this.systemPrompt(system) } as any));
    this.sessions.set(r.sessionId, { modes: r.modes, configOptions: r.configOptions, models: r.models });
    return r.sessionId;
  }

  async loadSession(sessionId: string, cwd: string, mcpServers: object[] = [], system?: string): Promise<void> {
    if (!this.caps.loadSession) throw new Unsupported('agent cannot load sessions');
    const r: any = await this.guard(this.conn.agent.request(methods.agent.session.load, { sessionId, cwd, mcpServers, ...this.systemPrompt(system) } as any));
    this.sessions.set(sessionId, { modes: r?.modes, configOptions: r?.configOptions, models: r?.models });
  }

  async prompt(sessionId: string, prompt: string | ContentBlock[]): Promise<{ stopReason: string }> {
    const blocks = typeof prompt === 'string' ? [{ type: 'text', text: prompt }] : prompt;
    const r: any = await this.guard(
      this.conn.agent.request(methods.agent.session.prompt, { sessionId, prompt: blocks } as any),
    );
    return { stopReason: r.stopReason };
  }

  cancel(sessionId: string): void {
    if (this.exited) return;
    this.conn.agent.notify(methods.agent.session.cancel, { sessionId }).catch(() => {});
  }

  async setMode(sessionId: string, modeId: string): Promise<void> {
    const s = this.sessions.get(sessionId);
    if (!s?.modes?.availableModes?.some((m: any) => m.id === modeId)) throw new Unsupported('mode not available');
    await this.guard(this.conn.agent.request(methods.agent.session.setMode, { sessionId, modeId }));
  }

  async setModel(sessionId: string, modelId: string): Promise<void> {
    const s = this.sessions.get(sessionId);
    const opt = s?.configOptions?.find((o: any) => o.category === 'model' || o.id === 'model');
    if (opt) {
      await this.guard(this.conn.agent.request(methods.agent.session.setConfigOption, { sessionId, configId: opt.id, value: modelId } as any));
      return;
    }
    if (s?.models?.availableModels) {
      await this.guard(this.conn.agent.request('session/set_model', { sessionId, modelId }));
      return;
    }
    throw new Unsupported('model selection not available');
  }

  kill(): void {
    if (!this.exited) this.child.kill('SIGTERM');
  }
}
