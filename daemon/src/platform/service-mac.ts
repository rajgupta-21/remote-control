import { existsSync, mkdirSync, unlinkSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { LAUNCHD_LABEL, LAUNCHD_TUNNEL_LABEL, PMSET_PATH } from '../constants/index.ts';
import type { RunOut, ServiceBackend, ServiceSpec } from './service.ts';

const esc = (s: string) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
const labelFor = (cmd: 'start' | 'tunnel') => (cmd === 'start' ? LAUNCHD_LABEL : LAUNCHD_TUNNEL_LABEL);

/** LaunchAgent running `rc start` or `rc tunnel` at login, restarted if it exits. Separate agents, so restarting the daemon never touches the tunnel. */
export function plist(s: ServiceSpec, cmd: 'start' | 'tunnel'): string {
  return `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>${labelFor(cmd)}</string>
  <key>ProgramArguments</key>
  <array>
    <string>${esc(s.node)}</string>
    <string>${esc(s.rc)}</string>
    <string>${cmd}</string>
  </array>
  <key>EnvironmentVariables</key>
  <dict>
    <key>PATH</key>
    <string>${esc(s.path)}</string>
  </dict>
  <key>RunAtLoad</key>
  <true/>
  <key>KeepAlive</key>
  <true/>
  <key>StandardOutPath</key>
  <string>${esc(s.log)}</string>
  <key>StandardErrorPath</key>
  <string>${esc(s.log)}</string>
</dict>
</plist>
`;
}

/** The one sudo rule `rc install` offers on macOS: toggle lid-close sleep, nothing else. */
export function sudoersLine(user: string): string {
  return `${user} ALL=(root) NOPASSWD: ${PMSET_PATH} -a disablesleep 0, ${PMSET_PATH} -a disablesleep 1`;
}

/** `retryMs`: launchctl bootout returns before the old agent is gone, so bootstrap can fail briefly (error 5). */
export function macService(runOut: RunOut, home: string, uid: number, retryMs = 500): ServiceBackend {
  const dir = join(home, 'Library', 'LaunchAgents');
  const file = (cmd: 'start' | 'tunnel') => join(dir, `${labelFor(cmd)}.plist`);
  const both = ['start', 'tunnel'] as const;
  return {
    kind: 'launchd',
    async install(s) {
      mkdirSync(dir, { recursive: true });
      for (const cmd of both) {
        writeFileSync(file(cmd), plist(s, cmd));
        await runOut('launchctl', ['bootout', `gui/${uid}/${labelFor(cmd)}`]);
        let r = await runOut('launchctl', ['bootstrap', `gui/${uid}`, file(cmd)]);
        for (let i = 0; i < 10 && r.code !== 0; i++) {
          await new Promise((ok) => setTimeout(ok, retryMs));
          r = await runOut('launchctl', ['bootstrap', `gui/${uid}`, file(cmd)]);
        }
        if (r.code !== 0) throw new Error(`launchctl could not load ${labelFor(cmd)}`);
      }
    },
    async uninstall() {
      for (const cmd of both) {
        await runOut('launchctl', ['bootout', `gui/${uid}/${labelFor(cmd)}`]);
        if (existsSync(file(cmd))) unlinkSync(file(cmd));
      }
    },
    async installed() {
      return (await runOut('launchctl', ['print', `gui/${uid}/${LAUNCHD_LABEL}`])).code === 0;
    },
  };
}
