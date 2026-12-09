// Perfil de CPU (muestreo) de la página abierta en el WebView, agregado por función.
// Uso: node profile.mjs idle [segundos]        -> la página quieta (animaciones, timers, carruseles)
//      node profile.mjs keys "down down right"  -> __tvNav.move() de cada tecla (900 ms entre teclas)
// Requiere `tv.sh fwd`. Imprime el tiempo propio por función y por script, sin freno de CPU.
const PORT = process.env.CDP_PORT || 9222;
const [, , mode = 'idle', arg] = process.argv;
const targets = await (await fetch(`http://127.0.0.1:${PORT}/json`)).json();
const page = targets.find((t) => t.type === 'page' && t.webSocketDebuggerUrl && !t.url.startsWith('about:blank'));
const ws = new WebSocket(page.webSocketDebuggerUrl);
let id = 0;
const pending = new Map();
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
const send = (method, params = {}) => new Promise((res) => { const i = ++id; pending.set(i, res); ws.send(JSON.stringify({ id: i, method, params })); });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
await new Promise((r) => { ws.onopen = r; });
await send('Profiler.enable');
await send('Profiler.setSamplingInterval', { interval: 200 });
await send('Profiler.start');
const t0 = Date.now();
if (mode === 'keys') {
  for (const k of (arg || 'down down right right down left up').split(/\s+/)) {
    await send('Runtime.evaluate', { expression: `__tvNav.move('${k}')` });
    await sleep(900);
  }
} else {
  await sleep(Number(arg || 5) * 1000);
}
const { profile } = (await send('Profiler.stop')).result;
const wall = Date.now() - t0;
const byId = new Map(profile.nodes.map((n) => [n.id, n]));
const self = new Map();
const dt = profile.timeDeltas;
for (let i = 0; i < profile.samples.length; i++) self.set(profile.samples[i], (self.get(profile.samples[i]) || 0) + (dt[i] || 0));
const fn = new Map(), file = new Map();
let total = 0;
for (const [nid, us] of self) {
  const cf = byId.get(nid).callFrame;
  if (cf.functionName === '(idle)' || cf.functionName === '(program)') continue;
  total += us;
  const short = cf.url ? cf.url.replace(/^https?:\/\//, '').slice(0, 60) : '(nativo/inyectado)';
  const key = `${cf.functionName || '(anónima)'}  ${short}:${cf.lineNumber + 1}`;
  fn.set(key, (fn.get(key) || 0) + us);
  file.set(short, (file.get(short) || 0) + us);
}
const ms = (us) => (us / 1000).toFixed(1).padStart(7);
console.log(`ventana ${wall} ms · JS + nativo atribuible ${ms(total)} ms`);
console.log('--- por script');
[...file].sort((a, b) => b[1] - a[1]).slice(0, 8).forEach(([k, v]) => console.log(`${ms(v)}  ${k}`));
console.log('--- por función');
[...fn].sort((a, b) => b[1] - a[1]).slice(0, 22).forEach(([k, v]) => console.log(`${ms(v)}  ${k}`));
ws.close();
process.exit(0);
