// "While you were away": what each session did since the app was last open. A template, no agent call.
import type { SessionSummary } from './types/index.ts';

export type RecapItem = { sessionId: string; title: string; project: string; state: string; prompts: number; toolCalls: number; filesChanged: number; needsYou: boolean; last?: string };

export function recapItems(sessions: Pick<SessionSummary, 'id' | 'title' | 'project' | 'state' | 'filesChanged'>[], log: (id: string) => { ts: number; event: any }[], since: number): RecapItem[] {
  const out: RecapItem[] = [];
  for (const s of sessions) {
    const events = log(s.id).filter((e) => e.ts > since);
    if (!events.length) continue;
    let prompts = 0, toolCalls = 0, reply = '';
    for (const { event: e } of events) {
      if (e.kind === 'user') { prompts++; reply = ''; }
      else if (e.kind === 'acp' && e.update?.sessionUpdate === 'tool_call') toolCalls++;
      else if (e.kind === 'acp' && e.update?.sessionUpdate === 'agent_message_chunk' && e.update.content?.type === 'text') reply += e.update.content.text;
    }
    const last = reply.split('\n').map((l) => l.trim()).find(Boolean)?.slice(0, 200);
    out.push({ sessionId: s.id, title: s.title, project: s.project, state: s.state, prompts, toolCalls, filesChanged: s.filesChanged, needsYou: s.state === 'needs_you', ...(last ? { last } : {}) });
  }
  return out.sort((a, b) => Number(b.needsYou) - Number(a.needsYou));
}
