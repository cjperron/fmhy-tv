// Relevamiento del buscador de un sitio: qué encontraría el atajo "Buscar" de FMHY-TV.
// Uso: tv.sh cdp evalfile tools/search_probe.js
(() => {
  const WORD = /search|buscar|busca|pesquis|recherche|suche|cerca|zoek|szukaj|поиск|検索|搜索/i;
  const ICON = /search|magnif|loupe|lupa|zoom/i;
  const isText = (el) => {
    if (el.isContentEditable) return true;
    if (el.tagName === 'TEXTAREA') return true;
    return el.tagName === 'INPUT' && ['', 'text', 'search'].includes((el.getAttribute('type') || '').toLowerCase());
  };
  const visible = (el) => {
    const r = el.getBoundingClientRect();
    if (r.width < 4 || r.height < 4) return false;
    const cs = getComputedStyle(el);
    return cs.visibility !== 'hidden' && cs.display !== 'none' && parseFloat(cs.opacity) > 0.05 &&
      (!el.checkVisibility || el.checkVisibility({ checkOpacity: true, checkVisibilityCSS: true }));
  };
  const attrs = (el) => [el.getAttribute('name'), el.id, el.getAttribute('placeholder'), el.getAttribute('aria-label'),
    el.getAttribute('title'), typeof el.className === 'string' ? el.className : ''].filter(Boolean).join(' ');
  const inputs = [...document.querySelectorAll('input,textarea,[contenteditable="true"]')].filter(isText).map((el) => {
    const form = el.closest('form');
    let s = 0;
    if ((el.getAttribute('type') || '').toLowerCase() === 'search') s += 5;
    if (WORD.test(attrs(el))) s += 4;
    if (/^(q|s|query|keyword|keywords|k|term|search|title)$/i.test(el.getAttribute('name') || '')) s += 3;
    if (el.closest('[role=search]')) s += 3;
    if (form && WORD.test((form.getAttribute('action') || '') + ' ' + form.id + ' ' + (typeof form.className === 'string' ? form.className : ''))) s += 3;
    return { s, vis: visible(el), attrs: attrs(el).slice(0, 80), form: form ? { action: form.getAttribute('action'), method: form.method, name: el.getAttribute('name') } : null };
  }).filter((i) => i.s > 0);
  const toggles = [...document.querySelectorAll('button,a[href],[role=button],[onclick],[aria-label],[title]')].map((el) => {
    const icon = [...el.querySelectorAll('svg,i,span,use,img')].slice(0, 4).map((c) =>
      [typeof c.className === 'string' ? c.className : (c.className && c.className.baseVal) || '', c.getAttribute('href') || c.getAttribute('xlink:href') || '', c.getAttribute('data-icon') || '', c.getAttribute('alt') || ''].join(' ')).join(' ');
    const label = [el.getAttribute('aria-label'), el.getAttribute('title'), (el.textContent || '').trim().slice(0, 30), el.id, typeof el.className === 'string' ? el.className : ''].join(' ');
    const href = el.getAttribute('href') || '';
    let s = 0;
    if (WORD.test(label)) s += 3;
    if (ICON.test(icon)) s += 3;
    if (/\/search\b|[?&](s|q|query|keyword)=/i.test(href)) s += 3;
    if (el.closest('form') && el.closest('form').querySelector('input')) s -= 2; // botón submit de un form
    return { s, vis: visible(el), tag: el.tagName.toLowerCase(), label: label.replace(/\s+/g, ' ').slice(0, 70), href: href.slice(0, 60), icon: icon.replace(/\s+/g, ' ').slice(0, 60) };
  }).filter((t) => t.s >= 3);
  const opensearch = document.querySelector('link[rel=search]');
  return JSON.stringify({
    url: location.href.slice(0, 60),
    inputs: inputs.sort((a, b) => b.s - a.s).slice(0, 4),
    toggles: toggles.sort((a, b) => (b.vis - a.vis) || (b.s - a.s)).slice(0, 4),
    opensearch: opensearch ? opensearch.getAttribute('href') : null
  });
})()
