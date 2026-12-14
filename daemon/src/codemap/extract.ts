// What the code map keeps of one file: its symbols with lines, its imports (unresolved specifiers and the local names
// they bind), references from each symbol to imported or local names, HTTP routes it defines and HTTP calls it makes.
// Pure functions over text, no file access: resolution across files happens later (model.ts), so an incremental
// re-index only re-parses the files that changed. TS/JS use the TypeScript compiler API (loaded lazily, see
// knowledgecode.ts); Python and YAML use line scanners. Nothing here calls a model.
import { stripCode } from '../knowledgecode.ts';

type Ts = typeof import('typescript');

export type SymKind = 'class' | 'interface' | 'type' | 'enum' | 'function' | 'method' | 'const' | 'k8s' | 'compose' | 'playbook';
/** A symbol. [n] is its name within the file (`AuthService` or `AuthService.login`); [l]..[e] its lines (1-based). */
export type Sym = { n: string; k: SymKind; l: number; e: number; x?: 1; sig?: string; doc?: string };
/** An import: the specifier and the local names it binds as [local, imported] (`default`, `*` or a name). */
export type Imp = { s: string; b?: [string, string][] };
/** A re-export: `export {a as b} from s` → n [[a, b]]; `export * from s` → no n. s '' is this file (`export {a as b}`). */
export type Rexp = { s: string; n?: [string, string][] };
/** A reference from symbol [f] ('' = module level) to local name [b] (an import binding or a symbol of this file), maybe its member [m]. k: c(all) or u(se); d: found through constructor injection. */
export type Ref = { f: string; b: string; m?: string; k: 'c' | 'u'; l: number; d?: 1 };
/** An HTTP route. Nest: [p] is the full controller path and [h] the handler. Express: [p] is local to the router; [hb]/[hm] name the handler. */
export type Ep = { m: string; p: string; l: number; h?: string; hb?: string; hm?: string; x?: 1 };
/** `router.use('/p', other)`: the routes of the router [b] (an import binding) are under [p]. */
export type Mount = { p: string; b: string };
/** An outgoing HTTP call: method, normalised path (`/users/:p`), host hint (a host name or the expression the base URL came from), caller. */
export type HttpCall = { m: string; u: string; l: number; f?: string; h?: string };
/** A YAML object worth knowing (k8s object, compose service): what images it runs and which hosts its values name. */
export type YamlObj = { k: string; n: string; l: number; img?: string[]; hosts?: string[]; routes?: { p: string; svc: string }[] };

export type Extract = {
  sy?: Sym[]; im?: Imp[]; rx?: Rexp[]; rf?: Ref[]; ep?: Ep[]; mt?: Mount[]; hc?: HttpCall[]; ya?: YamlObj[];
  /** Nest `app.setGlobalPrefix('api')`. */
  gp?: string;
};

const SIG_MAX = 200;
const DOC_MAX = 160;
const REFS_MAX = 3_000;
const one = (s: string, max: number) => { const t = s.replace(/\s+/g, ' ').trim(); return t.length <= max ? t : `${t.slice(0, max - 1)}…`; };

const HTTP_VERBS = new Set(['get', 'post', 'put', 'patch', 'delete', 'head', 'options']);
const NEST_VERBS: Record<string, string> = { Get: 'GET', Post: 'POST', Put: 'PUT', Patch: 'PATCH', Delete: 'DELETE', All: 'ALL', Options: 'OPTIONS', Head: 'HEAD' };
/** Receivers that define routes (`router.get('/x', h)`, `app.post(...)`). */
const ROUTER_RE = /^(router|app|server|routes?|\w*Router|api(Router|Routes))$/i;
/** Receivers that make HTTP calls (`axios.get`, `this.httpService.post`, `api.get`, `client.put`). */
const CLIENT_RE = /axios|http|api|client|request|fetch|rest|got\b|ky\b|service/i;

/** `/a/` + `/b` → `/a/b`; empty parts dropped; always starts with `/`. */
export function joinPath(...parts: string[]): string {
  const segs = parts.flatMap((p) => p.split('/')).filter(Boolean);
  return `/${segs.join('/')}`;
}

/** A URL made of literal text and expressions → its path with `:p` for every expression, and a host hint. Null when it has no literal path segment. */
export function normaliseUrl(parts: ({ lit: string } | { expr: string })[]): { u: string; h?: string } | null {
  let h: string | undefined;
  let s = '';
  let seenSlash = false;
  for (const p of parts) {
    if ('lit' in p) {
      let t = p.lit;
      if (!s && !seenSlash) {
        const abs = /^[a-z][a-z0-9+.-]*:\/\/([^/:?#]*)(:\d+)?/i.exec(t);
        if (abs) { h = abs[1] || h; t = t.slice(abs[0].length); }
      }
      if (t.includes('/')) seenSlash = true;
      s += t;
    } else if (!s && !seenSlash) h = h ?? one(p.expr, 80); // the base URL
    else s += ':p';
  }
  s = s.replace(/[?#].*$/, '');
  const segs = s.split('/').filter(Boolean).map((x) => (x.includes(':p') || /^\{.*\}$/.test(x) || /^\$\{/.test(x) ? ':p' : x));
  if (!segs.some((x) => !x.startsWith(':'))) return null;
  return { u: `/${segs.join('/')}`, ...(h ? { h } : {}) };
}

// ---- TypeScript / JavaScript ----

/** Symbols, imports, references, routes and HTTP calls of a TS/JS file. Throws on input the compiler can't handle. */
export function extractTs(ts: Ts, file: string, text: string): Extract {
  const kind = /\.(tsx|jsx)$/i.test(file) ? ts.ScriptKind.TSX : /\.(m|c)?js$/i.test(file) ? ts.ScriptKind.JS : ts.ScriptKind.TS;
  const sf = ts.createSourceFile(file, text, ts.ScriptTarget.Latest, true, kind);
  const line = (pos: number) => sf.getLineAndCharacterOfPosition(pos).line + 1;
  const sy: Sym[] = [];
  const im: Imp[] = [];
  const rx: Rexp[] = [];
  const rf: Ref[] = [];
  const ep: Ep[] = [];
  const mt: Mount[] = [];
  const hc: HttpCall[] = [];
  let gp: string | undefined;
  const bindings = new Set<string>(); // local names bound by imports
  const own = new Set<string>(); // top-level names of this file
  const owner = new Map<import('typescript').Node, string>(); // declaration node → symbol name
  const di = new Map<string, Map<string, string>>(); // class → (this.prop → type name)
  const exportedNames = new Set<string>();

  const has = (n: import('typescript').Node, k: import('typescript').SyntaxKind) => !!(ts.canHaveModifiers(n) && ts.getModifiers(n)?.some((m) => m.kind === k));
  const decorators = (n: import('typescript').Node) => (ts.canHaveDecorators(n) ? ts.getDecorators(n) ?? [] : []);
  const isExported = (n: import('typescript').Node) => has(n, ts.SyntaxKind.ExportKeyword);
  /** Where [n] starts after its decorators and any comments between them and it. */
  const startOf = (n: import('typescript').Node): number => {
    const decs = decorators(n);
    if (!decs.length) return n.getStart(sf);
    const re = /(?:\s+|\/\*[\s\S]*?\*\/|\/\/[^\n]*)*/y;
    re.lastIndex = decs[decs.length - 1]!.end;
    re.exec(text);
    return re.lastIndex;
  };
  /** First line of the JSDoc comment right before [n] (or between its decorators and it). */
  const docOf = (n: import('typescript').Node): string | undefined => {
    const decs = decorators(n);
    const ranges = [...(ts.getLeadingCommentRanges(text, n.getFullStart()) ?? []), ...(decs.length ? ts.getLeadingCommentRanges(text, decs[decs.length - 1]!.end) ?? [] : [])];
    const r = [...ranges].reverse().find((c) => text.startsWith('/**', c.pos));
    if (!r) return undefined;
    const body = text.slice(r.pos + 3, r.end - 2).split('\n').map((x) => x.replace(/^\s*\*?\s?/, '').trim()).find((x) => x && !x.startsWith('@'));
    return body ? one(body, DOC_MAX) : undefined;
  };
  /** The declaration's text from after its decorators to the start of its body. */
  const sigOf = (n: import('typescript').Node, bodyStart?: number): string => {
    const end = bodyStart ?? n.end;
    return one(text.slice(startOf(n), end).replace(/\{\s*$/, ''), SIG_MAX);
  };
  const add = (node: import('typescript').Node, s: Sym, docNode: import('typescript').Node = node) => {
    const d = docOf(docNode);
    sy.push({ ...s, ...(d ? { doc: d } : {}) });
    owner.set(node, s.n);
  };
  const strOf = (e: import('typescript').Expression | undefined): string | undefined =>
    e && (ts.isStringLiteral(e) || ts.isNoSubstitutionTemplateLiteral(e)) ? e.text : undefined;

  const classMembers = (c: import('typescript').ClassLikeDeclaration, name: string, exported: boolean) => {
    // Nest controller prefix(es)
    let prefixes: string[] | undefined;
    for (const d of decorators(c)) {
      if (!ts.isCallExpression(d.expression) || !ts.isIdentifier(d.expression.expression) || d.expression.expression.text !== 'Controller') continue;
      const a = d.expression.arguments[0];
      const s = strOf(a);
      if (s !== undefined) prefixes = [s];
      else if (a && ts.isArrayLiteralExpression(a)) prefixes = a.elements.map((x) => strOf(x)).filter((x): x is string => x !== undefined);
      else if (a && ts.isObjectLiteralExpression(a)) {
        const p = a.properties.find((x) => ts.isPropertyAssignment(x) && x.name.getText(sf) === 'path') as import('typescript').PropertyAssignment | undefined;
        prefixes = p ? [strOf(p.initializer) ?? ''] : [''];
      } else prefixes = [''];
    }
    const props = new Map<string, string>();
    di.set(name, props);
    const typeName = (t: import('typescript').TypeNode | undefined) => (t && ts.isTypeReferenceNode(t) && ts.isIdentifier(t.typeName) ? t.typeName.text : undefined);
    for (const m of c.members) {
      if (ts.isConstructorDeclaration(m)) {
        for (const p of m.parameters) {
          const t = typeName(p.type);
          if (t && ts.isIdentifier(p.name)) props.set(p.name.text, t);
        }
        continue;
      }
      if (ts.isPropertyDeclaration(m) && m.name && ts.isIdentifier(m.name)) {
        const t = typeName(m.type);
        if (t) props.set(m.name.text, t);
      }
      const mn = m.name && (ts.isIdentifier(m.name) || ts.isStringLiteral(m.name) || ts.isPrivateIdentifier(m.name)) ? m.name.text : undefined;
      if (!mn) continue;
      const fnInit = ts.isPropertyDeclaration(m) && m.initializer && (ts.isArrowFunction(m.initializer) || ts.isFunctionExpression(m.initializer));
      if (!(ts.isMethodDeclaration(m) || ts.isGetAccessor(m) || ts.isSetAccessor(m) || fnInit)) continue;
      const priv = has(m, ts.SyntaxKind.PrivateKeyword) || mn.startsWith('#');
      const body = (ts.isMethodDeclaration(m) || ts.isGetAccessor(m) || ts.isSetAccessor(m)) ? m.body : undefined;
      const q = `${name}.${mn}`;
      if (sy.some((s) => s.n === q)) continue; // overloads: the first one
      add(m, { n: q, k: 'method', l: line(startOf(m)), e: line(m.end), ...(exported && !priv ? { x: 1 as const } : {}), sig: sigOf(m, body?.getStart(sf)) });
      if (prefixes) {
        for (const d of decorators(m)) {
          if (!ts.isCallExpression(d.expression) || !ts.isIdentifier(d.expression.expression)) continue;
          const dn = d.expression.expression.text;
          const verb = NEST_VERBS[dn];
          const arg = d.expression.arguments[0];
          if (verb) {
            const sub = arg ? (strOf(arg) ?? (ts.isArrayLiteralExpression(arg) ? strOf(arg.elements[0] as any) : undefined) ?? '') : '';
            for (const pre of prefixes) ep.push({ m: verb, p: joinPath(pre, sub), l: line(startOf(m)), h: q, x: 1 });
          } else if ((dn === 'MessagePattern' || dn === 'EventPattern') && arg) {
            const pat = strOf(arg) ?? (ts.isObjectLiteralExpression(arg) ? one(arg.getText(sf), 80) : undefined);
            if (pat) ep.push({ m: dn === 'MessagePattern' ? 'MSG' : 'EVENT', p: pat, l: line(startOf(m)), h: q, x: 1 });
          }
        }
      }
    }
  };

  /** Object-literal "controllers" (`export const UsersController = { list: async () => … }`): their function members. */
  const objectMembers = (o: import('typescript').ObjectLiteralExpression, name: string, exported: boolean) => {
    for (const p of o.properties) {
      const pn = p.name && (ts.isIdentifier(p.name) || ts.isStringLiteral(p.name)) ? p.name.text : undefined;
      if (!pn) continue;
      const fn = ts.isMethodDeclaration(p) ? p : ts.isPropertyAssignment(p) && (ts.isArrowFunction(p.initializer) || ts.isFunctionExpression(p.initializer)) ? p.initializer : undefined;
      if (!fn) continue;
      const f = fn as import('typescript').SignatureDeclarationBase;
      const ret = f.type ? `: ${f.type.getText(sf)}` : '';
      const async = has(fn, ts.SyntaxKind.AsyncKeyword) ? 'async ' : '';
      add(p, { n: `${name}.${pn}`, k: 'method', l: line(p.getStart(sf)), e: line(p.end), ...(exported ? { x: 1 as const } : {}), sig: one(`${async}${pn}(${f.parameters.map((x) => x.getText(sf)).join(', ')})${ret}`, SIG_MAX) });
    }
  };

  // ---- top level: imports, exports, declarations ----
  for (const st of sf.statements) {
    if (ts.isImportDeclaration(st) && ts.isStringLiteral(st.moduleSpecifier)) {
      const b: [string, string][] = [];
      const c = st.importClause;
      if (c?.name) b.push([c.name.text, 'default']);
      if (c?.namedBindings) {
        if (ts.isNamespaceImport(c.namedBindings)) b.push([c.namedBindings.name.text, '*']);
        else for (const e of c.namedBindings.elements) b.push([e.name.text, (e.propertyName ?? e.name).text]);
      }
      b.forEach(([l]) => bindings.add(l));
      im.push({ s: st.moduleSpecifier.text, ...(b.length ? { b } : {}) });
    } else if (ts.isImportEqualsDeclaration(st) && ts.isExternalModuleReference(st.moduleReference) && ts.isStringLiteral(st.moduleReference.expression)) {
      bindings.add(st.name.text);
      im.push({ s: st.moduleReference.expression.text, b: [[st.name.text, '*']] });
    } else if (ts.isExportDeclaration(st)) {
      const spec = st.moduleSpecifier && ts.isStringLiteral(st.moduleSpecifier) ? st.moduleSpecifier.text : '';
      if (spec) im.push({ s: spec });
      if (!st.exportClause) { if (spec) rx.push({ s: spec }); continue; }
      if (ts.isNamespaceExport(st.exportClause)) { rx.push({ s: spec, n: [['*', st.exportClause.name.text]] }); continue; }
      const n: [string, string][] = st.exportClause.elements.map((e) => [(e.propertyName ?? e.name).text, e.name.text]);
      if (!spec) for (const [a, b] of n) { exportedNames.add(a); if (a === b) continue; rx.push({ s: '', n: [[a, b]] }); }
      else rx.push({ s: spec, n });
    } else if (ts.isExportAssignment(st)) {
      if (ts.isIdentifier(st.expression)) { exportedNames.add(st.expression.text); rx.push({ s: '', n: [[st.expression.text, 'default']] }); }
    } else if (ts.isClassDeclaration(st) || ts.isFunctionDeclaration(st)) {
      const def = has(st, ts.SyntaxKind.DefaultKeyword);
      const name = st.name?.text ?? (def ? 'default' : '');
      if (!name) continue;
      const exp = isExported(st);
      own.add(name);
      if (def && name !== 'default') rx.push({ s: '', n: [[name, 'default']] });
      if (ts.isFunctionDeclaration(st)) {
        if (sy.some((s) => s.n === name)) continue; // overloads
        add(st, { n: name, k: 'function', l: line(startOf(st)), e: line(st.end), ...(exp ? { x: 1 as const } : {}), sig: sigOf(st, st.body?.getStart(sf)) });
      } else {
        const brace = text.indexOf('{', st.name?.end ?? st.getStart(sf));
        add(st, { n: name, k: 'class', l: line(startOf(st)), e: line(st.end), ...(exp ? { x: 1 as const } : {}), sig: sigOf(st, brace > 0 ? brace : undefined) });
        classMembers(st, name, exp);
      }
    } else if (ts.isInterfaceDeclaration(st) || ts.isTypeAliasDeclaration(st) || ts.isEnumDeclaration(st)) {
      const name = st.name.text;
      own.add(name);
      const k: SymKind = ts.isInterfaceDeclaration(st) ? 'interface' : ts.isEnumDeclaration(st) ? 'enum' : 'type';
      const full = st.getText(sf);
      const brace = k === 'type' ? -1 : text.indexOf('{', st.name.end);
      add(st, { n: name, k, l: line(st.getStart(sf)), e: line(st.end), ...(isExported(st) ? { x: 1 as const } : {}), sig: k !== 'type' && full.length > SIG_MAX ? sigOf(st, brace > 0 ? brace : undefined) : sigOf(st) });
    } else if (ts.isVariableStatement(st)) {
      const exp = isExported(st);
      for (const d of st.declarationList.declarations) {
        if (!ts.isIdentifier(d.name)) continue;
        const name = d.name.text;
        const init = d.initializer;
        const req = init && ts.isCallExpression(init) && ts.isIdentifier(init.expression) && init.expression.text === 'require' ? strOf(init.arguments[0]) : undefined;
        if (req !== undefined) { bindings.add(name); im.push({ s: req, b: [[name, '*']] }); continue; }
        own.add(name);
        const fn = init && (ts.isArrowFunction(init) || ts.isFunctionExpression(init));
        const cls = init && ts.isClassExpression(init);
        if (!exp && !fn && !cls) { owner.set(d, name); continue; } // refs inside still count, not listed as a symbol
        const kw = st.declarationList.flags & ts.NodeFlags.Const ? 'const' : 'let';
        const sig = fn
          ? one(`${kw} ${name} = ${text.slice((init as any).getStart(sf), ((init as any).body && ts.isBlock((init as any).body)) ? (init as any).body.getStart(sf) : (init as any).equalsGreaterThanToken?.end ?? init!.end)}`, SIG_MAX)
          : one(`${kw} ${text.slice(d.getStart(sf), d.end)}`, SIG_MAX);
        add(d, { n: name, k: fn ? 'function' : cls ? 'class' : 'const', l: line(st.getStart(sf)), e: line(st.end), ...(exp ? { x: 1 as const } : {}), sig }, st);
        if (init && ts.isObjectLiteralExpression(init)) objectMembers(init, name, exp);
        if (cls) classMembers(init as import('typescript').ClassExpression, name, exp);
      }
    }
  }
  for (const s of sy) if (!s.x && exportedNames.has(s.n)) s.x = 1;

  // ---- references, routes and calls ----
  const seen = new Set<string>();
  const ref = (r: Ref) => {
    if (rf.length >= REFS_MAX) return;
    const key = `${r.f}|${r.b}|${r.m ?? ''}|${r.k}`;
    if (seen.has(key)) return;
    seen.add(key);
    rf.push(r);
  };
  const known = (name: string) => bindings.has(name) || own.has(name);
  const callKind = (n: import('typescript').Node) => {
    const p = n.parent;
    return p && (ts.isCallExpression(p) || ts.isNewExpression(p) || ts.isDecorator(p)) && (p as any).expression === n ? 'c' : 'u';
  };
  /** URL parts of an expression (string, template, `a + b`, `urlJoin(a, b)`). */
  // Top-level string constants (`const BASE = "/api/v1/x"`, `const API = { users: "/users" }`): URLs are often built from them.
  const consts = new Map<string, import('typescript').Expression>();
  for (const st of sf.statements) {
    if (!ts.isVariableStatement(st) || !(st.declarationList.flags & ts.NodeFlags.Const)) continue;
    for (const d of st.declarationList.declarations) {
      if (!ts.isIdentifier(d.name) || !d.initializer) continue;
      let init = d.initializer;
      while (ts.isAsExpression(init) || ts.isParenthesizedExpression(init) || ts.isSatisfiesExpression(init)) init = init.expression;
      if (ts.isObjectLiteralExpression(init)) {
        for (const p of init.properties) if (ts.isPropertyAssignment(p) && (ts.isIdentifier(p.name) || ts.isStringLiteral(p.name))) consts.set(`${d.name.text}.${p.name.text}`, p.initializer);
      } else consts.set(d.name.text, init);
    }
  }
  const urlParts = (e: import('typescript').Expression, depth = 0): ({ lit: string } | { expr: string })[] => {
    if (ts.isStringLiteral(e) || ts.isNoSubstitutionTemplateLiteral(e)) return [{ lit: e.text }];
    const known = (ts.isIdentifier(e) || ts.isPropertyAccessExpression(e)) && depth < 4 ? consts.get(e.getText(sf)) : undefined;
    if (known) {
      const parts = urlParts(known, depth + 1);
      if (parts.some((p) => 'lit' in p)) return parts;
    }
    if (ts.isTemplateExpression(e)) {
      const out: ({ lit: string } | { expr: string })[] = [{ lit: e.head.text }];
      for (const s of e.templateSpans) out.push(...urlParts(s.expression, depth + 1), { lit: s.literal.text });
      return out;
    }
    if (ts.isBinaryExpression(e) && e.operatorToken.kind === ts.SyntaxKind.PlusToken) return [...urlParts(e.left, depth + 1), ...urlParts(e.right, depth + 1)];
    if (ts.isParenthesizedExpression(e)) return urlParts(e.expression, depth + 1);
    if (ts.isCallExpression(e) && /join$/i.test(e.expression.getText(sf)) && e.arguments.length) {
      const out: ({ lit: string } | { expr: string })[] = [];
      e.arguments.forEach((a, i) => { if (i) out.push({ lit: '/' }); out.push(...urlParts(a, depth + 1)); });
      return out;
    }
    return [{ expr: e.getText(sf) }];
  };
  const optMethod = (o: import('typescript').Expression | undefined): string | undefined => {
    if (!o || !ts.isObjectLiteralExpression(o)) return undefined;
    const p = o.properties.find((x) => ts.isPropertyAssignment(x) && x.name.getText(sf) === 'method') as import('typescript').PropertyAssignment | undefined;
    return p ? strOf(p.initializer)?.toUpperCase() : undefined;
  };
  const optUrl = (o: import('typescript').Expression | undefined): import('typescript').Expression | undefined => {
    if (!o || !ts.isObjectLiteralExpression(o)) return undefined;
    const p = o.properties.find((x) => ts.isPropertyAssignment(x) && x.name.getText(sf) === 'url') as import('typescript').PropertyAssignment | undefined;
    return p?.initializer;
  };
  const call = (c: import('typescript').CallExpression, f: string) => {
    const x = c.expression;
    const args = c.arguments;
    const at = line(c.getStart(sf));
    const http = (m: string, e: import('typescript').Expression | undefined) => {
      if (!e) return;
      const u = normaliseUrl(urlParts(e));
      if (u) hc.push({ m, ...u, l: at, ...(f ? { f } : {}) });
    };
    if (ts.isIdentifier(x)) {
      if (x.text === 'fetch' || x.text === '$fetch') http(optMethod(args[1]) ?? 'GET', args[0]);
      else if (x.text === 'axios' && args[0]) ts.isObjectLiteralExpression(args[0]) ? http(optMethod(args[0]) ?? 'GET', optUrl(args[0])) : http(optMethod(args[1]) ?? 'GET', args[0]);
      return;
    }
    if (!ts.isPropertyAccessExpression(x)) return;
    const name = x.name.text;
    const recv = x.expression;
    const recvText = recv.getText(sf);
    if (name === 'setGlobalPrefix') { const s = strOf(args[0]); if (s !== undefined) gp = s; return; }
    if (ts.isIdentifier(recv) && ROUTER_RE.test(recv.text)) {
      if (name === 'use') {
        const p = strOf(args[0]) ?? (args[0] && ts.isTemplateExpression(args[0]) ? normaliseUrl(urlParts(args[0]))?.u : undefined);
        for (const a of args) if (ts.isIdentifier(a) && known(a.text)) mt.push({ p: p ?? '', b: a.text });
        return;
      }
      if ((HTTP_VERBS.has(name) || name === 'all') && args.length >= 2) {
        const a0 = args[0]!;
        const p = strOf(a0) ?? (ts.isTemplateExpression(a0) ? normaliseUrl(urlParts(a0))?.u : undefined);
        if (p === undefined || !(p === '' || p.startsWith('/') || p === '*')) return;
        const h = args[args.length - 1]!;
        const hp = ts.isPropertyAccessExpression(h) && ts.isIdentifier(h.expression) ? { hb: h.expression.text, hm: h.name.text } : ts.isIdentifier(h) ? { hb: h.text } : {};
        ep.push({ m: name === 'all' ? 'ALL' : name.toUpperCase(), p: joinPath(p), l: at, ...hp });
        return;
      }
    }
    if (CLIENT_RE.test(recvText) && !ROUTER_RE.test(recvText)) {
      if (HTTP_VERBS.has(name)) http(name.toUpperCase(), args[0]);
      else if (name === 'request' && args[0]) http(optMethod(args[0]) ?? '*', optUrl(args[0]));
    }
  };

  const visit = (n: import('typescript').Node, f: string, cls: string | undefined) => {
    const o = owner.get(n);
    if (o !== undefined) { f = o; if (ts.isClassLike(n) || ts.isVariableDeclaration(n)) cls = di.has(o) ? o : cls; }
    if (ts.isClassDeclaration(n) && n.name) cls = n.name.text;
    if (ts.isCallExpression(n)) call(n, f);
    if (ts.isPropertyAccessExpression(n)) {
      const e = n.expression;
      // X.member where X is an import or a symbol of this file
      if (ts.isIdentifier(e) && known(e.text) && e.text !== f) ref({ f, b: e.text, m: n.name.text, k: callKind(n), l: line(n.getStart(sf)) });
      // this.member(...) on the own class, this.injected.member(...) through constructor injection
      else if (e.kind === ts.SyntaxKind.ThisKeyword && cls && n.parent && ts.isCallExpression(n.parent) && n.parent.expression === n) ref({ f, b: cls, m: n.name.text, k: 'c', l: line(n.getStart(sf)) });
      else if (ts.isPropertyAccessExpression(e) && e.expression.kind === ts.SyntaxKind.ThisKeyword && cls) {
        const t = di.get(cls)?.get(e.name.text);
        if (t && known(t)) ref({ f, b: t, m: n.name.text, k: callKind(n), l: line(n.getStart(sf)), d: 1 });
      }
    } else if (ts.isIdentifier(n) && known(n.text) && n.text !== f && !f.startsWith(`${n.text}.`)) {
      const p = n.parent;
      const decl = p && ((ts.isPropertyAccessExpression(p) && (p.name === n || ts.isIdentifier(p.expression))) || ts.isImportSpecifier(p) || ts.isImportClause(p) || ts.isNamespaceImport(p)
        || ts.isExportSpecifier(p) || ((ts.isPropertyAssignment(p) || ts.isMethodDeclaration(p) || ts.isPropertyDeclaration(p) || ts.isPropertySignature(p)) && p.name === n)
        || ((ts.isClassDeclaration(p) || ts.isFunctionDeclaration(p) || ts.isVariableDeclaration(p) || ts.isInterfaceDeclaration(p) || ts.isTypeAliasDeclaration(p) || ts.isEnumDeclaration(p) || ts.isParameter(p) || ts.isImportEqualsDeclaration(p)) && (p as any).name === n));
      if (!decl) ref({ f, b: n.text, k: callKind(n), l: line(n.getStart(sf)) });
    }
    ts.forEachChild(n, (c) => visit(c, f, cls));
  };
  for (const st of sf.statements) if (!ts.isImportDeclaration(st)) visit(st, '', undefined);

  const out: Extract = {};
  if (sy.length) out.sy = sy;
  if (im.length) out.im = im;
  if (rx.length) out.rx = rx;
  if (rf.length) out.rf = rf;
  if (ep.length) out.ep = ep;
  if (mt.length) out.mt = mt;
  if (hc.length) out.hc = hc;
  if (gp !== undefined) out.gp = gp;
  return out;
}

// ---- Python ----

const PY_ROUTE = /^@(\w+)\.(get|post|put|patch|delete|route|api_route)\(\s*[rf]?["']([^"']*)["'](.*)$/;
const PY_CALL = /\b(requests|httpx|session|client|self\.\w*client\w*)\.(get|post|put|patch|delete)\(\s*f?["']([^"']+)["']/g;

/** Top-level functions, classes and their methods (with lines and docstrings), imports, Flask/FastAPI routes and requests/httpx calls. */
export function extractPython(text: string): Extract {
  const raw = text.split('\n');
  const code = stripCode(text, 'python').split('\n');
  const sy: Sym[] = [];
  const im: Imp[] = [];
  const ep: Ep[] = [];
  const hc: HttpCall[] = [];
  const indent = (s: string) => /^\s*/.exec(s)![0].replace(/\t/g, '    ').length;
  let cls: { name: string; ind: number } | undefined;
  const open: { s: Sym; ind: number }[] = [];
  let last = 0; // the last line (1-based) with code
  const close = (ind: number) => {
    while (open.length && open[open.length - 1]!.ind >= ind) open.pop()!.s.e = last;
  };
  for (let i = 0; i < raw.length; i++) {
    const c = code[i] ?? '';
    const t = c.trim();
    if (!t) continue;
    const ind = indent(c);
    close(ind);
    last = i + 1;
    if (cls && ind <= cls.ind) cls = undefined;
    const r = raw[i]!;
    const m = /^(async\s+)?def\s+([A-Za-z_]\w*)|^class\s+([A-Za-z_]\w*)/.exec(t);
    if (m) {
      const name = m[3] ?? m[2]!;
      const isCls = !!m[3];
      const q = !isCls && cls && ind > cls.ind ? `${cls.name}.${name}` : name;
      if (!isCls && ind > 0 && !(cls && ind > cls.ind)) continue; // nested function
      const doc = /^\s*[rRuUbB]?("""|''')\s*(.*?)\s*(\1)?\s*$/.exec(raw[i + 1] ?? '')?.[2];
      const s: Sym = { n: q, k: isCls ? 'class' : q.includes('.') ? 'method' : 'function', l: i + 1, e: i + 1, ...(name.startsWith('_') ? {} : { x: 1 as const }), sig: one(r.trim().replace(/:\s*$/, ''), SIG_MAX), ...(doc ? { doc: one(doc, DOC_MAX) } : {}) };
      sy.push(s);
      open.push({ s, ind });
      if (isCls && ind === 0) cls = { name, ind };
      // decorators right above: routes
      for (let k = i - 1; k >= 0 && raw[k]!.trim().startsWith('@'); k--) {
        const d = PY_ROUTE.exec(raw[k]!.trim());
        if (!d) continue;
        const verb = d[2] === 'route' || d[2] === 'api_route' ? (/methods\s*=\s*\[\s*["'](\w+)/.exec(d[4]!)?.[1]?.toUpperCase() ?? 'GET') : d[2]!.toUpperCase();
        ep.push({ m: verb, p: joinPath(d[3]!.replace(/<(?:\w+:)?(\w+)>/g, ':$1').replace(/\{(\w+)\}/g, ':$1')), l: k + 1, h: q, x: 1 });
      }
      continue;
    }
    if (ind === 0) {
      const fr = /^from\s+([.\w]+)\s+import\s+\(?\s*(.*)$/.exec(t);
      if (fr) {
        let names = fr[2]!;
        for (let k = i + 1; names.includes('(') || (r.includes('(') && !names.includes(')') && k < raw.length && k < i + 40); k++) { if (names.includes(')')) break; names += ` ${raw[k]!.trim()}`; }
        const b = names.replace(/[()]/g, '').split(',').map((x) => x.trim()).filter((x) => x && x !== '\\').map((x) => { const [a, as] = x.split(/\s+as\s+/); return [(as ?? a)!.trim(), a!.trim()] as [string, string]; }).filter(([a]) => /^\w+$/.test(a));
        im.push({ s: fr[1]!, ...(b.length ? { b } : {}) });
        continue;
      }
      const ip = /^import\s+(.+)$/.exec(t);
      if (ip) for (const part of ip[1]!.split(',')) { const [a, as] = part.trim().split(/\s+as\s+/); if (a && /^[\w.]+$/.test(a)) im.push({ s: a, b: [[(as ?? a.split('.')[0])!, '*']] }); }
    }
    for (const h of r.matchAll(PY_CALL)) {
      const u = normaliseUrl(h[3]!.split(/(\{[^}]*\})/).map((p) => (p.startsWith('{') ? { expr: p.slice(1, -1) } : { lit: p })));
      if (u) hc.push({ m: h[2]!.toUpperCase(), ...u, l: i + 1, ...(open.length ? { f: open[open.length - 1]!.s.n } : {}) });
    }
  }
  close(0);
  const out: Extract = {};
  if (sy.length) out.sy = sy;
  if (im.length) out.im = im;
  if (ep.length) out.ep = ep;
  if (hc.length) out.hc = hc;
  return out;
}

// ---- YAML ----

const HOST_RE = /\bhttps?:\/\/([a-z0-9][a-z0-9-]*)(?=[.:/"'\s]|$)/gi;
const SVC_DNS_RE = /\b([a-z0-9][a-z0-9-]*)\.[a-z0-9-]+\.svc\b/gi;

/** Kubernetes objects (kind/name, images, hosts named in values, ingress routes), compose services and ansible plays. */
export function extractYaml(file: string, text: string): Extract {
  const sy: Sym[] = [];
  const ya: YamlObj[] = [];
  const lines = text.split('\n');
  // documents split on `---`
  const docs: { from: number; to: number }[] = [];
  let from = 0;
  lines.forEach((l, i) => { if (/^---\s*$/.test(l)) { if (i > from) docs.push({ from, to: i }); from = i + 1; } });
  docs.push({ from, to: lines.length });
  const compose = /(^|\/)(docker-)?compose[^/]*\.ya?ml$/i.test(file);
  for (const d of docs) {
    const body = lines.slice(d.from, d.to);
    const txt = body.join('\n');
    const kindAt = body.findIndex((l) => /^kind:\s*\S/.test(l));
    if (kindAt >= 0) {
      const kind = /^kind:\s*["']?([\w.-]+)/.exec(body[kindAt]!)![1]!;
      const meta = body.findIndex((l) => /^metadata:\s*$/.test(l));
      let name = '';
      if (meta >= 0) for (let i = meta + 1; i < body.length && /^\s/.test(body[i]!); i++) { const m = /^\s{1,4}name:\s*["']?([^"'\s#]+)/.exec(body[i]!); if (m) { name = m[1]!; break; } }
      if (!name) continue;
      const img = [...new Set([...txt.matchAll(/^\s*-?\s*image:\s*["']?([^"'\s#]+)/gm)].map((m) => m[1]!))];
      const hosts = [...new Set([...txt.matchAll(HOST_RE), ...txt.matchAll(SVC_DNS_RE)].map((m) => m[1]!.toLowerCase()))].filter((h) => h !== 'localhost' && h !== name);
      const routes: { p: string; svc: string }[] = [];
      if (kind === 'Ingress') {
        for (const m of txt.matchAll(/path:\s*["']?([^"'\s#]+)[\s\S]*?(?:serviceName:\s*["']?([\w.-]+)|service:\s*\n\s*name:\s*["']?([\w.-]+))/g)) routes.push({ p: m[1]!, svc: (m[2] ?? m[3])! });
      }
      const l = d.from + kindAt + 1;
      sy.push({ n: `${kind}/${name}`, k: 'k8s', l, e: d.to, x: 1, sig: one(`${kind} ${name}${img.length ? ` (image ${img.join(', ')})` : ''}`, SIG_MAX) });
      ya.push({ k: kind, n: name, l, ...(img.length ? { img } : {}), ...(hosts.length ? { hosts } : {}), ...(routes.length ? { routes } : {}) });
      continue;
    }
    if (compose) {
      const at = body.findIndex((l) => /^services:\s*$/.test(l));
      if (at < 0) continue;
      for (let i = at + 1; i < body.length && (!/^\S/.test(body[i]!) || !body[i]!.trim()); i++) {
        const m = /^ {2}([\w.-]+):\s*$/.exec(body[i]!);
        if (!m) continue;
        let j = i + 1;
        while (j < body.length && (/^ {4}/.test(body[j]!) || !body[j]!.trim())) j++;
        const chunk = body.slice(i, j).join('\n');
        const img = [...chunk.matchAll(/image:\s*["']?([^"'\s#]+)/g)].map((x) => x[1]!);
        const hosts = [...new Set([...chunk.matchAll(HOST_RE)].map((x) => x[1]!.toLowerCase()))].filter((h) => h !== 'localhost' && h !== m[1]);
        sy.push({ n: `service/${m[1]}`, k: 'compose', l: d.from + i + 1, e: d.from + j, x: 1, sig: one(`compose service ${m[1]}${img.length ? ` (image ${img.join(', ')})` : ''}`, SIG_MAX) });
        ya.push({ k: 'compose', n: m[1]!, l: d.from + i + 1, ...(img.length ? { img } : {}), ...(hosts.length ? { hosts } : {}) });
      }
      continue;
    }
    // ansible playbook: a top-level list whose items have `hosts:`
    if (/^- /m.test(txt) && /^\s{2}hosts:/m.test(txt)) {
      body.forEach((l, i) => {
        const m = /^- name:\s*["']?(.+?)["']?\s*$/.exec(l);
        if (m) sy.push({ n: m[1]!, k: 'playbook', l: d.from + i + 1, e: d.from + i + 1, x: 1, sig: one(`play "${m[1]}"`, SIG_MAX) });
      });
    }
  }
  const out: Extract = {};
  if (sy.length) out.sy = sy;
  if (ya.length) out.ya = ya;
  return out;
}
