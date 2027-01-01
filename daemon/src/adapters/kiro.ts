import { spawn as nodeSpawn, execFile } from 'node:child_process';
import { oneShot } from './oneshot.ts';
import type { CliAdapter, CliInfo, RunFn, SavedSession } from '../types/index.ts';
import { CLI_EXEC_TIMEOUT_MS, KIRO_BIN as BIN } from '../constants/index.ts';
import { cliCommand } from '../platform/spawn.ts';
import { listKiroSaved } from './kiro-saved.ts';

export const run: RunFn = (cmd, args) =>
  new Promise((resolve, reject) => {
    const c = cliCommand(cmd, args);
    execFile(c.cmd, c.args, { shell: c.shell, timeout: CLI_EXEC_TIMEOUT_MS, maxBuffer: 16 * 1024 * 1024 }, (err, stdout) => {
      if (err && (err as NodeJS.ErrnoException).code === 'ENOENT') return reject(err);
      resolve({ code: err ? (typeof err.code === 'number' ? err.code : 1) : 0, stdout: String(stdout) });
    });
  });

export function makeKiroAdapter(deps: { spawn?: typeof nodeSpawn; run?: RunFn; platform?: string; savedRoot?: string } = {}): CliAdapter {
  const sp = deps.spawn ?? nodeSpawn;
  const rn = deps.run ?? run;
  return {
    id: 'kiro',
    name: BIN,
    async detect(): Promise<CliInfo> {
      const base = { id: 'kiro', name: BIN };
      try {
        const v = await rn(BIN, ['--version']);
        const version = v.stdout.match(/(\d+\.\d+\.\d+)/)?.[1];
        const who = await rn(BIN, ['whoami']);
        return { ...base, installed: true, version, loggedIn: who.code === 0 };
      } catch {
        return { ...base, installed: false };
      }
    },
    // The prompt goes as an argument; on native Windows the shell would split it and could run parts of it.
    oneShot: (deps.platform ?? process.platform) === 'win32' ? undefined : (prompt, cwd) => oneShot(BIN, ['chat', '--no-interactive', '--trust-tools=', prompt], cwd),
    spawn({ cwd, model, agent }) {
      const args = ['acp'];
      if (model) args.push('--model', model);
      if (agent) args.push('--agent', agent);
      const c = cliCommand(BIN, args);
      return sp(c.cmd, c.args, { cwd, shell: c.shell, stdio: ['pipe', 'pipe', 'pipe'] });
    },
    async listSaved(): Promise<SavedSession[]> {
      // The store on disk is the source for kiro-cli 3.x; the command adds older (v1/v2) sessions the store doesn't hold.
      const local = listKiroSaved(deps.savedRoot);
      const known = new Set(local.map((x) => x.id));
      const cmd = await rn(BIN, ['chat', '--list-sessions', '--format', 'json', '--all-cwds']).then((r) => parseSaved(r.stdout), () => []);
      return [...local, ...cmd.filter((x) => !known.has(x.id))];
    },
  };
}

/** Parses `--list-sessions --format json --all-cwds` output (one JSON envelope per line or a JSON array). Shape confirmed in Task 0 notes. */
export function parseSaved(out: string): SavedSession[] {
  const result: SavedSession[] = [];
  const docs: any[] = [];
  const trimmed = out.trim();
  if (!trimmed) return result;
  try {
    docs.push(JSON.parse(trimmed));
  } catch {
    for (const line of trimmed.split('\n')) {
      try { docs.push(JSON.parse(line)); } catch { /* skip */ }
    }
  }
  const visit = (d: any, cwd?: string) => {
    if (Array.isArray(d)) return d.forEach((x) => visit(x, cwd));
    if (!d || typeof d !== 'object') return;
    const here = d.cwd ?? d.directory ?? cwd;
    const list = d.sessions ?? d.items;
    if (Array.isArray(list)) return list.forEach((x: any) => visit(x, here));
    const id = d.id ?? d.sessionId ?? d.session_id;
    if (id) {
      result.push({
        id: String(id),
        cwd: String(d.cwd ?? here ?? ''),
        title: String(d.title ?? d.name ?? d.summary ?? 'Untitled session'),
        updatedAt: String(d.updatedAt ?? d.updated_at ?? d.lastModified ?? ''),
      });
    }
  };
  docs.forEach((d) => visit(d));
  return result;
}

export const kiroAdapter = makeKiroAdapter();
