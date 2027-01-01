// A fake shop on 127.0.0.1 for the browser tests.
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';

const page = (title: string, body: string) => `<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1"><title>${title}</title><style>body{font:16px sans-serif;margin:12px}input,button{display:block;font-size:16px;padding:8px;margin:6px 0}</style>${body}`;
const PAGES: Record<string, () => string> = {
  '/': () => page('Shop', '<h1>Trains</h1><form action=/search><label>From <input name=q></label><button>Search</button></form><a href=/login>Sign in</a> <a href=/book>Book tickets</a> <a href=/popup target=_blank>Details</a>'),
  '/login': () => page('Sign in', '<form method=post action=/account><label>Email <input name=email></label><label>Password <input name=password type=password></label><button>Sign in</button></form>'),
  '/book': () => page('Book', '<button id=b onclick="document.title=\'booked\'">Confirm booking</button><form method=post action=/account><label>Name <input name=who></label><button>Send request</button></form>'),
  '/pay': () => page('Pay', '<form method=post action=/account><label>Card number <input name=card autocomplete=cc-number></label><label>Note <input name=note></label><button>Continue</button></form><button>Pay ₹499</button>'),
  '/popup': () => page('Details tab', '<h1>Details</h1>'),
  '/long': () => page('Long', '<p style="height:3000px;background:linear-gradient(red,blue)">Top</p><button>End</button>'),
  '/move': () => page('Moving', '<h1 id=n>0</h1><script>let i=0;setInterval(()=>n.textContent=++i,40)</script>'),
  '/ask': () => page('Ask', '<button onclick="document.title=confirm(\'Really?\')?\'yes\':\'no\'">Ask me</button>'),
};
export async function startShop() {
  const posts: string[] = [], hits: string[] = [];
  const s = createServer((req, res) => {
    const u = new URL(req.url!, 'http://x'); hits.push(u.pathname);
    const html = (t: string) => res.writeHead(200, { 'content-type': 'text/html', 'set-cookie': 'seen=1; Max-Age=86400' }).end(t);
    if (u.pathname === '/search') return void html(page('Results', `<h1>Results for ${u.searchParams.get('q')}</h1>`));
    if (u.pathname === '/account') { let b = ''; req.on('data', (d) => (b += d)).on('end', () => { posts.push(decodeURIComponent(b.replaceAll('+', ' '))); html(page('Account', '<h1>Welcome</h1>')); }); return; }
    if (u.pathname === '/into') return void res.writeHead(302, { location: u.searchParams.get('to')! }).end();
    const p = PAGES[u.pathname];
    if (p) html(p()); else res.writeHead(404).end();
  });
  await new Promise<void>((r) => s.listen(0, '127.0.0.1', r));
  return { url: `http://127.0.0.1:${(s.address() as AddressInfo).port}`, posts, hits, stop: () => { s.closeAllConnections(); s.close(); } };
}
