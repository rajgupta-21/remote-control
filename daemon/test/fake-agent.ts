// A tiny ACP agent used by tests. Behaviour is driven by the prompt text:
//   "echo X"   -> one agent_message_chunk "X", stopReason end_turn
//   "edit F"   -> tool_call kind edit on F, writes F in cwd, completes
//   "run C"    -> asks permission (execute) and replies with the chosen optionId
//   "crash"    -> exits with code 1 mid-turn
//   "slow"     -> waits until session/cancel, then stopReason cancelled
//   "blocks…"  -> replies with the prompt's content block types, e.g. "text,image"
//   "two"      -> asks two permissions at once (like two sub-agents), replies with both choices
//   "ask"      -> asks a form question (elicitation/create) and replies "<action>:<content json>"
//   "Notes from earlier work…" -> replies with the whole prompt text (knowledge memory tests)
import { agent, ndJsonStream, methods } from '@agentclientprotocol/sdk/unstable';
import { Readable, Writable } from 'node:stream';
import { writeFileSync } from 'node:fs';
import { join } from 'node:path';

const sessions = new Map<string, { cwd: string; mcp: any[]; cancel?: () => void }>();
let n = 0;

const app = agent({ name: 'fake' })
  .onRequest(methods.agent.initialize, () => ({
    protocolVersion: 1,
    agentCapabilities: {
      loadSession: process.env.FAKE_LOAD === '1', promptCapabilities: { image: process.env.FAKE_IMAGE === '1' },
      ...(process.env.FAKE_MCP === '1' ? { mcpCapabilities: { http: true } } : {}),
    },
    agentInfo: { name: 'fake', version: '0.0.1' },
  }))
  .onRequest(methods.agent.session.new, ({ params }) => {
    const sessionId = `s${++n}`;
    sessions.set(sessionId, { cwd: params.cwd, mcp: params.mcpServers ?? [] });
    return { sessionId };
  })
  .onRequest(methods.agent.session.load, async ({ params, client }) => {
    sessions.set(params.sessionId, { cwd: params.cwd, mcp: params.mcpServers ?? [] });
    // Like real agents (ACP session/load), FAKE_REPLAY=1 replays the earlier conversation before answering.
    if (process.env.FAKE_REPLAY === '1') {
      const up = (update: any) => client.notify(methods.client.session.update, { sessionId: params.sessionId, update });
      await up({ sessionUpdate: 'user_message_chunk', content: { type: 'text', text: 'Fix the ' } });
      await up({ sessionUpdate: 'user_message_chunk', content: { type: 'text', text: 'login bug' } });
      await up({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Fixed it.' } });
      await up({ sessionUpdate: 'tool_call', toolCallId: 'old-edit', title: 'Edit old.ts', kind: 'edit', status: 'completed', locations: [{ path: join(params.cwd, 'old.ts') }] });
    }
    return {};
  })
  .onNotification(methods.agent.session.cancel, ({ params }) => {
    sessions.get(params.sessionId)?.cancel?.();
  })
  .onRequest(methods.agent.session.prompt, async ({ params, client }) => {
    const s = sessions.get(params.sessionId)!;
    const text = params.prompt.map((b: any) => (b.type === 'text' ? b.text : '')).join('');
    const say = (t: string) =>
      client.notify(methods.client.session.update, {
        sessionId: params.sessionId,
        update: { sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: t } },
      });
    if (text.startsWith('Notes from earlier work')) {
      await say(text);
      return { stopReason: 'end_turn' };
    }
    if (text.startsWith('echo ')) {
      await say(text.slice(5));
      return { stopReason: 'end_turn' };
    }
    if (text.startsWith('edit ')) {
      const f = text.slice(5).trim();
      const toolCallId = 't-edit';
      await client.notify(methods.client.session.update, {
        sessionId: params.sessionId,
        update: { sessionUpdate: 'tool_call', toolCallId, title: `Edit ${f}`, kind: 'edit', status: 'in_progress', locations: [{ path: join(s.cwd, f) }] },
      });
      writeFileSync(join(s.cwd, f), 'hello\n');
      await client.notify(methods.client.session.update, {
        sessionId: params.sessionId,
        update: { sessionUpdate: 'tool_call_update', toolCallId, status: 'completed' },
      });
      return { stopReason: 'end_turn' };
    }
    if (text.startsWith('run ')) {
      const cmd = text.slice(4);
      const res = await client.request(methods.client.session.requestPermission, {
        sessionId: params.sessionId,
        toolCall: { toolCallId: 't-run', title: cmd, kind: 'execute', status: 'pending', rawInput: { command: cmd } },
        options: [
          { optionId: 'allow', name: 'Allow', kind: 'allow_once' },
          { optionId: 'always', name: 'Always allow', kind: 'allow_always' },
          { optionId: 'deny', name: 'Deny', kind: 'reject_once' },
        ],
      });
      const o = res.outcome as any;
      await say(o.outcome === 'selected' ? `chose:${o.optionId}` : 'chose:cancelled');
      return { stopReason: 'end_turn' };
    }
    if (text === 'mcp') {
      await say(JSON.stringify(s.mcp.map((m: any) => m.name)));
      return { stopReason: 'end_turn' };
    }
    if (text.startsWith('blocks')) {
      await say(params.prompt.map((b: any) => b.type).join(','));
      return { stopReason: 'end_turn' };
    }
    if (text === 'two') {
      const ask = (id: string, title: string) =>
        client.request(methods.client.session.requestPermission, {
          sessionId: params.sessionId,
          toolCall: { toolCallId: id, title, kind: 'execute', status: 'pending' },
          options: [
            { optionId: 'allow', name: 'Allow', kind: 'allow_once' },
            { optionId: 'deny', name: 'Deny', kind: 'reject_once' },
          ],
        });
      const [a, b] = await Promise.all([ask('t-a', 'first cmd'), ask('t-b', 'second cmd')]);
      await say(`a:${(a.outcome as any).optionId} b:${(b.outcome as any).optionId}`);
      return { stopReason: 'end_turn' };
    }
    if (text === 'noisy') {
      process.stderr.write('x'.repeat(256 * 1024));
      await say('quiet now');
      return { stopReason: 'end_turn' };
    }
    if (text === 'ask') {
      const r: any = await client.request(methods.client.elicitation.create, {
        mode: 'form', sessionId: params.sessionId, message: 'Which database?',
        requestedSchema: { type: 'object', properties: {
          question_0: { type: 'string', title: 'Database', oneOf: [{ const: 'Redis', title: 'Redis' }, { const: 'SQLite', title: 'SQLite' }] },
          question_0_custom: { type: 'string', title: 'Other' },
        } },
      } as any);
      await say(r.action === 'accept' ? `accept:${JSON.stringify(r.content)}` : r.action);
      return { stopReason: 'end_turn' };
    }
    if (text === 'crash') {
      setTimeout(() => process.exit(1), 10);
      await new Promise(() => {});
    }
    if (text === 'fail') throw new Error('model refused');
    if (text === 'slow') {
      await new Promise<void>((r) => (s.cancel = r));
      return { stopReason: 'cancelled' };
    }
    await say('ok');
    return { stopReason: 'end_turn' };
  });

app.connect(ndJsonStream(Writable.toWeb(process.stdout) as any, Readable.toWeb(process.stdin) as any));
