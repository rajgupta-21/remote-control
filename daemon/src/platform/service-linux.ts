import { existsSync, mkdirSync, unlinkSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { SYSTEMD_DAEMON_UNIT, SYSTEMD_TUNNEL_UNIT } from '../constants/index.ts';
import type { RunOut, ServiceBackend, ServiceSpec } from './service.ts';

const DESKTOP = 'remote-control.desktop';
const unitName = (cmd: 'start' | 'tunnel') => (cmd === 'start' ? SYSTEMD_DAEMON_UNIT : SYSTEMD_TUNNEL_UNIT);

export function unitFile(s: ServiceSpec, cmd: 'start' | 'tunnel'): string {
  return `[Unit]
Description=Remote Control ${cmd === 'start' ? 'daemon' : 'tunnel'}

[Service]
ExecStart=${s.node} ${s.rc} ${cmd}
Environment=PATH=${s.path}
Restart=always
RestartSec=2

[Install]
WantedBy=default.target
`;
}

export function desktopFile(s: ServiceSpec): string {
  return `[Desktop Entry]
Type=Application
Name=Remote Control
Exec=${s.node} ${s.rc} supervise
X-GNOME-Autostart-enabled=true
NoDisplay=true
`;
}

type Opts = { hasSystemd: boolean; home: string; runOut: RunOut; startDetached: (args: string[]) => void };

/** systemd user units when available, otherwise an XDG autostart entry running `rc supervise`. */
export function linuxService(o: Opts): ServiceBackend {
  const unitDir = join(o.home, '.config', 'systemd', 'user');
  const autoDir = join(o.home, '.config', 'autostart');
  const both = ['start', 'tunnel'] as const;
  if (o.hasSystemd) {
    return {
      kind: 'systemd',
      async install(s) {
        mkdirSync(unitDir, { recursive: true });
        for (const cmd of both) writeFileSync(join(unitDir, unitName(cmd)), unitFile(s, cmd));
        await o.runOut('systemctl', ['--user', 'daemon-reload']);
        for (const cmd of both) {
          const r = await o.runOut('systemctl', ['--user', 'enable', '--now', unitName(cmd)]);
          if (r.code !== 0) throw new Error(`systemctl could not start ${unitName(cmd)}`);
        }
      },
      async uninstall() {
        for (const cmd of both) {
          await o.runOut('systemctl', ['--user', 'disable', '--now', unitName(cmd)]);
          const f = join(unitDir, unitName(cmd));
          if (existsSync(f)) unlinkSync(f);
        }
        await o.runOut('systemctl', ['--user', 'daemon-reload']);
      },
      async installed() {
        return (await o.runOut('systemctl', ['--user', 'is-enabled', SYSTEMD_DAEMON_UNIT])).code === 0;
      },
    };
  }
  return {
    kind: 'autostart',
    async install(s) {
      mkdirSync(autoDir, { recursive: true });
      writeFileSync(join(autoDir, DESKTOP), desktopFile(s));
      o.startDetached([s.node, s.rc, 'supervise']);
    },
    async uninstall() {
      const f = join(autoDir, DESKTOP);
      if (existsSync(f)) unlinkSync(f);
    },
    async installed() {
      return existsSync(join(autoDir, DESKTOP));
    },
  };
}
