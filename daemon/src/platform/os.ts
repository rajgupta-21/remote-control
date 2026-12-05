import { existsSync } from 'node:fs';
import type { OsKind } from '../types/index.ts';

export type { OsKind };

const WSL_INTEROP = '/proc/sys/fs/binfmt_misc/WSLInterop';

/** Which platform backends to use. WSL is Linux inside a Windows VM, so it needs Windows-side keep-awake and start-up. */
export function detectOs(
  platform: string = process.platform,
  env: Record<string, string | undefined> = process.env,
  exists: (p: string) => boolean = existsSync,
): OsKind {
  if (platform === 'darwin') return 'mac';
  if (platform === 'win32') return 'windows';
  if (env.WSL_DISTRO_NAME || exists(WSL_INTEROP)) return 'wsl';
  return 'linux';
}
