// Qué pesa en la carga de la página abierta: recarga (--cold: sin caché) y resume los bytes
// descargados por dominio y las peticiones más grandes. Uso: node netsum.mjs [--cold] [segundos]
const PORT = process.env.CDP_PORT || 9222;
const args = process.argv.slice(2);
const secs = Number(args.find((a) => /^\d+$/.test(a)) || 20);
const targets = await (await fetch(`http://127.0.0.1:${PORT}/json`)).json();
const page = targets.find((t) => t.type === 'page' && t.webSocketDebuggerUrl && !t.url.startsWith('about:blank'));
const ws = new WebSocket(page.webSocketDebuggerUrl);
let id = 0;
const reqs = new Map();
ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  const p = m.params || {};
  if (m.method === 'Network.requestWillBeSent') reqs.set(p.requestId, { url: p.request.url, type: p.type, bytes: 0, status: 'pending' });
  else if (m.method === 'Network.responseReceived' && reqs.has(p.requestId)) reqs.get(p.requestId).mime = p.response.mimeType;
  else if (m.method === 'Network.loadingFinished' && reqs.has(p.requestId)) Object.assign(reqs.get(p.requestId), { bytes: p.encodedDataLength, status: 'ok' });
  else if (m.method === 'Network.loadingFailed' && reqs.has(p.requestId)) Object.assign(reqs.get(p.requestId), { status: p.blockedReason || p.errorText });
};
const send = (method, params = {}) => ws.send(JSON.stringify({ id: ++id, method, params }));
await new Promise((r) => { ws.onopen = r; });
send('Network.enable');
if (args.includes('--cold')) send('Network.clearBrowserCache');
send('Page.reload', { ignoreCache: args.includes('--cold') });
await new Promise((r) => setTimeout(r, secs * 1000));
ws.close();
const all = [...reqs.values()];
const host = (u) => { try { return new URL(u).host; } catch (e) { return u.slice(0, 30); } };
const byHost = new Map();
for (const r of all) { const h = host(r.url); const e = byHost.get(h) || { n: 0, kB: 0, failed: 0, pending: 0 }; e.n++; e.kB += r.bytes / 1024; if (r.status === 'pending') e.pending++; else if (r.status !== 'ok') e.failed++; byHost.set(h, e); }
const kB = (x) => Math.round(x);
console.log(`total: ${all.length} peticiones, ${kB(all.reduce((a, r) => a + r.bytes, 0) / 1024)} kB, ${all.filter((r) => r.status === 'pending').length} sin terminar`);
console.log('--- por dominio (kB · peticiones · fallidas/bloqueadas · sin terminar)');
[...byHost.entries()].sort((a, b) => b[1].kB - a[1].kB).slice(0, 18).forEach(([h, e]) => console.log(`${String(kB(e.kB)).padStart(6)}  ${String(e.n).padStart(3)}  ${String(e.failed).padStart(3)}  ${String(e.pending).padStart(3)}  ${h}`));
console.log('--- más pesadas');
all.sort((a, b) => b.bytes - a.bytes).slice(0, 10).forEach((r) => console.log(`${String(kB(r.bytes / 1024)).padStart(6)} kB  ${r.type || ''} ${r.url.slice(0, 110)}`));
const tmdb = all.filter((r) => /image\.tmdb\.org\/t\/p\//.test(r.url));
if (tmdb.length) {
  const sizes = {};
  tmdb.forEach((r) => { const s = r.url.match(/\/t\/p\/([^/]+)\//)[1]; sizes[s] = sizes[s] || { n: 0, kB: 0 }; sizes[s].n++; sizes[s].kB += r.bytes / 1024; });
  console.log('--- imágenes TMDB por tamaño pedido:', Object.entries(sizes).map(([s, e]) => `${s}: ${e.n} (${kB(e.kB)} kB)`).join(' · '));
}
process.exit(0);
