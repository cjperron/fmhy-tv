// Cliente CDP mínimo para inspeccionar el WebView de FMHY-TV vía `adb forward tcp:9222 ...`.
// Uso:
//   node cdp.mjs targets
//   node cdp.mjs eval '<expresión JS>' [--frame <substring de URL>]
//   node cdp.mjs evalfile <archivo.js> [--frame <substring>]
//   node cdp.mjs frames
import { readFileSync } from 'node:fs';

const PORT = process.env.CDP_PORT || 9222;
const [, , cmd, arg, ...rest] = process.argv;
const frameIdx = rest.indexOf('--frame');
const frameFilter = frameIdx >= 0 ? rest[frameIdx + 1] : null;

const targets = await (await fetch(`http://127.0.0.1:${PORT}/json`)).json();
if (cmd === 'targets') {
  console.log(JSON.stringify(targets.map(t => ({ type: t.type, url: t.url, title: t.title })), null, 1));
  process.exit(0);
}
const page = targets.find(t => t.type === 'page' && t.webSocketDebuggerUrl && !t.url.startsWith('about:blank')) || targets.find(t => t.type === 'page');
if (!page) { console.error('sin página'); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
let id = 0;
const pending = new Map();
const contexts = [];
ws.onmessage = (ev) => {
  const msg = JSON.parse(ev.data);
  if (msg.id && pending.has(msg.id)) { pending.get(msg.id)(msg); pending.delete(msg.id); }
  else if (msg.method === 'Runtime.executionContextCreated') contexts.push(msg.params.context);
};
const send = (method, params = {}) => new Promise((res) => { const i = ++id; pending.set(i, res); ws.send(JSON.stringify({ id: i, method, params })); });
await new Promise((r) => { ws.onopen = r; });

await send('Runtime.enable');
await new Promise((r) => setTimeout(r, 300));
const tree = (await send('Page.getFrameTree')).result?.frameTree;
const flat = [];
(function walk(n, d) { if (!n) return; flat.push({ id: n.frame.id, url: n.frame.url, depth: d }); (n.childFrames || []).forEach(c => walk(c, d + 1)); })(tree, 0);

if (cmd === 'frames') {
  console.log(flat.map(f => '  '.repeat(f.depth) + f.url).join('\n'));
  ws.close(); process.exit(0);
}

const expr = cmd === 'evalfile' ? readFileSync(arg, 'utf8') : arg;
let contextId;
if (frameFilter) {
  const frame = flat.find(f => f.url.includes(frameFilter));
  if (!frame) { console.error('frame no encontrado:', frameFilter, '\n', flat.map(f => f.url).join('\n')); process.exit(1); }
  const ctx = contexts.find(c => c.auxData?.frameId === frame.id && c.auxData?.isDefault);
  if (!ctx) { console.error('sin contexto JS para', frame.url); process.exit(1); }
  contextId = ctx.id;
}
const res = await send('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true, contextId });
if (res.result?.exceptionDetails) console.error('EXC:', JSON.stringify(res.result.exceptionDetails).slice(0, 800));
const v = res.result?.result?.value;
console.log(typeof v === 'string' ? v : JSON.stringify(v, null, 1));
ws.close();
process.exit(0);
