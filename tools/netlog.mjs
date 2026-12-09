// Registra las cabeceras REALES (Network.*ExtraInfo) de las peticiones cuya URL contiene un filtro,
// recargando la página. Uso: node netlog.mjs <filtro> [segundos]
const PORT = process.env.CDP_PORT || 9222;
const [, , filter, secs = '10'] = process.argv;
const targets = await (await fetch(`http://127.0.0.1:${PORT}/json`)).json();
const page = targets.find((t) => t.type === 'page' && t.webSocketDebuggerUrl);
const ws = new WebSocket(page.webSocketDebuggerUrl);
let id = 0;
const ids = new Map();
const send = (method, params = {}) => ws.send(JSON.stringify({ id: ++id, method, params }));
ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  if (m.method === 'Network.requestWillBeSent' && m.params.request.url.includes(filter)) {
    ids.set(m.params.requestId, m.params.request.url);
    console.log('REQ', m.params.type, m.params.request.url.slice(0, 100));
  } else if (m.method === 'Network.requestWillBeSentExtraInfo' && ids.has(m.params.requestId)) {
    console.log('  headers:', JSON.stringify(m.params.headers, null, 1));
  } else if (m.method === 'Network.responseReceived' && ids.has(m.params.requestId)) {
    console.log('  status:', m.params.response.status);
  }
};
await new Promise((r) => { ws.onopen = r; });
send('Network.enable');
send('Page.reload', { ignoreCache: true });
await new Promise((r) => setTimeout(r, Number(secs) * 1000));
ws.close();
process.exit(0);
