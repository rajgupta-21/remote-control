import { spawn as nodeSpawn } from 'node:child_process';
import { listClaudeSaved } from './claude-saved.ts';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { oneShot } from './oneshot.ts';
import type { CliAdapter, CliInfo, RunFn } from '../types/index.ts';
import { CLAUDE_ACP_PACKAGE, CLAUDE_BIN, CLAUDE_NAME } from '../constants/index.ts';
import { run as defaultRun } from './kiro.ts';

/** Path to the bundled ACP adapter for Claude Code (official @agentclientprotocol/claude-agent-acp). */
function bundledEntry(): string {
  const req = createRequire(import.meta.url);
  return join(dirname(req.resolve(`${CLAUDE_ACP_PACKAGE}/package.json`)), 'dist', 'index.js');
}

/**
 * Claude Code over ACP. The adapter uses the Claude Code login already on this Mac (`claude auth status`).
 * Model and mode are switched in-session (ACP config options), so spawn takes no flags.
 */
export function makeClaudeAdapter(deps: { spawn?: typeof nodeSpawn; run?: RunFn; entry?: string; savedRoot?: string } = {}): CliAdapter {
  const sp = deps.spawn ?? nodeSpawn;
  const rn = deps.run ?? defaultRun;
  return {
    id: 'claude',
    name: CLAUDE_NAME,
    async detect(): Promise<CliInfo> {
      const base = { id: 'claude', name: CLAUDE_NAME };
      try {
        const v = await rn(CLAUDE_BIN, ['--version']);
        const version = v.stdout.match(/(\d+\.\d+\.\d+)/)?.[1];
        const st = await rn(CLAUDE_BIN, ['auth', 'status']);
        let loggedIn = false;
        try { loggedIn = JSON.parse(st.stdout).loggedIn === true; } catch { loggedIn = st.code === 0; }
        return { ...base, installed: true, version, loggedIn };
      } catch {
        return { ...base, installed: false };
      }
    },
    async listSaved() { return listClaudeSaved(deps.savedRoot); },
    oneShot: (prompt, cwd) => oneShot(CLAUDE_BIN, ['-p', '--output-format', 'text'], cwd, prompt),
    spawn({ cwd }) {
      return sp(process.execPath, [deps.entry ?? bundledEntry()], { cwd, stdio: ['pipe', 'pipe', 'pipe'] });
    },
  };
}

export const claudeAdapter = makeClaudeAdapter();
