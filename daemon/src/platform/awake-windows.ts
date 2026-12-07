import type { ChildProcess, spawn as nodeSpawn } from 'node:child_process';
import { existsSync, readFileSync, unlinkSync, writeFileSync } from 'node:fs';
import type { AwakeBackend } from '../awake.ts';

export type RunOut = (cmd: string, args: string[]) => Promise<{ code: number; stdout: string }>;
type Lid = { ac: number; dc: number };

const LID = ['SCHEME_CURRENT', 'SUB_BUTTONS', 'LIDACTION'];
/** Holds ES_CONTINUOUS|ES_SYSTEM_REQUIRED until stdin closes, i.e. until the daemon goes away. */
const HOLD_SCRIPT = [
  "Add-Type -Name P -Namespace RC -MemberDefinition '[DllImport(\"kernel32.dll\")] public static extern uint SetThreadExecutionState(uint f);'",
  '[RC.P]::SetThreadExecutionState([uint32]2147483649) | Out-Null',
  '[Console]::In.ReadToEnd() | Out-Null',
].join('; ');

/** Reads the lid action indexes from `powercfg /q`. Falls back to the last two hex values for non-English Windows. */
export function parseLidAction(out: string): Lid | null {
  const ac = out.match(/AC Power Setting Index:\s*0x([0-9a-f]+)/i);
  const dc = out.match(/DC Power Setting Index:\s*0x([0-9a-f]+)/i);
  if (ac && dc) return { ac: parseInt(ac[1], 16), dc: parseInt(dc[1], 16) };
  const all = [...out.matchAll(/0x([0-9a-f]{8})\b/gi)].map((m) => parseInt(m[1], 16));
  return all.length >= 2 ? { ac: all.at(-2)!, dc: all.at(-1)! } : null;
}

/**
 * Windows and WSL (via interop): a PowerShell helper keeps the system awake; lid-close is protected by
 * setting the current scheme's lid action to "do nothing" (unelevated, best effort), restored afterwards.
 */
export function windowsAwake(runOut: RunOut, spawn: typeof nodeSpawn, stateFile: string): AwakeBackend {
  let holder: ChildProcess | null = null;
  const powercfg = (...args: string[]) => runOut('powercfg.exe', args).catch(() => ({ code: 1, stdout: '' }));

  const apply = async (v: Lid): Promise<boolean> => {
    const a = await powercfg('/setacvalueindex', ...LID, String(v.ac));
    const d = a.code === 0 ? await powercfg('/setdcvalueindex', ...LID, String(v.dc)) : a;
    const s = d.code === 0 ? await powercfg('/setactive', 'SCHEME_CURRENT') : d;
    return s.code === 0;
  };

  /**
   * The current lid action. Many laptops mark it hidden, and `/q` skips hidden settings, so ask `/qh` first
   * (it includes them); `/q` stays as a fallback for Windows builds without `/qh`.
   */
  const readLid = async (): Promise<Lid | null> => {
    for (const flag of ['/qh', '/q']) {
      const q = await powercfg(flag, ...LID);
      const v = q.code === 0 ? parseLidAction(q.stdout) : null;
      if (v) return v;
    }
    return null;
  };

  const restore = async () => {
    if (!existsSync(stateFile)) return;
    let saved: Lid | null = null;
    try { saved = JSON.parse(readFileSync(stateFile, 'utf8')); } catch {}
    // Keep the file if Windows refused (e.g. during shutdown): the next start's recover() tries again.
    if (saved && !(await apply(saved))) return;
    try { unlinkSync(stateFile); } catch {}
  };

  return {
    method: 'powercfg',
    recover: restore,
    async engage(wantLid = true) {
      try {
        holder = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', HOLD_SCRIPT], { stdio: ['pipe', 'ignore', 'ignore'] });
        holder.on?.('error', () => { holder = null; });
      } catch {
        holder = null;
      }
      if (!wantLid) return { holding: !!holder, lidProtected: false };
      const old = await readLid();
      if (!old) return { holding: !!holder, lidProtected: false, detail: "Couldn't read this PC's lid setting (powercfg)" };
      // Already "do nothing" — set by the user, or held by another daemon. Nothing to change and nothing to restore:
      // saving 0 as "the original" would leave the lid stuck at do-nothing after we stop.
      if (old.ac === 0 && old.dc === 0) return { holding: !!holder, lidProtected: true };
      writeFileSync(stateFile, JSON.stringify(old));
      if (await apply({ ac: 0, dc: 0 })) return { holding: !!holder, lidProtected: true };
      await restore();
      return { holding: !!holder, lidProtected: false, detail: 'Windows refused to change the lid action (locked by policy?)' };
    },
    async release() {
      holder?.stdin?.end();
      holder?.kill();
      holder = null;
      await restore();
    },
  };
}
