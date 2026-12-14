// Every folder that has Design boards, so the Design tab finds them wherever they live (not only in recent projects).
// A folder is added when a board is made there (phone or session tool); folders that are gone, or have no boards left,
// are dropped the next time the list is read.
import { realpathSync } from 'node:fs';

import { Boards } from './boards.ts';
import { readStore, writeStore } from './store.ts';

type Data = { folders: string[] };
const SCHEMA = 1;

const real = (dir: string): string | undefined => { try { return realpathSync(dir); } catch { return undefined; } };
const hasBoards = (dir: string): boolean => { try { return new Boards(dir).list().length > 0; } catch { return false; } };

export class BoardFolders {
  private readonly file: string;
  constructor(file: string) { this.file = file; }

  private read(): string[] {
    try { return readStore<Data>(this.file, { schema: SCHEMA, empty: () => ({ folders: [] }) }).folders.filter((f) => typeof f === 'string'); } catch { return []; }
  }
  private save(folders: string[]): void { writeStore<Data>(this.file, SCHEMA, { folders }); }

  /** Remember [dir] (stored as its real path). */
  add(dir: string): void {
    const r = real(dir);
    if (!r) return;
    const cur = this.read();
    if (!cur.includes(r)) this.save([...cur, r]);
  }

  /** Add each of [dirs] that has boards (first start: covers boards made before this list existed). */
  seed(dirs: string[]): void {
    const cur = this.read();
    const add = [...new Set(dirs.map(real).filter((d): d is string => !!d && hasBoards(d)))].filter((d) => !cur.includes(d));
    if (add.length) this.save([...cur, ...add]);
  }

  /** The folders that still exist and still have boards; the rest are dropped from the file. */
  list(): string[] {
    const cur = this.read();
    const keep = cur.filter((d) => real(d) === d && hasBoards(d));
    if (keep.length !== cur.length) this.save(keep);
    return keep;
  }
}
