import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

export function tempHome(): string {
  const dir = mkdtempSync(join(tmpdir(), 'rc-test-'));
  process.env.RC_HOME = dir;
  return dir;
}
