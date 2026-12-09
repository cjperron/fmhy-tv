// Mide la performance de la página abierta en el WebView de FMHY-TV con la CPU frenada (por defecto
// 8x, del orden de un Chromecast con Google TV frente a una PC de escritorio).
//
// Uso: node perf.mjs [--rate 8] [--reload | --cold] [--idle 8] [--keys "down down right up"]
//   --reload  recarga con caché (visita repetida) y mide carga · --cold  recarga sin caché (primera visita)
//   --idle    segundos midiendo cuánto CPU gasta la página sin tocar nada (animaciones, timers)
//   --keys    teclas a medir: tiempo de JS de cada __tvNav.move()
// Requiere `tv.sh fwd` (puerto 9222).
const PORT = process.env.CDP_PORT || 9222;
const args = process.argv.slice(2);
const opt = (name, def) => { const i = args.indexOf(name); return i >= 0 ? args[i + 1] : def; };
const has = (name) => args.includes(name);
const rate = Number(opt('--rate', '8'));
const idleSecs = Number(opt('--idle', '8'));
const keys = opt('--keys', 'down down right right down left up').split(/\s+/).filter(Boolean);

const targets = await (await fetch(`http://127.0.0.1:${PORT}/json`)).json();
const page = targets.find((t) => t.type === 'page' && t.webSocketDebuggerUrl && !t.url.startsWith('about:blank'));
if (!page) { console.error('sin página'); process.exit(1); }
const ws = new WebSocket(page.webSocketDebuggerUrl);
let id = 0;
const pending = new Map();
const waiters = [];
ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); return; }
  for (let i = waiters.length - 1; i >= 0; i--) if (waiters[i].method === m.method) { waiters[i].resolve(m); waiters.splice(i, 1); }
};
const send = (method, params = {}) => new Promise((res) => { const i = ++id; pending.set(i, res); ws.send(JSON.stringify({ id: i, method, params })); });
const once = (method, ms) => new Promise((resolve) => { waiters.push({ method, resolve }); setTimeout(() => resolve(null), ms); });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const evaluate = async (expression) => (await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true })).result?.result?.value;
const metrics = async () => Object.fromEntries((await send('Performance.getMetrics')).result.metrics.map((x) => [x.name, x.value]));
await new Promise((r) => { ws.onopen = r; });

await send('Runtime.enable');
await send('Page.enable');
await send('Performance.enable');
await send('Emulation.setCPUThrottlingRate', { rate });
const out = { url: page.url.slice(0, 80), rate };

if (has('--reload') || has('--cold')) {
  if (has('--cold')) { await send('Network.enable'); await send('Network.clearBrowserCache'); }
  const t0 = Date.now();
  const loaded = once('Page.loadEventFired', 120000);
  await send('Page.reload', { ignoreCache: has('--cold') });
  // En paralelo: hasta que la navegación espacial puso el foco inicial (la página es usable con el control).
  let focusS = null, stop = false;
  const poll = (async () => {
    await sleep(400);
    while (!stop && Date.now() - t0 < 120000) {
      const cur = await evaluate('(() => { try { return JSON.parse(__tvNav.debug()).current; } catch (e) { return null; } })()');
      if (cur) { focusS = +((Date.now() - t0) / 1000).toFixed(1); return; }
      await sleep(400);
    }
  })();
  const ev = await loaded;
  out.loadS = ev ? +((Date.now() - t0) / 1000).toFixed(1) : '>120';
  await Promise.race([poll, sleep(15000)]);
  stop = true;
  out.focusS = focusS;
  Object.assign(out, await evaluate(`(() => {
    const fcp = performance.getEntriesByName('first-contentful-paint')[0];
    const res = performance.getEntriesByType('resource');
    return { fcpS: fcp ? +(fcp.startTime / 1000).toFixed(1) : null, requests: res.length,
             kB: Math.round(res.reduce((a, r) => a + (r.transferSize || 0), 0) / 1024) };
  })()`));
  await sleep(3000);
}

// CPU de la página quieta: fracción del hilo principal ocupada (tiempo ya escalado por el freno).
const m1 = await metrics();
await sleep(idleSecs * 1000);
const m2 = await metrics();
const span = m2.Timestamp - m1.Timestamp;
const pct = (k) => +((100 * (m2[k] - m1[k])) / span).toFixed(1);
out.idle = { busyPct: pct('TaskDuration'), scriptPct: pct('ScriptDuration'), stylePct: pct('RecalcStyleDuration'), layoutPct: pct('LayoutDuration'), nodes: m2.Nodes };

// Costo de JS de cada tecla (escaneo + elección + scroll), con pausa entre teclas.
const cost = [];
for (const k of keys) {
  const r = await evaluate(`(() => { const t = performance.now(); let res; try { res = __tvNav.move('${k}'); } catch (e) { res = 'ERR ' + e.message; } return [res, Math.round(performance.now() - t)]; })()`);
  cost.push(r ? r[1] : null);
  await sleep(900);
}
out.keyMs = cost;
const sorted = cost.filter((x) => x != null).sort((a, b) => a - b);
out.keyMedianMs = sorted.length ? sorted[Math.floor(sorted.length / 2)] : null;
out.candidates = await evaluate('(() => { try { return JSON.parse(__tvNav.debug()).candidates; } catch (e) { return null; } })()');

await send('Emulation.setCPUThrottlingRate', { rate: 1 });
console.log(JSON.stringify(out));
ws.close();
process.exit(0);
