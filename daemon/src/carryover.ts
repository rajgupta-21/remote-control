// The hand-over a new session gets when work moves from one CLI to another. Built from rc's event log only: the CLI
// that stopped can't be asked to summarise (it is out of usage), and a model call would cost time and usage.

/** Character budget for the whole brief, and for its parts. */
export const CARRYOVER_MAX = 6_000;
const GOAL_MAX = 1_500;
const PROMPT_MAX = 400;
const RECENT_PROMPTS = 5;
const REPLY_MAX = 1_500;
const FILES_MAX = 40;

export type CarryOverInput = {
  /** The old session's log, oldest first. */
  events: { event: any }[];
  /** Display names, e.g. "Claude" and "Kiro". */
  from: string;
  to: string;
  /** Files the old session edited (relative to its folder). */
  files: string[];
  /** The prompt that hit the limit; it is also sent as the new session's first message. */
  failedPrompt?: string;
};

const clip = (s: string, n: number) => (s.length <= n ? s : `${s.slice(0, n - 1).trimEnd()}…`);
/** Long replies keep their start and end: the end usually says where the work stopped. */
const ends = (s: string, n: number) => (s.length <= n ? s : `${s.slice(0, Math.floor(n * 0.4)).trimEnd()}\n…\n${s.slice(s.length - Math.floor(n * 0.6)).trimStart()}`);
const oneLine = (s: string) => s.replace(/\s+/g, ' ').trim();

/** The user's prompts and, per turn, the agent's reply text, in order. */
function turns(events: { event: any }[]): { prompt: string; reply: string }[] {
  const out: { prompt: string; reply: string }[] = [];
  for (const { event: e } of events) {
    if (e?.kind === 'user' && typeof e.text === 'string') out.push({ prompt: e.text, reply: '' });
    else if (e?.kind === 'acp' && e.update?.sessionUpdate === 'agent_message_chunk' && e.update.content?.type === 'text' && out.length) {
      out[out.length - 1]!.reply += String(e.update.content.text ?? '');
    }
  }
  return out;
}

/** The brief, as text for the new agent. Sections with nothing in them are left out. */
export function buildCarryOver(o: CarryOverInput): string {
  const all = turns(o.events);
  const failed = o.failedPrompt?.trim();
  // The failed prompt is usually the log's last prompt (it was shown before the turn failed): not "recent" as well.
  const done = failed && all.length && all[all.length - 1]!.prompt.trim() === failed ? all.slice(0, -1) : all;
  const goal = done[0]?.prompt.trim() || failed || '';
  const recent = done.slice(1).slice(-RECENT_PROMPTS).map((t) => `- ${clip(oneLine(t.prompt), PROMPT_MAX)}`);
  const lastReply = [...done].reverse().find((t) => t.reply.trim())?.reply.trim() ?? '';
  const files = [...new Set(o.files)].slice(0, FILES_MAX);
  const parts = [
    `You are continuing a task that ${o.from} was working on in this folder. ${o.from} stopped because it reached its usage limit, possibly in the middle of a change. Run \`git status\` and \`git diff\` first, and finish or repair any half-done edit before you go on.`,
    goal ? `## The goal\n${clip(goal, GOAL_MAX)}` : '',
    recent.length ? `## The user's recent requests\n${recent.join('\n')}` : '',
    files.length ? `## Files changed so far\n${files.map((f) => `- ${f}`).join('\n')}${o.files.length > FILES_MAX ? `\n- …and ${o.files.length - FILES_MAX} more` : ''}` : '',
    lastReply ? `## ${o.from}'s last reply\n${ends(lastReply, REPLY_MAX)}` : '',
    failed && failed !== goal ? `## What the user asked when ${o.from} stopped\n${clip(failed, GOAL_MAX)}` : '',
    `Carry on from here as ${o.to}. The user's message follows.`,
  ].filter(Boolean);
  let text = parts.join('\n\n');
  if (text.length > CARRYOVER_MAX) text = `${text.slice(0, CARRYOVER_MAX - 1)}…`;
  return text;
}
