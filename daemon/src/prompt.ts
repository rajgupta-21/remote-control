import { createInterface } from 'node:readline';

export type Asker = ((question: string) => Promise<string>) & { close(): void };

/**
 * One readline for the whole command, so answers piped in together (`printf 'y\nn\n' | rc install`)
 * reach each question in turn. Questions after input ends resolve to '' (the default) instead of hanging.
 */
export function makeAsker(input: NodeJS.ReadableStream, output: NodeJS.WritableStream): Asker {
  const rl = createInterface({ input, terminal: false });
  const lines: string[] = [];
  const waiting: ((s: string) => void)[] = [];
  let ended = false;
  rl.on('line', (l) => {
    const w = waiting.shift();
    if (w) w(l); else lines.push(l);
  });
  rl.on('close', () => {
    ended = true;
    waiting.splice(0).forEach((w) => w(''));
  });
  const ask = ((q: string) => {
    output.write(q);
    const norm = (s: string) => s.trim().toLowerCase();
    if (lines.length) return Promise.resolve(norm(lines.shift()!));
    if (ended) return Promise.resolve('');
    return new Promise<string>((r) => waiting.push((s) => r(norm(s))));
  }) as Asker;
  ask.close = () => rl.close();
  return ask;
}
