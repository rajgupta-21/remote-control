// Code structure for the knowledge graph: the imports and top-level declarations of one file.
// TypeScript/JavaScript use the TypeScript compiler API when it can be loaded (it is a devDependency, so it is
// imported lazily and may be missing); everything else, and TS when the compiler is missing, uses a small scanner
// that drops comments and string contents, tracks brace depth and reads declarations at depth 0.
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, extname, join, relative, resolve, sep } from 'node:path';

import { KNOWLEDGE_CODE_FILE_BYTES, KNOWLEDGE_SYMBOLS_MAX } from './constants/index.ts';

export type Lang = 'ts' | 'kotlin' | 'java' | 'python' | 'go';
export type CodeInfo = { lang: Lang; imports: string[]; symbols: string[]; pkg?: string; parser: 'ast' | 'scanner' };

const EXT: Record<string, Lang> = {
  '.ts': 'ts', '.tsx': 'ts', '.mts': 'ts', '.cts': 'ts', '.js': 'ts', '.jsx': 'ts', '.mjs': 'ts', '.cjs': 'ts',
  '.kt': 'kotlin', '.kts': 'kotlin', '.java': 'java', '.py': 'python', '.go': 'go',
};

export function langOf(file: string): Lang | undefined {
  return EXT[extname(file).toLowerCase()];
}

type Ts = typeof import('typescript');
let tsLoad: Promise<Ts | null> | undefined;
/** The TypeScript compiler, or null when it is not installed. Loaded once. */
export function loadTs(): Promise<Ts | null> {
  tsLoad ??= import('typescript').then((m) => ((m as any).default ?? m) as Ts, () => null);
  return tsLoad;
}

const uniq = (xs: string[]) => [...new Set(xs.filter(Boolean))];
const cap = (xs: string[]) => uniq(xs).slice(0, KNOWLEDGE_SYMBOLS_MAX);

/** Parses TS/JS source with the compiler API: import/export-from specifiers and top-level declaration names. */
export function parseTsAst(ts: Ts, file: string, text: string): CodeInfo {
  const sf = ts.createSourceFile(file, text, ts.ScriptTarget.Latest, false);
  const imports: string[] = [];
  const symbols: string[] = [];
  const name = (n: any) => (n?.name && ts.isIdentifier(n.name) ? n.name.text : '');
  for (const st of sf.statements) {
    if ((ts.isImportDeclaration(st) || ts.isExportDeclaration(st)) && st.moduleSpecifier && ts.isStringLiteral(st.moduleSpecifier)) imports.push(st.moduleSpecifier.text);
    else if (ts.isImportEqualsDeclaration(st) && ts.isExternalModuleReference(st.moduleReference) && ts.isStringLiteral(st.moduleReference.expression)) imports.push(st.moduleReference.expression.text);
    else if (ts.isFunctionDeclaration(st) || ts.isClassDeclaration(st) || ts.isInterfaceDeclaration(st) || ts.isTypeAliasDeclaration(st) || ts.isEnumDeclaration(st) || ts.isModuleDeclaration(st)) symbols.push(name(st));
    else if (ts.isVariableStatement(st)) {
      for (const d of st.declarationList.declarations) if (ts.isIdentifier(d.name)) symbols.push(d.name.text);
    } else if (ts.isExpressionStatement(st) && ts.isCallExpression(st.expression) && st.expression.expression.getText?.(sf) === 'require') {
      const a = st.expression.arguments[0];
      if (a && ts.isStringLiteral(a)) imports.push(a.text);
    }
  }
  return { lang: 'ts', imports: uniq(imports), symbols: cap(symbols), parser: 'ast' };
}

/**
 * Drops comments and the contents of string literals (keeping the quotes), so braces and keywords inside them
 * are not counted. Handles //, /* *\/, # (Python), '…', "…", `…` and triple-quoted strings.
 */
export function stripCode(text: string, lang: Lang | 'ts'): string {
  let out = '';
  let i = 0;
  const n = text.length;
  const hash = lang === 'python';
  while (i < n) {
    const c = text[i]!;
    const two = text.slice(i, i + 2);
    if (!hash && two === '//') { while (i < n && text[i] !== '\n') i++; continue; }
    if (!hash && two === '/*') { const e = text.indexOf('*/', i + 2); const end = e < 0 ? n : e + 2; out += text.slice(i, end).replace(/[^\n]/g, ''); i = end; continue; }
    if (hash && c === '#') { while (i < n && text[i] !== '\n') i++; continue; }
    const triple = text.slice(i, i + 3);
    if ((lang === 'python' || lang === 'kotlin') && (triple === '"""' || triple === "'''")) {
      const e = text.indexOf(triple, i + 3); const end = e < 0 ? n : e + 3;
      out += `${triple}${text.slice(i + 3, end - 3).replace(/[^\n]/g, '')}${triple}`; i = end; continue;
    }
    if (c === '"' || c === "'" || c === '`') {
      let j = i + 1;
      while (j < n && text[j] !== c) { if (text[j] === '\\') j++; if (c !== '`' && text[j] === '\n') break; j++; }
      out += `${c}${text.slice(i + 1, j).replace(/[^\n]/g, '')}${c}`;
      i = j + 1;
      continue;
    }
    out += c;
    i++;
  }
  return out;
}

/** The text of every string literal on one import-like line (before stripping). */
const quoted = (line: string) => [...line.matchAll(/["'`]([^"'`]+)["'`]/g)].map((m) => m[1]!);

/** Scanner for TS/JS (fallback), Kotlin, Java, Python and Go. */
export function scanCode(lang: Lang, text: string): CodeInfo {
  const raw = text.split('\n');
  const lines = stripCode(text, lang).split('\n');
  const imports: string[] = [];
  const symbols: string[] = [];
  let pkg: string | undefined;
  let depth = 0;
  let inGoImport = false;
  lines.forEach((l, idx) => {
    const top = depth === 0;
    const t = l.trim();
    const orig = raw[idx] ?? '';
    if (top) {
      switch (lang) {
        case 'ts': {
          if (/^(import|export)\b/.test(t) && /\bfrom\s*["'`]|^import\s*["'`]/.test(t)) imports.push(...quoted(orig).slice(-1));
          const req = /\brequire\(\s*["'`]/.test(t) ? quoted(orig) : [];
          if (/^(const|let|var)\b/.test(t) && req.length) imports.push(req[0]!);
          const m = /^(?:export\s+)?(?:default\s+)?(?:declare\s+)?(?:abstract\s+)?(?:async\s+)?(function\*?|class|interface|type|enum|const|let|var|namespace)\s+([A-Za-z_$][\w$]*)/.exec(t);
          if (m) symbols.push(m[2]!);
          break;
        }
        case 'kotlin':
        case 'java': {
          const p = /^package\s+([\w.]+)/.exec(t);
          if (p) pkg = p[1];
          const im = /^import\s+(?:static\s+)?(\w+(?:\.\w+)*)/.exec(t);
          if (im) imports.push(im[1]!);
          const m = lang === 'kotlin'
            ? /^(?:(?:public|private|internal|protected|open|abstract|sealed|data|enum|annotation|inline|value|suspend|tailrec|operator|infix|external|expect|actual|const|lateinit|override|inner|fun)\s+)*(class|interface|object|fun|val|var|typealias)\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?([A-Za-z_]\w*)/.exec(t)
            : /^(?:(?:public|private|protected|abstract|final|static|sealed|non-sealed|strictfp)\s+)*(class|interface|enum|record|@interface)\s+([A-Za-z_]\w*)/.exec(t);
          if (m) symbols.push(m[2]!);
          break;
        }
        case 'python': {
          if (/^\S/.test(l)) {
            const fr = /^from\s+([.\w]+)\s+import\b/.exec(t);
            if (fr) imports.push(fr[1]!);
            const im = /^import\s+([\w.]+(?:\s*,\s*[\w.]+)*)/.exec(t);
            if (im) imports.push(...im[1]!.split(',').map((x) => x.trim()));
            const m = /^(?:async\s+)?(def|class)\s+([A-Za-z_]\w*)/.exec(t);
            if (m) symbols.push(m[2]!);
            const v = /^([A-Z_][A-Z0-9_]*)\s*(?::[^=]+)?=/.exec(t);
            if (v) symbols.push(v[1]!);
          }
          break;
        }
        case 'go': {
          const p = /^package\s+(\w+)/.exec(t);
          if (p) pkg = p[1];
          if (inGoImport) {
            if (t.startsWith(')')) inGoImport = false;
            else imports.push(...quoted(orig));
          } else if (/^import\s*\(/.test(t)) inGoImport = true;
          else if (/^import\b/.test(t)) imports.push(...quoted(orig));
          const f = /^func\s+(?:\(\s*\w*\s*\*?\s*([A-Za-z_]\w*)(?:\[[^\]]*\])?\s*\)\s*)?([A-Za-z_]\w*)/.exec(t);
          if (f) symbols.push(f[1] ? `${f[1]}.${f[2]}` : f[2]!);
          const ty = /^type\s+([A-Za-z_]\w*)/.exec(t);
          if (ty) symbols.push(ty[1]!);
          break;
        }
      }
    }
    if (lang !== 'python') for (const ch of l) { if (ch === '{') depth++; else if (ch === '}') depth = Math.max(0, depth - 1); }
  });
  return { lang, imports: uniq(imports), symbols: cap(symbols), ...(pkg ? { pkg } : {}), parser: 'scanner' };
}

/** Parses a file from disk; undefined for unknown languages, missing, binary or very large files. */
export async function parseFile(file: string): Promise<CodeInfo | undefined> {
  const lang = langOf(file);
  if (!lang) return undefined;
  let text: string;
  try {
    const st = statSync(file);
    if (!st.isFile() || st.size > KNOWLEDGE_CODE_FILE_BYTES) return undefined;
    text = readFileSync(file, 'utf8');
  } catch { return undefined; }
  if (text.includes('\u0000')) return undefined;
  if (lang === 'ts') {
    const ts = await loadTs();
    if (ts) { try { return parseTsAst(ts, file, text); } catch { /* fall back to the scanner */ } }
  }
  return scanCode(lang, text);
}

const inside = (root: string, p: string) => { const r = relative(root, p); return !!r && !r.startsWith('..') && !r.startsWith(sep) && !/^[a-zA-Z]:/.test(r); };
const isFile = (p: string) => { try { return statSync(p).isFile(); } catch { return false; } };

/**
 * Resolves the imports of [file] to files inside the project [root]. Packages and anything outside the project
 * are left out. Kotlin/Java use the file's own package to find the source root; Go uses go.mod's module path.
 */
export function resolveImports(root: string, file: string, info: CodeInfo): string[] {
  const out: string[] = [];
  const dir = dirname(file);
  const add = (p: string | undefined) => { if (p && inside(root, p) && p !== file) out.push(p); };
  for (const spec of info.imports) {
    switch (info.lang) {
      case 'ts': {
        if (!spec.startsWith('.')) break;
        const base = resolve(dir, spec);
        const stem = base.replace(/\.(m|c)?jsx?$/, '');
        const cands = [base, ...['.ts', '.tsx', '.mts', '.cts', '.js', '.jsx', '.mjs', '.cjs'].map((e) => stem + e), ...['index.ts', 'index.tsx', 'index.js'].map((i) => join(base, i))];
        add(cands.find(isFile));
        break;
      }
      case 'python': {
        let base: string;
        if (spec.startsWith('.')) {
          const dots = /^\.+/.exec(spec)![0].length;
          let d = dir;
          for (let k = 1; k < dots; k++) d = dirname(d);
          base = join(d, ...spec.slice(dots).split('.').filter(Boolean));
        } else base = join(root, ...spec.split('.'));
        add([`${base}.py`, join(base, '__init__.py')].find(isFile));
        break;
      }
      case 'kotlin':
      case 'java': {
        const pkgPath = info.pkg ? info.pkg.split('.') : [];
        let srcRoot = dir;
        const parts = dir.split(sep);
        if (pkgPath.length && parts.slice(-pkgPath.length).join('.') === info.pkg) srcRoot = parts.slice(0, -pkgPath.length).join(sep) || sep;
        const segs = spec.split('.');
        // com.a.B (a class), com.a.B.inner, or com.a.fn (a top-level Kotlin function in some file of com.a)
        for (let k = segs.length; k > 0; k--) {
          const hit = ['.kt', '.java'].map((e) => join(srcRoot, ...segs.slice(0, k)) + e).find(isFile);
          if (hit) { add(hit); break; }
        }
        break;
      }
      case 'go': {
        const mod = goModule(root);
        if (!mod || !(spec === mod || spec.startsWith(`${mod}/`))) break;
        const d = join(root, spec.slice(mod.length));
        try {
          readdirSync(d).filter((f) => f.endsWith('.go') && !f.endsWith('_test.go')).slice(0, 5).forEach((f) => add(join(d, f)));
        } catch { /* not a folder */ }
        break;
      }
    }
  }
  return uniq(out);
}

function goModule(root: string): string | null {
  try {
    const f = join(root, 'go.mod');
    return existsSync(f) ? /^module\s+(\S+)/m.exec(readFileSync(f, 'utf8'))?.[1] ?? null : null;
  } catch { return null; }
}
