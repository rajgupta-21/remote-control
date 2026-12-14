import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { tempDir, until } from './helpers.ts';
import {
  Containers, parseSize, parseStats, parseLogLine, validName, validImage, type DockerRun, type DockerStream, type RunResult, type ContainerJob,
} from '../src/containers.ts';
import { BadRequest, ConflictError, NotFound, RcError } from '../src/errors.ts';

// ---- a fake docker CLI: every call is recorded; answers come from a list of [matcher, reply] ----

type Reply = Partial<RunResult> | ((args: string[], o: Parameters<DockerRun>[1]) => Partial<RunResult> | Promise<Partial<RunResult>>);
const ok = (stdout = ''): Partial<RunResult> => ({ code: 0, stdout });
const VERSION_OK = ok(JSON.stringify({ Client: { Version: '27.3.1' }, Server: { Version: '27.3.1' } }));

const PG_ID = '5c67e8a20244d9ae2921bab0e6dfab1dd9f2a33a37679a764b2434991ce4b76d';
const RD_ID = 'ada328e82a2d3dbefcd59f58377203ce0c14284e4532df7487dca5d3b94ca970';
const WEB_ID = '77e8df8930aa3a7b429c8b24eb57962a0e28e3c9bc3e32c5ecd15031d3a09480';
const ps = [
  { ID: RD_ID, Names: 'scratch-redis', Image: 'redis:7', State: 'exited', Status: 'Exited (0) 2 hours ago', Ports: '', Labels: 'rc.made=1,rc.project=storefront', CreatedAt: '2026-12-01 10:00:00 +0000 UTC' },
  { ID: PG_ID, Names: 'compliance-postgres', Image: 'postgres:latest', State: 'running', Status: 'Up 10 days (healthy)', Ports: '127.0.0.1:5432->5432/tcp', Labels: '', CreatedAt: '2026-10-28 08:13:50 +0000 UTC' },
  { ID: WEB_ID, Names: 'storefront-redis-1', Image: 'redis:7', State: 'restarting', Status: 'Restarting (1) 5 seconds ago', Ports: '', Labels: 'com.docker.compose.project=storefront', CreatedAt: '2026-12-14 10:00:00 +0000 UTC' },
].map((r) => JSON.stringify(r)).join('\n');
const inspectOf = (id: string, o: { name: string; image: string; status: string; health?: string; exit?: number; restarts?: number; started?: string; finished?: string; labels?: Record<string, string>; ports?: object; bindings?: object; env?: string[]; mounts?: object[] }) => ({
  Id: id, Name: `/${o.name}`, Created: '2026-10-28T08:13:50.15Z', RestartCount: o.restarts ?? 0,
  State: { Status: o.status, ExitCode: o.exit ?? 0, StartedAt: o.started ?? '0001-01-01T00:00:00Z', FinishedAt: o.finished ?? '0001-01-01T00:00:00Z', ...(o.health ? { Health: { Status: o.health } } : {}) },
  Config: { Image: o.image, Labels: o.labels ?? {}, Env: o.env ?? ['PATH=/usr/bin'], Cmd: ['postgres'] },
  HostConfig: { PortBindings: o.bindings ?? {}, RestartPolicy: { Name: 'unless-stopped' } },
  NetworkSettings: { Ports: o.ports ?? {} },
  Mounts: o.mounts ?? [],
});
const PG = inspectOf(PG_ID, {
  name: 'compliance-postgres', image: 'postgres:latest', status: 'running', health: 'healthy', started: '2026-12-04T13:30:05Z',
  ports: { '5432/tcp': [{ HostIp: '127.0.0.1', HostPort: '5432' }], '9999/tcp': null },
  env: ['POSTGRES_USER=app', 'POSTGRES_DB=compliance', 'POSTGRES_PASSWORD=s3cr3t/pw', 'API_KEY=k', 'PATH=/usr/bin'],
  mounts: [{ Type: 'volume', Name: 'compliance-pg-data', Destination: '/var/lib/postgresql/data' }, { Type: 'bind', Source: '/home/u/x', Destination: '/x' }],
});
const RD = inspectOf(RD_ID, {
  name: 'scratch-redis', image: 'redis:7', status: 'exited', finished: '2026-12-14T08:00:00Z', started: '2026-12-13T08:00:00Z',
  labels: { 'rc.made': '1', 'rc.project': 'storefront' }, bindings: { '6379/tcp': [{ HostIp: '0.0.0.0', HostPort: '6380' }, { HostIp: '::', HostPort: '6380' }] },
  mounts: [{ Type: 'volume', Name: 'scratch-redis-data', Destination: '/data' }],
});
const WEB = inspectOf(WEB_ID, {
  name: 'storefront-redis-1', image: 'redis:7', status: 'restarting', exit: 1, restarts: 3, started: '2026-12-14T10:00:00Z',
  labels: { 'com.docker.compose.project': 'storefront', 'com.docker.compose.service': 'redis', 'com.docker.compose.project.working_dir': '/home/u/storefront' },
});
const COMPOSE_LS = ok(JSON.stringify([{ Name: 'storefront', Status: 'restarting(1)', ConfigFiles: '/home/u/storefront/docker-compose.yml,/home/u/storefront/compose.override.yml' }]));

function fakeDocker(extra: [string, Reply][] = [], base: [string, Reply][] = []) {
  const calls: string[][] = [];
  const table: [string, Reply][] = [
    ...extra,
    ...base,
    ['version', VERSION_OK],
    ['compose version', ok('2.30.0')],
    ['ps -a', ok(ps)],
    ['inspect', (args) => ok(JSON.stringify(args.slice(1).map((id) => [PG, RD, WEB].find((x) => x.Id === id || x.Name === `/${id}` || x.Id.startsWith(id))).filter(Boolean)))],
    ['container inspect', (args) => { const x = [PG, RD, WEB].find((c) => c.Id.startsWith(args[2]!) || c.Name === `/${args[2]}`); return x ? ok(JSON.stringify([x])) : { code: 1, stderr: `Error: No such container: ${args[2]}` }; }],
    ['compose ls', COMPOSE_LS],
  ];
  const run: DockerRun = async (args, o) => {
    calls.push(args);
    const line = args.join(' ');
    const hit = table.find(([k]) => line.startsWith(k));
    if (!hit) return { code: 1, stdout: '', stderr: `unexpected: ${line}` };
    const r = typeof hit[1] === 'function' ? await hit[1](args, o) : hit[1];
    return { code: 0, stdout: '', stderr: '', ...r };
  };
  return { run, calls };
}

type FakeStream = { args: string[]; onLine: (l: string, err: boolean) => void; onExit: (code: number | null, error?: string) => void; stopped: boolean };
function fakeStreamer() {
  const streams: FakeStream[] = [];
  const stream: DockerStream = (args, o) => {
    const s: FakeStream = { args, onLine: o.onLine, onExit: o.onExit, stopped: false };
    streams.push(s);
    return { stop: () => { s.stopped = true; } };
  };
  return { stream, streams };
}

const make = (extra: [string, Reply][] = [], o: Partial<ConstructorParameters<typeof Containers>[0]> = {}) => {
  const d = fakeDocker(extra);
  const s = fakeStreamer();
  const home = tempDir('rc-ct-');
  const c = new Containers({ run: d.run, stream: s.stream, home: () => home, portFree: async () => true, ...o });
  return { c, ...d, ...s, home };
};

// ---- docker state ----

test('state: not installed, not running, ok', async () => {
  const enoent = new Containers({ run: async () => { throw Object.assign(new Error('spawn docker ENOENT'), { code: 'ENOENT' }); }, stream: fakeStreamer().stream, home: () => tempDir('rc-ct-') });
  assert.deepEqual(await enoent.state(), { state: 'not_installed', compose: false });
  assert.deepEqual((await enoent.list()), { docker: { state: 'not_installed', compose: false }, containers: [], projects: [] });
  const down = make([['version', { code: 1, stdout: JSON.stringify({ Client: { Version: '27.3.1' }, Server: null }), stderr: 'Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?\nmore' }]]);
  const st = await down.c.state();
  assert.equal(st.state, 'not_running');
  assert.match(st.message!, /Cannot connect/);
  assert.ok(!st.message!.includes('more'), 'first line only');
  await assert.rejects(down.c.action(PG_ID, 'stop'), (e: any) => e instanceof RcError && e.code === 'unsupported');
  assert.ok(!down.calls.some((a) => a[0] === 'ps'), 'no list calls when docker is down');
  assert.deepEqual(await make().c.state(), { state: 'ok', version: '27.3.1', compose: true });
  assert.equal((await make([['compose version', { code: 1, stderr: "docker: 'compose' is not a docker command." }]]).c.state()).compose, false);
});

// ---- list ----

test('list: ps + inspect + compose ls, sorted running first then most recent', async () => {
  const { c, calls } = make();
  const r = await c.list();
  assert.equal(r.docker.state, 'ok');
  assert.deepEqual(r.containers.map((x) => x.name), ['compliance-postgres', 'storefront-redis-1', 'scratch-redis']);
  const [pg, web, rd] = r.containers;
  assert.equal(pg!.id, PG_ID.slice(0, 12));
  assert.deepEqual(pg!.ports, [{ ip: '127.0.0.1', hostPort: 5432, containerPort: 5432, proto: 'tcp' }]);
  assert.equal(pg!.health, 'healthy');
  assert.equal(pg!.kind, 'postgres');
  assert.equal(pg!.status, 'Up 10 days (healthy)');
  assert.equal(pg!.rcMade, false);
  assert.equal(pg!.finishedAt, undefined, 'zero times are absent');
  assert.equal(web!.restarts, 3);
  assert.equal(web!.exitCode, 1);
  assert.equal(web!.project, 'storefront');
  assert.equal(web!.service, 'redis');
  assert.equal(rd!.rcMade, true);
  assert.equal(rd!.rcProject, 'storefront');
  assert.equal(rd!.kind, 'redis');
  assert.deepEqual(rd!.ports, [{ ip: '0.0.0.0', hostPort: 6380, containerPort: 6379, proto: 'tcp' }], 'a stopped container shows its configured ports, IPv6 duplicate dropped');
  assert.equal(rd!.finishedAt, '2026-12-14T08:00:00Z');
  assert.deepEqual(r.projects, [{ name: 'storefront', status: 'restarting(1)', configFiles: ['/home/u/storefront/docker-compose.yml', '/home/u/storefront/compose.override.yml'], workingDir: '/home/u/storefront', running: 0, total: 1 }]);
  assert.ok(calls.some((a) => a[0] === 'inspect' && a.length === 4), 'one inspect for all containers');
});

test('list: no containers skips inspect; no compose plugin → no projects', async () => {
  const { c, calls } = make([['ps -a', ok('')], ['compose version', { code: 1, stderr: 'nope' }]]);
  const r = await c.list();
  assert.deepEqual([r.containers, r.projects, r.docker.compose], [[], [], false]);
  assert.ok(!calls.some((a) => a[0] === 'inspect'));
  assert.ok(!calls.some((a) => a[0] === 'compose' && a[1] === 'ls'));
});

test('compose ls with older docker (JSON lines) and ps without State', async () => {
  const old = JSON.stringify({ ID: PG_ID, Names: 'compliance-postgres', Image: 'postgres:latest', Status: 'Up 3 hours (Paused)', Ports: '0.0.0.0:5432->5432/tcp, :::5432->5432/tcp', Labels: '' });
  const { c } = make([['ps -a', ok(old)], ['compose ls', ok('{"Name":"a","Status":"running(1)","ConfigFiles":"/a/compose.yml"}\n')]]);
  const r = await c.list();
  assert.equal(r.containers[0]!.state, 'running', 'inspect state wins');
  assert.deepEqual(r.projects.map((p) => p.name), ['a']);
});

// ---- validation ----

test('names, images and ids are checked strictly', async () => {
  for (const n of ['pg', 'a.b_c-1', 'X'.repeat(128)]) assert.ok(validName(n), n);
  for (const n of ['', '-rm', '.x', 'a b', 'a;b', 'a/b', '$(x)', 'X'.repeat(129), 'a\nb']) assert.ok(!validName(n), n);
  for (const i of ['postgres:17', 'redis', 'ghcr.io/org/app:1.2.3', 'localhost:5000/x/y:latest', 'mongo@sha256:' + 'a'.repeat(64), 'library/node:22-alpine']) assert.ok(validImage(i), i);
  for (const i of ['', '-x', 'Postgres', 'a b', 'x:', 'x;rm', 'x:$(y)', 'a//b', '--privileged']) assert.ok(!validImage(i), i);
  const { c, calls } = make();
  await assert.rejects(c.action('-f', 'stop'), BadRequest);
  await assert.rejects(c.action('pg;rm -rf', 'stop'), BadRequest);
  await assert.rejects(c.action(PG_ID, 'kill' as any), BadRequest);
  assert.ok(!calls.some((a) => a[0] === 'stop'));
});

// ---- actions ----

test('action: runs docker <action> <id> and replies with the fresh list; unknown container → not_found', async () => {
  const { c, calls } = make([['stop', (a) => (a[1] === 'ghost' ? { code: 1, stderr: 'Error response from daemon: No such container: ghost' } : ok(a[1]))]]);
  const r = await c.action('compliance-postgres', 'stop');
  assert.deepEqual(calls.find((a) => a[0] === 'stop'), ['stop', 'compliance-postgres']);
  assert.equal(r.containers.length, 3);
  await assert.rejects(c.action('ghost', 'stop'), NotFound);
  const failing = make([['restart', { code: 1, stderr: 'Error response from daemon: something broke\ndetail' }]]);
  await assert.rejects(failing.c.action('x', 'restart'), (e: any) => e instanceof RcError && e.code === 'cli_error' && e.message === 'Error response from daemon: something broke');
});

// ---- inspect, secrets, connection ----

test('inspect masks secret-looking env values; reveal returns one; connection string', async () => {
  const { c } = make();
  const info = await c.inspect('compliance-postgres');
  assert.deepEqual(info.env.filter((e) => e.name !== 'PATH'), [
    { name: 'POSTGRES_USER', value: 'app', masked: false },
    { name: 'POSTGRES_DB', value: 'compliance', masked: false },
    { name: 'POSTGRES_PASSWORD', masked: true },
    { name: 'API_KEY', masked: true },
  ]);
  assert.equal(info.restartPolicy, 'unless-stopped');
  assert.deepEqual(info.mounts, [{ type: 'volume', name: 'compliance-pg-data', destination: '/var/lib/postgresql/data' }, { type: 'bind', source: '/home/u/x', destination: '/x' }]);
  assert.equal(info.cmd, 'postgres');
  assert.equal(await c.reveal('compliance-postgres', 'POSTGRES_PASSWORD'), 's3cr3t/pw');
  await assert.rejects(c.reveal('compliance-postgres', 'NOPE'), NotFound);
  await assert.rejects(c.reveal('compliance-postgres', 'A B'), BadRequest);
  await assert.rejects(c.inspect('ghost'), NotFound);
  assert.equal(await c.connection('compliance-postgres'), 'postgresql://app:s3cr3t%2Fpw@127.0.0.1:5432/compliance');
  assert.equal(await c.connection('scratch-redis'), 'redis://127.0.0.1:6380');
  await assert.rejects(c.connection('storefront-redis-1'), BadRequest, 'no published port');
});

// ---- stats ----

test('sizes and stats parse docker text', () => {
  assert.equal(parseSize('126B'), 126);
  assert.equal(parseSize('1.7kB'), 1700);
  assert.equal(parseSize('37.5MiB'), 37.5 * 1024 * 1024);
  assert.equal(parseSize('9.714GiB'), Math.round(9.714 * 1024 ** 3));
  assert.equal(parseSize('13MB'), 13_000_000);
  assert.equal(parseSize('N/A'), undefined);
  assert.deepEqual(parseStats({ CPUPerc: '1.20%', MemUsage: '61MiB / 7.6GiB', NetIO: '14MB / 9MB' }), { cpu: 1.2, memBytes: 61 * 1024 * 1024, memLimitBytes: Math.round(7.6 * 1024 ** 3), netInBytes: 14_000_000, netOutBytes: 9_000_000 });
});

test('stats: adds the size of the container volumes from docker system df (cached)', async () => {
  const df = JSON.stringify({ Volumes: [{ Name: 'compliance-pg-data', Size: '318MB' }, { Name: 'other', Size: '1GB' }] });
  const { c, calls } = make([['stats', ok(JSON.stringify({ CPUPerc: '1.20%', MemUsage: '61MiB / 7.6GiB', NetIO: '14MB / 9MB' }))], ['system df', ok(df)]]);
  const s = await c.stats('compliance-postgres');
  assert.equal(s.cpu, 1.2);
  assert.equal(s.volumeBytes, 318_000_000);
  await c.stats('compliance-postgres');
  assert.equal(calls.filter((a) => a[0] === 'system').length, 1, 'df is cached');
  assert.deepEqual(calls.find((a) => a[0] === 'stats'), ['stats', '--no-stream', '--format', '{{json .}}', PG_ID.slice(0, 12)]);
});

// ---- shell ----

test('shell and connect commands use the real id and keep secrets inside the container', async () => {
  const { c } = make();
  assert.equal(await c.shellCommand('compliance-postgres', false), `docker exec -it ${PG_ID.slice(0, 12)} sh -c 'command -v bash >/dev/null && exec bash || exec sh'`);
  const pg = await c.shellCommand('compliance-postgres', true);
  assert.match(pg, /psql -U "\$\{POSTGRES_USER:-postgres\}"/);
  assert.ok(!pg.includes('s3cr3t'));
  assert.equal(await c.shellCommand('scratch-redis', true), `docker exec -it ${RD_ID.slice(0, 12)} redis-cli`);
});

// ---- remove ----

test('remove: confirm must be the name; data volumes only when asked; a volume in use is kept and reported', async () => {
  const { c, calls } = make([
    ['rm', ok()],
    ['volume rm', (a) => (a[2] === 'compliance-pg-data' ? { code: 1, stderr: 'Error response from daemon: remove compliance-pg-data: volume is in use - [abc]' } : ok(a[2]))],
  ]);
  await assert.rejects(c.remove('compliance-postgres', 'compliance', false), BadRequest);
  assert.ok(!calls.some((a) => a[0] === 'rm'));
  const r = await c.remove('compliance-postgres', 'compliance-postgres', false);
  assert.deepEqual(calls.find((a) => a[0] === 'rm'), ['rm', '-f', PG_ID.slice(0, 12)]);
  assert.deepEqual([r.volumesRemoved, r.volumesKept], [[], []]);
  assert.ok(!calls.some((a) => a[0] === 'volume'));
  const r2 = await c.remove('compliance-postgres', 'compliance-postgres', true);
  assert.deepEqual(r2.volumesKept, [{ name: 'compliance-pg-data', reason: 'Error response from daemon: remove compliance-pg-data: volume is in use - [abc]' }]);
  const r3 = await c.remove('scratch-redis', 'scratch-redis', true);
  assert.deepEqual(r3.volumesRemoved, ['scratch-redis-data']);
  assert.ok(Array.isArray(r3.containers));
});

// ---- create ----

const pgInput = { template: 'postgres', name: 'storefront-db', hostPort: 5433, project: 'storefront', keepData: true, reachable: false };

test('create dry run shows the exact command with secrets hidden', async () => {
  const { c, calls } = make();
  const { command } = await c.create(pgInput, true) as { command: string };
  assert.equal(command, 'docker run -d --name storefront-db --label rc.made=1 --label rc.project=storefront --restart unless-stopped -p 127.0.0.1:5433:5432 -v storefront-db-data:/var/lib/postgresql/data -e POSTGRES_USER=app -e POSTGRES_PASSWORD=•••••• -e POSTGRES_DB=app postgres:17');
  const open = await c.create({ ...pgInput, reachable: true, keepData: false, project: undefined }, true) as { command: string };
  assert.match(open.command, / -p 5433:5432 /);
  assert.ok(!open.command.includes('-v '));
  assert.ok(!open.command.includes('rc.project'));
  assert.ok(!calls.some((a) => a[0] === 'run' || a[0] === 'pull'), 'nothing runs');
  const redis = await c.create({ template: 'redis', name: 'r', hostPort: 6379, keepData: true, reachable: false }, true) as { command: string };
  assert.ok(!redis.command.includes(' -e '));
  const custom = await c.create({ template: 'custom', name: 'app', hostPort: 8080, image: 'ghcr.io/org/app:1', containerPort: 80, keepData: true, dataPath: '/srv/data', env: [{ name: 'MODE', value: 'dev' }, { name: 'DB_PASSWORD', value: 'x' }], reachable: false }, true) as { command: string };
  assert.match(custom.command, /-p 127\.0\.0\.1:8080:80 -v app-data:\/srv\/data -e MODE=dev -e DB_PASSWORD=•••••• ghcr\.io\/org\/app:1$/);
});

test('create refuses bad input before running anything', async () => {
  const { c, calls } = make();
  const bad: object[] = [
    { ...pgInput, template: 'oracle' }, { ...pgInput, name: '-x' }, { ...pgInput, hostPort: 0 }, { ...pgInput, hostPort: 70000 }, { ...pgInput, hostPort: '5432; rm' },
    { template: 'custom', name: 'a', hostPort: 80, image: 'x;y', containerPort: 80 }, { template: 'custom', name: 'a', hostPort: 80, image: 'nginx', containerPort: 0 },
    { template: 'custom', name: 'a', hostPort: 80, image: 'nginx', containerPort: 80, env: [{ name: '1A', value: 'x' }] },
    { template: 'custom', name: 'a', hostPort: 80, image: 'nginx', containerPort: 80, env: [{ name: 'A', value: 'x\ny' }] },
    { template: 'custom', name: 'a', hostPort: 80, image: 'nginx', containerPort: 80, keepData: true },
    { template: 'custom', name: 'a', hostPort: 80, image: 'nginx', containerPort: 80, keepData: true, dataPath: '/a/../etc' },
    { ...pgInput, project: 'a\nb' },
  ];
  for (const b of bad) await assert.rejects(c.create(b as any, false), BadRequest, JSON.stringify(b));
  assert.ok(!calls.some((a) => a[0] === 'run' || a[0] === 'pull'));
});

test('create: name taken → conflict; port taken → conflict', async () => {
  const taken = make();
  await assert.rejects(taken.c.create({ ...pgInput, name: 'compliance-postgres' }, false), ConflictError);
  const busy = make([], { portFree: async () => false });
  await assert.rejects(busy.c.create(pgInput, false), (e: any) => e instanceof ConflictError && /5433/.test(e.message));
});

test('create job: pulls when the image is missing, passes env through a 0600 file in the rc folder that is deleted afterwards', async () => {
  let envFile = '';
  let envText = '';
  let mode = 0;
  const { c, calls, home } = make([
    ['image inspect', { code: 1, stderr: 'No such image' }],
    ['pull', (_a, o) => { o?.onLine?.('17: Pulling from library/postgres'); o?.onLine?.('Status: Downloaded newer image for postgres:17'); return ok(); }],
    ['run', (a) => {
      envFile = a[a.indexOf('--env-file') + 1]!;
      envText = readFileSync(envFile, 'utf8');
      mode = statSync(envFile).mode & 0o777;
      return ok('f00dfeedbeef0123456789\n');
    }],
  ]);
  const events: ContainerJob[] = [];
  c.on('job', (j: ContainerJob) => events.push({ ...j }));
  const { jobId } = await c.create(pgInput, false) as { jobId: string };
  await until(() => c.job(jobId).state !== 'running');
  const job = c.job(jobId);
  assert.equal(job.state, 'done', job.message);
  assert.equal(job.containerId, 'f00dfeedbeef');
  assert.equal(job.kind, 'create');
  assert.ok(envFile.startsWith(home), 'env file lives in the rc folder, not /tmp');
  assert.equal(mode, 0o600);
  assert.match(envText, /^POSTGRES_USER=app\nPOSTGRES_PASSWORD=[A-Za-z0-9_-]{24}\nPOSTGRES_DB=app\n$/);
  assert.ok(!existsSync(envFile), 'deleted after docker run');
  const run = calls.find((a) => a[0] === 'run')!;
  assert.ok(!run.join(' ').includes('POSTGRES_PASSWORD'), 'no secret on the command line');
  assert.deepEqual(run.slice(-1), ['postgres:17']);
  assert.ok(calls.some((a) => a[0] === 'pull' && a[1] === 'postgres:17'));
  assert.ok(events.some((e) => e.state === 'running'));
  assert.equal(events.at(-1)!.state, 'done');
});

test('create job: a failing docker run still deletes the env file and fails the job readably', async () => {
  let envFile = '';
  const { c, home } = make([
    ['image inspect', ok('[]')],
    ['run', (a) => { envFile = a[a.indexOf('--env-file') + 1]!; return { code: 125, stderr: 'docker: Error response from daemon: driver failed programming external connectivity: port is already allocated.' }; }],
  ]);
  const { jobId } = await c.create(pgInput, false) as { jobId: string };
  await until(() => c.job(jobId).state !== 'running');
  assert.equal(c.job(jobId).state, 'failed');
  assert.match(c.job(jobId).message!, /port is already allocated/);
  assert.ok(envFile && !existsSync(envFile));
  assert.deepEqual(readdirSync(home), []);
  assert.throws(() => c.job('nope'), NotFound);
});

test('create job: a pull that hits the time limit fails the job', async () => {
  const { c } = make([['image inspect', { code: 1 }], ['pull', { code: 124, timedOut: true }]], { jobTimeoutMs: 50 });
  const { jobId } = await c.create(pgInput, false) as { jobId: string };
  await until(() => c.job(jobId).state !== 'running');
  assert.equal(c.job(jobId).state, 'failed');
  assert.match(c.job(jobId).message!, /took too long/);
});

test('create compose: runs docker compose -f <file> up -d in the file folder', async () => {
  const proj = tempDir('rc-ct-proj-');
  mkdirSync(join(proj, 'deploy'));
  writeFileSync(join(proj, 'deploy', 'docker-compose.yml'), 'services: {}\n');
  writeFileSync(join(proj, 'README.md'), '');
  const seen: { args: string[]; cwd?: string }[] = [];
  const { c } = make([['compose -f', (a, o) => { seen.push({ args: a, cwd: o?.cwd }); return ok(); }]]);
  assert.deepEqual(c.composeFiles(proj), ['deploy/docker-compose.yml']);
  await assert.rejects(c.create({ template: 'compose', cwd: proj, composeFile: 'README.md' } as any, false), BadRequest);
  await assert.rejects(c.create({ template: 'compose', cwd: proj, composeFile: '../x/compose.yml' } as any, false), BadRequest);
  const { jobId } = await c.create({ template: 'compose', cwd: proj, composeFile: 'deploy/docker-compose.yml' } as any, false) as { jobId: string };
  await until(() => c.job(jobId).state !== 'running');
  assert.equal(c.job(jobId).state, 'done');
  assert.ok(seen[0]!.args.join(' ').endsWith('docker-compose.yml up -d'));
  assert.ok(seen[0]!.cwd!.endsWith('deploy'));
});

test('templates and free ports', async () => {
  const { c } = make([], { portFree: async (p: number) => p !== 5432 && p !== 5433 });
  const t = c.templates();
  assert.deepEqual(t.map((x) => x.id), ['postgres', 'redis', 'mysql', 'mongo', 'custom', 'compose']);
  assert.deepEqual(t[0], { id: 'postgres', label: 'Postgres', image: 'postgres:17', port: 5432, dataPath: '/var/lib/postgresql/data', password: true });
  assert.deepEqual(await c.portFree(5432), { free: false, suggestion: 5434 });
  assert.deepEqual(await c.portFree(6379), { free: true });
  assert.deepEqual(await c.portFree(6380), { free: false, suggestion: 6381 }, 'a port a stopped container publishes counts as taken');
  await assert.rejects(c.portFree(0), BadRequest);
});

// ---- compose ----

test('compose actions use the project config files; down never removes volumes', async () => {
  const seen: { args: string[]; cwd?: string }[] = [];
  const { c } = make([['compose -p', (a, o) => { seen.push({ args: a, cwd: o?.cwd }); return ok(); }]]);
  for (const action of ['up', 'down', 'restart', 'pull'] as const) {
    const { jobId } = await c.compose('storefront', action);
    await until(() => c.job(jobId).state !== 'running');
    assert.equal(c.job(jobId).state, 'done');
  }
  const files = ['-f', '/home/u/storefront/docker-compose.yml', '-f', '/home/u/storefront/compose.override.yml'];
  assert.deepEqual(seen.map((s) => s.args), [
    ['compose', '-p', 'storefront', ...files, 'up', '-d'],
    ['compose', '-p', 'storefront', 'down'],
    ['compose', '-p', 'storefront', ...files, 'restart'],
    ['compose', '-p', 'storefront', ...files, 'pull'],
  ]);
  await assert.rejects(c.compose('Bad Name', 'up'), BadRequest);
  await assert.rejects(c.compose('ghost', 'up'), NotFound);
});

test('composeInfo: restarting services come with their error lines', async () => {
  const logs = 'starting\n1:C 14 Dec Fatal error: can\'t open config file \'/usr/local/etc/redis/redis.conf\'\nbye\n';
  const { c } = make([['logs --tail', ok(logs)]]);
  const r = await c.composeInfo('storefront');
  assert.equal(r.project.name, 'storefront');
  assert.deepEqual(r.problems, [{ service: 'redis', containerId: WEB_ID.slice(0, 12), state: 'restarting', restarts: 3, exitCode: 1, lines: ["1:C 14 Dec Fatal error: can't open config file '/usr/local/etc/redis/redis.conf'"] }]);
});

// ---- logs ----

test('log lines: docker timestamps and compose prefixes', () => {
  assert.deepEqual(parseLogLine('2026-12-14T17:21:04.118123456Z LOG:  checkpoint starting', false), { t: '2026-12-14T17:21:04.118123456Z', text: 'LOG:  checkpoint starting' });
  assert.deepEqual(parseLogLine('redis-1  | 2026-12-14T17:21:04.1Z Fatal error', true), { src: 'redis', t: '2026-12-14T17:21:04.1Z', text: 'Fatal error' });
  assert.deepEqual(parseLogLine('\u001b[31mplain\u001b[0m', false), { text: 'plain' });
});

test('log streams: batched events to their owner, stop, exit, idle, owner gone, at most 4', async () => {
  let now = 1_000;
  const { c, streams } = make([], { now: () => now, flushMs: 5 });
  const got: any[] = [];
  const send = (e: object) => got.push(e);
  const id1 = await c.logs('phoneA', { containerId: 'compliance-postgres' }, send);
  assert.deepEqual(streams[0]!.args, ['logs', '-f', '--tail', '200', '-t', PG_ID.slice(0, 12)]);
  streams[0]!.onLine('2026-12-14T17:21:04Z hello', false);
  streams[0]!.onLine('2026-12-14T17:21:05Z ERROR: boom', true);
  await until(() => got.length > 0);
  assert.deepEqual(got[0], { kind: 'container_logs', streamId: id1, lines: [{ t: '2026-12-14T17:21:04Z', text: 'hello' }, { t: '2026-12-14T17:21:05Z', text: 'ERROR: boom', err: true }] });
  c.stopLogs(id1);
  assert.equal(streams[0]!.stopped, true);
  assert.deepEqual(got.at(-1), { kind: 'container_logs_end', streamId: id1, reason: 'stopped' });

  const id2 = await c.logs('phoneA', { project: 'storefront', tail: 5000 }, send);
  assert.deepEqual(streams[1]!.args, ['compose', '-p', 'storefront', 'logs', '-f', '--tail', '1000', '--no-color', '-t']);
  streams[1]!.onLine('storefront-redis-1  | 2026-12-14T17:21:04Z Fatal error', false);
  streams[1]!.onExit(0);
  assert.deepEqual(got.at(-2).lines, [{ src: 'redis', t: '2026-12-14T17:21:04Z', text: 'Fatal error' }], 'container_name prefixes map to the service; pending lines flush before the end');
  assert.deepEqual(got.at(-1), { kind: 'container_logs_end', streamId: id2, reason: 'exited' });

  const ids: string[] = [];
  for (let i = 0; i < 4; i++) ids.push(await c.logs(i < 2 ? 'phoneA' : 'phoneB', { containerId: 'scratch-redis' }, send));
  await assert.rejects(c.logs('phoneB', { containerId: 'scratch-redis' }, send), ConflictError);
  c.stopOwner('phoneA');
  assert.deepEqual(streams.slice(2, 6).map((s) => s.stopped), [true, true, false, false]);
  now += 10 * 60_000 + 1;
  streams[4]!.onLine('2026-12-14T17:21:04Z late', false); // phoneB's first stream speaks: not idle
  c.sweepLogs();
  assert.deepEqual(streams.slice(4, 6).map((s) => s.stopped), [false, true]);
  assert.ok(got.some((e) => e.kind === 'container_logs_end' && e.streamId === ids[3] && e.reason === 'idle'));
  await assert.rejects(c.logs('phoneA', { containerId: 'ghost' }, send), NotFound);
  await assert.rejects(c.logs('phoneA', {}, send), BadRequest);
  c.stopAll();
});

// ---- start docker ----

test('start docker plan per OS', () => {
  const { c } = make();
  assert.deepEqual(c.startPlan('linux'), { terminal: 'sudo systemctl start docker' });
  assert.deepEqual(c.startPlan('mac'), { exec: ['open', ['-a', 'Docker']] });
  assert.equal(c.startPlan('windows', () => false).exec?.[0].endsWith('Docker Desktop.exe'), true);
  assert.deepEqual(c.startPlan('wsl', () => false), { terminal: 'sudo systemctl start docker' });
  assert.deepEqual(c.startPlan('wsl', () => true), { exec: ['/mnt/c/Program Files/Docker/Docker/Docker Desktop.exe', []] });
});
