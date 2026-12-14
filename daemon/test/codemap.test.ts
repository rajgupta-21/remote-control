import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readdirSync, realpathSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import { createServer, type Server } from 'node:http';
import { dirname, join } from 'node:path';
import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { StreamableHTTPClientTransport } from '@modelcontextprotocol/sdk/client/streamableHttp.js';

import { CodeMap, childRepos } from '../src/codemap/index.ts';
import { extractPython, extractTs, extractYaml, normaliseUrl } from '../src/codemap/extract.ts';
import { readmeLine, skipPath } from '../src/codemap/repo.ts';
import { abbreviations, sharedPrefix } from '../src/codemap/model.ts';
import { find, nameScore, words } from '../src/codemap/tools.ts';
import { loadTs } from '../src/knowledgecode.ts';
import { Knowledge } from '../src/knowledge.ts';
import { NotesMcp } from '../src/notesmcp.ts';
import { tempDir } from './helpers.ts';

const servers: Server[] = [];
const clients: Client[] = [];
after(async () => {
  for (const c of clients) await c.close().catch(() => {});
  for (const s of servers) { s.closeAllConnections(); s.close(); }
});

const put = (root: string, rel: string, body: string) => { mkdirSync(dirname(join(root, rel)), { recursive: true }); writeFileSync(join(root, rel), body); };
const git = (cwd: string, ...args: string[]) => execFileSync('git', ['-c', 'user.email=t@t', '-c', 'user.name=t', '-c', 'commit.gpgsign=false', ...args], { cwd, stdio: 'ignore' });
function repo(root: string, files: Record<string, string>): string {
  mkdirSync(root, { recursive: true });
  for (const [rel, body] of Object.entries(files)) put(root, rel, body);
  git(root, 'init', '-q', '-b', 'main');
  git(root, 'add', '-A');
  git(root, 'commit', '-q', '-m', 'init');
  return root;
}

/** A workspace of five repos: a Nest API, a web client calling it, a shared package, k8s manifests and (one level deeper) a Python job. */
function workspace() {
  const home = realpathSync(tempDir('rc-cm-home-'));
  const ws = join(home, 'shop');
  const api = repo(join(ws, 'api'), {
    'package.json': JSON.stringify({ name: '@acme/api', dependencies: { '@acme/shared': '*', '@nestjs/core': '10' } }),
    'README.md': '# API\n\n[![ci](x)](y)\n\nThe orders API for the shop.\n',
    'tsconfig.json': '{\n  // paths\n  "compilerOptions": { "baseUrl": ".", "paths": { "@app/*": ["src/*"] }, },\n}\n',
    '.gitignore': 'node_modules\n',
    'src/main.ts': "import { NestFactory } from '@nestjs/core';\nasync function bootstrap() { const app = await NestFactory.create({}); app.setGlobalPrefix('api'); }\nbootstrap();\n",
    'src/orders.controller.ts': [
      "import { Controller, Get } from '@nestjs/common';",
      "import { OrdersService } from './orders.service';",
      '/** HTTP API for orders. */',
      "@Controller('orders')",
      'export class OrdersController {',
      '  constructor(private readonly orders: OrdersService) {}',
      "  @Get(':id')",
      '  find(id: string) { return this.orders.findOne(id); }',
      '}',
    ].join('\n'),
    'src/orders.service.ts': [
      "import { total } from '@app/util';",
      "import { formatPrice } from '@acme/shared';",
      'export class OrdersService {',
      '  /** Loads one order by id. */',
      '  findOne(id: string): string { return formatPrice(total([1, 2])) + id; }',
      '}',
    ].join('\n'),
    'src/util.ts': 'export function total(xs: number[]): number { return xs.reduce((a, b) => a + b, 0); }\n',
    'dist/main.js': 'module.exports = {};\n',
  });
  put(api, 'node_modules/left-pad/index.js', 'module.exports = function leftPad() {};\n');
  const web = repo(join(ws, 'web'), {
    'package.json': JSON.stringify({ name: 'web', dependencies: { axios: '1', '@acme/shared': '*', express: '5' } }),
    'src/client.ts': [
      "import axios from 'axios';",
      "import { formatPrice } from '@acme/shared';",
      'export async function loadOrder(id: string) {',
      '  const r = await axios.get(`${process.env.API_URL}/api/orders/${id}`);',
      '  return formatPrice(r.data.total);',
      '}',
    ].join('\n'),
    'src/routes/index.ts': "import { Router } from 'express';\nimport v1 from './v1';\nconst router = Router();\nrouter.use('/web/v1', v1);\nexport default router;\n",
    'src/routes/v1.ts': "import { Router } from 'express';\nimport { Pages } from '../pages';\nconst router = Router();\nrouter.get('/pages/:slug', Pages.show);\nexport default router;\n",
    'src/pages.ts': 'export const Pages = {\n  show: async (req: any, res: any) => res.send(req.params.slug),\n};\n',
  });
  const shared = repo(join(ws, 'shared'), {
    'package.json': JSON.stringify({ name: '@acme/shared', main: 'dist/index.js' }),
    'src/index.ts': "export * from './price';\n",
    'src/price.ts': '/** Formats a price in euros. */\nexport function formatPrice(n: number): string { return `€${n}`; }\n',
  });
  const deploy = repo(join(ws, 'deploy'), {
    'k8s/web.yaml': [
      'apiVersion: apps/v1', 'kind: Deployment', 'metadata:', '  name: web', 'spec:', '  template:', '    spec:', '      containers:',
      '        - name: web', '          image: acme/web:1.0', '          env:', '            - name: API_URL', '              value: http://api:3000',
      '---', 'apiVersion: v1', 'kind: Service', 'metadata:', '  name: api', 'spec: {}',
      '---', 'apiVersion: apps/v1', 'kind: Deployment', 'metadata:', '  name: api', 'spec:', '  template:', '    spec:', '      containers:', '        - image: acme/api:2.0',
    ].join('\n'),
  });
  const jobs = repo(join(ws, 'tools', 'jobs'), {
    'app.py': [
      'import requests', 'from flask import Flask', 'app = Flask(__name__)', '', '@app.route("/jobs/<int:job_id>", methods=["POST"])',
      'def run_job(job_id):', '    """Runs a job."""', '    return requests.get(f"{API}/api/orders/{job_id}").text', '',
      'class Worker:', '    def start(self):', '        pass',
    ].join('\n'),
  });
  mkdirSync(join(ws, 'node_modules', 'x', '.git'), { recursive: true }); // never a child repo
  return { home, ws, api, web, shared, deploy, jobs };
}

const newMap = (home: string, o: { budgetMs?: number } = {}) => new CodeMap({ dir: join(home, '.rc', 'codemap'), home, log: () => {}, ...o });
async function built(o = workspace()) {
  const map = newMap(o.home);
  map.touch(o.ws);
  await map.idle();
  const sc = map.scope(o.ws)!;
  return { ...o, map, sc, m: map.model(sc)! };
}

// ---- extraction ----

test('extractTs: symbols with lines, signatures, docs and export flags; Nest routes; injected calls; HTTP calls', async () => {
  const ts = (await loadTs())!;
  const x = extractTs(ts, 'a.ts', [
    "import { Get, Controller } from '@nestjs/common';",
    "import { Users } from './users';",
    "import * as api from './api';",
    "@Controller({ path: 'users' })",
    'export class UsersController {',
    '  constructor(private readonly users: Users) {}',
    "  @Get(':id')",
    '  /** Finds one. */',
    '  find(id: string): string { return this.users.get(id) + api.ping() + helper(); }',
    '  private secret() {}',
    '}',
    'function helper() { return fetch("https://billing.local/v2/invoices?x=1", { method: "POST" }); }',
    'export const VERSION = 3;',
    'export type Id = string;',
  ].join('\n'));
  const by = (n: string) => x.sy!.find((s) => s.n === n)!;
  assert.deepEqual([by('UsersController').l, by('UsersController').e, by('UsersController').x], [5, 11, 1]);
  assert.equal(by('UsersController.find').sig, 'find(id: string): string');
  assert.equal(by('UsersController.secret').x, undefined, 'private members are not exported');
  assert.equal(by('helper').x, undefined);
  assert.equal(by('VERSION').k, 'const');
  assert.equal(by('Id').sig, 'export type Id = string;');
  assert.deepEqual(x.ep, [{ m: 'GET', p: '/users/:id', l: 9, h: 'UsersController.find', x: 1 }]);
  assert.equal(by('UsersController.find').doc, 'Finds one.');
  assert.ok(x.rf!.some((r) => r.f === 'UsersController.find' && r.b === 'Users' && r.m === 'get' && r.d === 1), 'this.users.get → Users.get through injection');
  assert.ok(x.rf!.some((r) => r.f === 'UsersController.find' && r.b === 'api' && r.m === 'ping'));
  assert.ok(x.rf!.some((r) => r.f === 'UsersController.find' && r.b === 'helper' && r.k === 'c'));
  assert.deepEqual(x.hc, [{ m: 'POST', u: '/v2/invoices', h: 'billing.local', l: 12, f: 'helper' }]);
});

test('extractTs: URLs built from constants of the same file', async () => {
  const ts = (await loadTs())!;
  const x = extractTs(ts, 'c.ts', [
    "const BASE = '/proxy/radar/api/v1/releases';",
    "const API = { scans: `${BASE}/scans` } as const;",
    'export const list = () => axios.post(`${BASE}/list`, {});',
    'export const scan = (id: string) => axios.get(`${API.scans}/${id}`);',
    'export const other = (u: string) => axios.get(u);',
  ].join('\n'));
  assert.deepEqual(x.hc!.map((h) => `${h.m} ${h.u}`), ['POST /proxy/radar/api/v1/releases/list', 'GET /proxy/radar/api/v1/releases/scans/:p']);
});

test('normaliseUrl: base expressions become host hints, later ones :p, query dropped; nothing static → null', () => {
  assert.deepEqual(normaliseUrl([{ expr: 'this.cfg.get("RULES_URL")' }, { lit: '/rules/' }, { expr: 'id' }, { lit: '/run?x=1' }]), { u: '/rules/:p/run', h: 'this.cfg.get("RULES_URL")' });
  assert.deepEqual(normaliseUrl([{ lit: 'http://orders-svc:8080/api/orders' }]), { u: '/api/orders', h: 'orders-svc' });
  assert.equal(normaliseUrl([{ expr: 'url' }]), null);
  assert.equal(normaliseUrl([{ lit: '/' }, { expr: 'id' }]), null);
});

test('extractPython and extractYaml: defs with methods and routes; k8s objects with images and hosts; ansible plays', () => {
  const p = extractPython('import os\nfrom .db import (get,\n  put as store)\n\n@app.get("/items/{item_id}")\nasync def read(item_id):\n    return 1\n\nclass A:\n    def b(self):\n        pass\n    def _c(self):\n        pass\n');
  assert.deepEqual(p.sy!.map((s) => [s.n, s.k, s.l, s.e]), [['read', 'function', 6, 7], ['A', 'class', 9, 13], ['A.b', 'method', 10, 11], ['A._c', 'method', 12, 13]]);
  assert.deepEqual(p.ep, [{ m: 'GET', p: '/items/:item_id', l: 5, h: 'read', x: 1 }]);
  assert.deepEqual(p.im, [{ s: 'os', b: [['os', '*']] }, { s: '.db', b: [['get', 'get'], ['store', 'put']] }]);
  const y = extractYaml('k8s/a.yaml', 'kind: Deployment\nmetadata:\n  name: a\nspec:\n  image: r/a:1\n  env:\n    - value: "http://b-svc.ns.svc.cluster.local:80"\n');
  assert.deepEqual(y.ya, [{ k: 'Deployment', n: 'a', l: 1, img: ['r/a:1'], hosts: ['b-svc'] }]);
  const play = extractYaml('site.yml', '- name: Patch servers\n  hosts: all\n  tasks: []\n');
  assert.deepEqual(play.sy!.map((s) => [s.n, s.k]), [['Patch servers', 'playbook']]);
});

test('skipPath, readmeLine and name matching', () => {
  for (const p of ['node_modules/a/b.js', 'a/dist/x.js', 'package-lock.json', 'x.min.js', 'img/a.png', 'gen/a.pb.go']) assert.ok(skipPath(p), p);
  for (const p of ['src/a.ts', 'k8s/x.yaml', 'README.md']) assert.ok(!skipPath(p), p);
  assert.equal(readmeLine('# Title\n\n![badge](x)\n\n<p>hi</p>\n\nDoes **useful** things for [people](x).\n'), 'Does useful things for people.');
  assert.equal(readmeLine('# Only a title\n'), 'Only a title');
  assert.deepEqual(words('ReleaseRadarAPIClient release-radar_v2'), ['release', 'radar', 'api', 'client', 'release', 'radar', 'v2']);
  assert.equal(nameScore('ReleaseRadarService', 'release radar'), 70, 'prefix of the squashed name');
  assert.equal(nameScore('NewReleaseRadarService', 'release radar'), 50 + 6 - 2, 'every word');
  assert.equal(nameScore('OrdersController.find', 'find'), 95);
  assert.equal(nameScore('Apple', 'banana'), 0);
  assert.deepEqual(abbreviations('scd-orchestrator-service'), ['so', 'scdo']);
  assert.deepEqual(abbreviations('compliance-manager'), ['cm', 'compliancem']);
  assert.deepEqual(abbreviations('core'), []);
  assert.equal(sharedPrefix(['axis-a-x', 'axis-a-y', 'axis-b']), 'axis-');
  assert.equal(sharedPrefix(['a', 'b']), '');
});

// ---- scope ----

test('scope: a workspace folder lists its child repos (depth 1 and 2, never node_modules); a repo inside a known workspace sees its siblings', async () => {
  const o = workspace();
  assert.deepEqual(childRepos(o.ws), [o.api, o.deploy, o.shared, o.jobs, o.web]);
  const map = newMap(o.home);
  assert.deepEqual(map.scope(join(o.api, 'src')), { kind: 'repo', root: o.api, repos: [o.api] }, 'unknown workspace: just the repo');
  map.touch(o.ws);
  assert.deepEqual(map.scope(join(o.api, 'src'))?.focus, o.api);
  assert.equal(map.scope(join(o.api, 'src'))?.kind, 'workspace');
  assert.equal(map.scope(o.home), null, 'never the home folder itself');
  assert.equal(map.scope('/usr'), null, 'never outside home');
  map.stop();
});

// ---- the model ----

test('index a workspace: files, symbols, resolved imports across tsconfig paths and sibling packages; vendored and build files left out', async () => {
  const { m, map } = await built();
  const api = m.repos.find((x) => x.meta.name === 'api')!;
  assert.ok(!Object.keys(api.files).some((f) => f.startsWith('node_modules/') || f.startsWith('dist/')));
  assert.equal(api.meta.readme, 'The orders API for the shop.');
  assert.deepEqual(api.meta.stack.slice(0, 2), ['TypeScript', 'NestJS']);
  assert.equal(api.meta.branch, 'main');
  assert.ok(api.meta.entries.includes('src/main.ts'));
  const svc = m.syms.find((x) => x.s.n === 'OrdersService.findOne')!;
  const uses = m.callees(svc).map((l) => `${m.repos[l.to.r]!.meta.name}:${l.to.s.n}:${l.conf}`).sort();
  assert.deepEqual(uses, ['api:total:exact', 'shared:formatPrice:likely'], 'tsconfig path @app/util and the sibling package (through its barrel)');
  const ctl = m.syms.find((x) => x.s.n === 'OrdersController.find')!;
  assert.deepEqual(m.callees(ctl).map((l) => [l.to.s.n, l.conf]), [['OrdersService.findOne', 'likely']]);
  map.stop();
});

test('endpoints: Nest global prefix + controller + route; Express mount prefixes; Flask; HTTP calls matched across repos as guesses', async () => {
  const { m, map } = await built();
  const eps = m.endpoints.map((e) => `${m.repos[e.r]!.meta.name} ${e.m} ${e.path} ${e.handler?.s.n ?? '-'}`).sort();
  assert.deepEqual(eps, ['api GET /api/orders/:id OrdersController.find', 'jobs POST /jobs/:job_id run_job', 'web GET /web/v1/pages/:slug Pages.show']);
  const calls = m.http.map((h) => `${m.repos[h.r]!.meta.name}:${h.from?.s.n} → ${h.to.map((e) => m.repos[e.r]!.meta.name).join(',')}`).sort();
  assert.deepEqual(calls, ['jobs:run_job → api', 'web:loadOrder → api']);
  const edges = m.repoEdges.map((e) => `${m.repos[e.from]!.meta.name} ${e.kind} ${m.repos[e.to]!.meta.name} ${e.conf}`).sort();
  assert.deepEqual(edges, [
    'api depends shared exact', 'deploy deploys api guess', 'deploy deploys web guess', 'jobs calls api guess', 'web calls api guess', 'web depends shared exact',
  ]);
  map.stop();
});

test('incremental: only changed files are parsed again, deleted ones dropped; a query re-indexes what changed and says so', async () => {
  const o = await built();
  const { map, sc, api } = o;
  let f = await map.freshen(sc);
  assert.equal(f.reparsed, 0);
  // a query right after another does not even look (checked within the last few seconds)
  put(api, 'src/util.ts', 'export function total(xs: number[]): number { return 0; }\nexport function average(xs: number[]): number { return total(xs) / xs.length; }\n');
  utimesSync(join(api, 'src/util.ts'), new Date(), new Date(Date.now() + 5_000));
  rmSync(join(o.web, 'src/pages.ts'));
  const later = newMap(o.home); // a fresh process: nothing checked yet
  f = await later.freshen(later.scope(o.ws)!);
  assert.equal(f.reparsed, 1, 'just util.ts');
  assert.match(later.freshLine(later.scope(o.ws)!, f), /up to date with the files on disk \(re-indexed 1 changed file\(s\) just now\)/);
  const m = later.model(later.scope(o.ws)!)!;
  assert.ok(m.syms.some((x) => x.s.n === 'average'));
  assert.ok(!m.repos.find((x) => x.meta.name === 'web')!.files['src/pages.ts']);
  const avg = m.syms.find((x) => x.s.n === 'average')!;
  assert.deepEqual(m.callees(avg).map((l) => l.to.s.n), ['total']);
  map.stop(); later.stop();
});

test('a query over a big change re-indexes within its budget and leaves the rest to the background, saying so', async () => {
  const o = workspace();
  for (let i = 0; i < 60; i++) put(o.api, `src/gen${i}.ts`, `export function f${i}() { return ${i}; }\n`);
  const map = newMap(o.home, { budgetMs: 0 });
  const sc = map.scope(o.ws)!;
  const f = await map.freshen(sc);
  assert.ok(f.missing.length + f.stale.length > 0);
  assert.match(map.freshLine(sc, f), /not indexed yet|still updating/);
  await map.idle();
  const f2 = await map.freshen(sc);
  assert.deepEqual([f2.stale, f2.missing], [[], []]);
  assert.ok(map.model(sc)!.syms.some((x) => x.s.n === 'f59'));
  map.stop();
});

test('steering line only for folders with a code map; repo graph for the phone', async () => {
  const o = workspace();
  const map = newMap(o.home);
  assert.equal(map.steering(o.ws), '');
  map.touch(o.ws);
  await map.idle();
  assert.match(map.steering(o.ws), /^This project has an rc code map \(5 repos\)\. Use code_overview/);
  assert.match(map.steering(o.web), /\(5 repos\)/, 'a session in a child repo');
  const g = map.graph([o.ws, o.api]);
  assert.deepEqual(g.nodes.map((n) => [n.label, n.type, n.project]).sort(), [['api', 'repo', 'shop'], ['deploy', 'repo', 'shop'], ['jobs', 'repo', 'shop'], ['shared', 'repo', 'shop'], ['web', 'repo', 'shop']]);
  assert.match(g.nodes.find((n) => n.label === 'api')!.summary, /^The orders API for the shop\. · TypeScript, NestJS · \d+ files, 1 endpoints$/);
  assert.ok(g.edges.some((e) => e.from === `repo:${o.web}` && e.to === `repo:${o.api}` && e.kind === 'calls'));
  assert.deepEqual(map.graph([o.ws], 'other').nodes, []);
  map.stop();
});

test('find ranks exact names first, splits camelCase and kebab words, and says plainly when nothing matches', async () => {
  const { m, map } = await built();
  const out = find(m, 'orders controller');
  assert.match(out.split('\n')[1]!, /^- class OrdersController · api\/src\/orders\.controller\.ts:5 · export class OrdersController/);
  assert.match(find(m, 'formatPrice').split('\n')[1]!, /function formatPrice · shared\/src\/price\.ts:2/);
  assert.match(find(m, '/api/orders', 'endpoint'), /endpoint GET \/api\/orders\/:id → OrdersController\.find/);
  assert.match(find(m, 'zebra'), /Not in the code map — use Grep\/Read/);
  map.stop();
});

// ---- the MCP tools ----

async function mcpSetup() {
  const o = workspace();
  const k = new Knowledge({ dir: join(o.home, 'kdir'), home: o.home, sessionsDir: join(o.home, 'sessions'), live: () => [], projects: () => [], ai: null, log: () => {} });
  const map = newMap(o.home);
  let port = 0;
  const mcp = new NotesMcp(k, () => port, undefined, map);
  const http = createServer((req, res) => { mcp.handle(req, res).then((ok) => { if (!ok) res.writeHead(404).end(); }, () => res.writeHead(500).end()); });
  servers.push(http);
  await new Promise<void>((r) => http.listen(0, '127.0.0.1', () => r()));
  port = (http.address() as any).port;
  const connect = async (cwd: string) => {
    const [entry] = mcp.serverFor(`s-${cwd}`, cwd) as any[];
    const client = new Client({ name: 'test', version: '0.0.0' });
    clients.push(client);
    await client.connect(new StreamableHTTPClientTransport(new URL(entry.url), { requestInit: { headers: { authorization: entry.headers[0].value } } }));
    return client;
  };
  return { ...o, map, connect };
}
const text = (r: any) => r.content.map((c: any) => c.text).join('\n');

test('MCP: code tools are there even with the knowledge graph off, and steer the model to use them before Grep/Read', async () => {
  const { connect, ws, map } = await mcpSetup();
  const c = await connect(ws);
  const tools = (await c.listTools()).tools;
  assert.deepEqual(tools.map((t) => t.name).sort(), ['code_endpoints', 'code_file', 'code_find', 'code_index', 'code_overview', 'code_symbol']);
  assert.match(tools.find((t) => t.name === 'code_find')!.description!, /Start here before Grep\/Read\/Glob/);
  map.stop();
});

test('MCP: code_index then overview, find, symbol, file and endpoints answer from the map with a freshness line', async () => {
  const { connect, ws, api, home, map } = await mcpSetup();
  const c = await connect(api);
  const idx = text(await c.callTool({ name: 'code_index', arguments: { path: ws } }));
  assert.match(idx, /^Indexed 5 repos in .*shop: \d+ files, \d+ symbols, 3 endpoints/);
  const mine = text(await c.callTool({ name: 'code_overview', arguments: {} }));
  assert.match(mine, /^Repo api \(.*\): The orders API for the shop\.\nTypeScript, NestJS · 8 files, 6 symbols, 1 endpoints · branch main\n/, 'a session in a child repo: that repo in depth');
  assert.match(mine, /- uses shared: formatPrice\n/);
  assert.match(mine, /- called over HTTP by \[guess\]: (web \(1\), jobs \(1\)|jobs \(1\), web \(1\))/);
  assert.match(mine, /- deployed by deploy \[guess\]/);
  const ov = text(await c.callTool({ name: 'code_overview', arguments: { path: ws } }));
  assert.match(ov, /^Workspace shop .*: 5 repos\./);
  assert.match(ov, /- api: The orders API for the shop\. · TypeScript, NestJS · /);
  assert.match(ov, /- web → shared \(package\), api \(HTTP, k8s env\) \[guess\]/);
  assert.match(ov, /\[Code map: 5 of 5 repos indexed, up to date with the files on disk\.\]$/);
  const sym = text(await c.callTool({ name: 'code_symbol', arguments: { name: 'formatPrice' } }));
  assert.match(sym, /^function formatPrice \(exported\) · shared\/src\/price\.ts:2-2 · repo shared/);
  assert.match(sym, /Doc: Formats a price in euros\./);
  assert.match(sym, /Code:\n```\nexport function formatPrice/);
  assert.match(sym, /- loadOrder \(web\/src\/client\.ts:5\) calls it \[likely\]/);
  assert.match(sym, /- OrdersService\.findOne \(api\/src\/orders\.service\.ts:5\) calls it \[likely\]/);
  const file = text(await c.callTool({ name: 'code_file', arguments: { file: 'api/src/orders.controller.ts' } }));
  assert.match(file, /5-9 class OrdersController \(exported\)/);
  assert.match(file, /Routes:\n- GET \/api\/orders\/:id → OrdersController\.find/);
  assert.match(file, /Imports: api\/src\/orders\.service\.ts; packages: @nestjs\/common/);
  const eps = text(await c.callTool({ name: 'code_endpoints', arguments: { repo: 'api' } }));
  assert.match(eps, /- GET \/api\/orders\/:id → OrdersController\.find \(src\/orders\.controller\.ts:8\)\n {2}called from: (run_job \(tools\/jobs\/app\.py:8\)|loadOrder \(web\/src\/client\.ts:4\)).*\[guess\]/);
  const none = text(await c.callTool({ name: 'code_symbol', arguments: { name: 'Nope' } }));
  assert.match(none, /No symbol called "Nope" in the code map\.\nNot in the code map — use Grep\/Read\./);
  const outside = await c.callTool({ name: 'code_index', arguments: { path: '/usr' } });
  assert.equal(outside.isError, true);
  assert.match(text(outside), /inside your home folder/);
  const homeItself = await c.callTool({ name: 'code_index', arguments: { path: home } });
  assert.equal(homeItself.isError, true);
  map.stop();
});

test('index files stay under the map folder and are deleted with it; the user folders get nothing written', async () => {
  const o = workspace();
  const before = execFileSync('git', ['status', '--porcelain'], { cwd: o.api, encoding: 'utf8' });
  const map = newMap(o.home);
  map.touch(o.ws);
  await map.idle();
  assert.equal(execFileSync('git', ['status', '--porcelain'], { cwd: o.api, encoding: 'utf8' }), before);
  const dir = join(o.home, '.rc', 'codemap');
  assert.equal(readdirSync(dir).filter((n) => n !== 'workspaces.json').length, 5);
  rmSync(o.jobs, { recursive: true, force: true });
  map.prune();
  assert.equal(readdirSync(dir).filter((n) => n !== 'workspaces.json').length, 4);
  assert.ok(existsSync(join(dir, 'workspaces.json')));
  map.stop();
});
