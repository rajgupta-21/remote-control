/** How to launch a coding CLI. npm installs `.cmd` shims on Windows, which only run through the shell. */
export function cliCommand(bin: string, args: string[], plat: string = process.platform): { cmd: string; args: string[]; shell: boolean } {
  return { cmd: bin, args, shell: plat === 'win32' };
}
