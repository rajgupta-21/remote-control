import { execFile, execFileSync, spawn, spawnSync } from 'node:child_process';
import { homedir } from 'node:os';
import { join } from 'node:path';
import type { AwakeBackend } from '../awake.ts';
import { rcHome } from '../config.ts';
import { LID_STATE_FILE } from '../constants/index.ts';
import type { OsKind } from '../types/index.ts';
import { macAwake } from './awake-mac.ts';
import { linuxAwake } from './awake-linux.ts';
import { windowsAwake } from './awake-windows.ts';
import { detectOs } from './os.ts';
import type { RunOut, ServiceBackend } from './service.ts';
import { macService } from './service-mac.ts';
import { linuxService } from './service-linux.ts';
import { windowsService } from './service-windows.ts';

export { detectOs };
export type { ServiceBackend, ServiceSpec } from './service.ts';

/** Runs a command, never throws; in WSL Windows tools run from /mnt/c so cmd.exe doesn't complain about UNC paths. */
export const runOut: RunOut = (cmd, args) =>
  new Promise((resolve) => {
    const cwd = cmd.endsWith('.exe') && process.platform === 'linux' ? '/mnt/c' : undefined;
    execFile(cmd, args, { cwd, windowsHide: true }, (err, stdout, stderr) => resolve({ code: err ? (typeof err.code === 'number' ? err.code : 1) : 0, stdout: String(stdout ?? ''), stderr: String(stderr ?? '') }));
  });

const startDetached = (args: string[]) => spawn(args[0], args.slice(1), { detached: true, stdio: 'ignore' }).unref();

function hasSystemdUser(): boolean {
  try {
    return spawnSync('systemctl', ['--user', 'show-environment'], { stdio: 'ignore' }).status === 0;
  } catch {
    return false;
  }
}

export function platform(os: OsKind = detectOs()) {
  return {
    os,
    awake(): AwakeBackend | null {
      if (os === 'mac') return macAwake(runOut, spawn);
      if (os === 'linux') return linuxAwake(spawn);
      return windowsAwake(runOut, spawn, join(rcHome(), LID_STATE_FILE));
    },
    service(): ServiceBackend {
      if (os === 'mac') return macService(runOut, homedir(), process.getuid?.() ?? 501);
      if (os === 'linux') return linuxService({ hasSystemd: hasSystemdUser(), home: homedir(), runOut, startDetached });
      return windowsService({
        os,
        distro: process.env.WSL_DISTRO_NAME,
        runOut,
        localAppData: async () => {
          if (os === 'windows') return process.env.LOCALAPPDATA ?? join(homedir(), 'AppData', 'Local');
          const r = await runOut('cmd.exe', ['/c', 'echo %LOCALAPPDATA%']);
          return r.stdout.trim();
        },
        toLocal: (w) => (os === 'wsl' ? execFileSync('wslpath', ['-u', w], { encoding: 'utf8' }).trim() : w),
      });
    },
  };
}
