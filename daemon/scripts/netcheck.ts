// Which ways out does this network allow? Run it on the network you want to test: node daemon/scripts/netcheck.ts
// It only opens and closes connections: it sends no token, no name and no project data, and changes nothing.
import { resolve4 } from 'node:dns/promises';
import { connect as tcp } from 'node:net';
import { connect as tls } from 'node:tls';

const WAIT_MS = 6_000;
type Result = { ok: boolean; note: string };
type Route = { name: string; host: string; port: number; secure: boolean };

function open(r: Route): Promise<Result> {
  return new Promise((resolve) => {
    const done = (ok: boolean, note: string) => { clearTimeout(timer); s.destroy(); resolve({ ok, note }); };
    const ready = () => {
      if (!r.secure) return done(true, 'open');
      // A company firewall that reads HTTPS answers with its own certificate. Nothing is sent, so looking at it is safe here.
      const t = s as ReturnType<typeof tls>;
      const by = String(t.getPeerCertificate().issuer?.O ?? 'unknown');
      done(t.authorized, t.authorized ? `open, certificate by ${by}` : `the network replaces the certificate (by ${by}): it inspects HTTPS`);
    };
    const s = r.secure ? tls({ host: r.host, port: r.port, servername: r.host, rejectUnauthorized: false }, ready) : tcp({ host: r.host, port: r.port }, ready);
    const timer = setTimeout(() => done(false, 'blocked (no answer)'), WAIT_MS);
    s.on('error', (e: NodeJS.ErrnoException) => done(false, `blocked (${e.code ?? 'error'})`));
  });
}

async function check(r: Route): Promise<Result> {
  try { await resolve4(r.host); } catch { return { ok: false, note: 'blocked (the name is not found)' }; }
  return open(r);
}

const ROUTES: Route[] = [
  { name: 'Normal web traffic', host: 'www.cloudflare.com', port: 443, secure: true },
  { name: 'Routes 1 and 2: our relay', host: 'workers.dev', port: 443, secure: true },
  { name: 'Route 3: Cloudflare tunnel', host: 'region1.v2.argotunnel.com', port: 7844, secure: false },
];

const results = await Promise.all(ROUTES.map(async (r) => ({ ...r, ...(await check(r)) })));
for (const r of results) console.log(`${r.ok ? 'OK  ' : 'FAIL'}  ${r.name.padEnd(28)} port ${String(r.port).padEnd(5)} ${r.note}`);
