import { existsSync, mkdirSync, unlinkSync, writeFileSync } from 'node:fs';
import { WIN_RUN_VALUE } from '../constants/index.ts';
import type { OsKind } from '../types/index.ts';
import type { RunOut, ServiceBackend, ServiceSpec } from './service.ts';

const RUN_KEY = 'HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run';

/**
 * What the Run entry starts. In WSL the long-lived wsl.exe also keeps the distro from shutting down.
 * `--exec` starts no login shell, so the install-time PATH (where kiro-cli/claude live) is passed explicitly.
 * The distro name is left unquoted: when started from wscript, wsl.exe keeps the quotes and fails with
 * WSL_E_DISTRO_NOT_FOUND. Distro names cannot contain spaces, so no quoting is needed.
 */
export function launchCommand(s: ServiceSpec, os: OsKind, distro: string | undefined): string {
  if (os === 'wsl') {
    if (!distro) throw new Error('WSL_DISTRO_NAME is not set — run rc install from inside your WSL distro');
    return `wsl.exe -d ${distro} --exec /usr/bin/env "PATH=${s.path}" ${s.node} ${s.rc} supervise`;
  }
  return `"${s.node}" "${s.rc}" supervise`;
}

/** Runs `cmd` with no window (style 0) and returns immediately. */
export function vbsScript(cmd: string): string {
  return `CreateObject("WScript.Shell").Run "${cmd.replace(/"/g, '""')}", 0, False\r\n`;
}

type Opts = {
  os: OsKind;
  distro: string | undefined;
  runOut: RunOut;
  /** %LOCALAPPDATA% as a Windows path. */
  localAppData: () => Promise<string>;
  /** Windows path → path this process can write (wslpath -u in WSL, identity on Windows). */
  toLocal: (winPath: string) => string;
};

/** Start at login via a per-user Run entry (no admin needed) that launches a hidden `rc supervise`. */
export function windowsService(o: Opts): ServiceBackend {
  const paths = async () => {
    const dir = `${(await o.localAppData()).replace(/[\\/]+$/, '')}\\remote-control`;
    return { dir, vbs: `${dir}\\start.vbs` };
  };
  return {
    kind: 'run-key',
    async install(s) {
      const { dir, vbs } = await paths();
      mkdirSync(o.toLocal(dir), { recursive: true });
      writeFileSync(o.toLocal(vbs), vbsScript(launchCommand(s, o.os, o.distro)));
      const r = await o.runOut('reg.exe', ['add', RUN_KEY, '/v', WIN_RUN_VALUE, '/t', 'REG_SZ', '/d', `wscript.exe "${vbs}"`, '/f']);
      if (r.code !== 0) throw new Error('could not add the start-at-login entry');
      await o.runOut('wscript.exe', [vbs]);
    },
    async uninstall() {
      await o.runOut('reg.exe', ['delete', RUN_KEY, '/v', WIN_RUN_VALUE, '/f']);
      const { vbs } = await paths().catch(() => ({ vbs: '' }));
      if (vbs && existsSync(o.toLocal(vbs))) unlinkSync(o.toLocal(vbs));
    },
    async installed() {
      return (await o.runOut('reg.exe', ['query', RUN_KEY, '/v', WIN_RUN_VALUE])).code === 0;
    },
  };
}
