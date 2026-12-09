// Relevamiento de estructura de una página para la navegación espacial. Devuelve un JSON compacto.
(() => {
  const INTERACTIVE = 'a[href],area[href],button,input:not([type="hidden"]),select,textarea,summary,video,iframe,label[for],[contenteditable=""],[contenteditable="true"],[role="button"],[role="link"],[role="menuitem"],[role="tab"],[role="option"],[onclick],[tabindex]:not([tabindex="-1"])';
  const vw = innerWidth, vh = innerHeight;
  const all = document.getElementsByTagName('*');
  const fw = [];
  if (window.__NEXT_DATA__ || document.querySelector('script[src*="/_next/"]')) fw.push('next');
  if (window.__NUXT__ || window.$nuxt || document.querySelector('script[src*="/_nuxt/"]')) fw.push('nuxt');
  if (document.querySelector('[data-reactroot],#__next') || [...document.querySelectorAll('body *')].slice(0, 300).some(e => Object.keys(e).some(k => k.startsWith('__react')))) fw.push('react');
  if (document.querySelector('[data-v-app]') || [...document.querySelectorAll('body *')].slice(0, 300).some(e => e.__vue__ || e.__vue_app__ || e._vnode)) fw.push('vue');
  if (document.querySelector('[class*="svelte-"]')) fw.push('svelte');
  if (document.querySelector('astro-island')) fw.push('astro');
  if (document.querySelector('[ng-version],[_ngcontent]') || document.querySelector('*[class^="ng-"]')) fw.push('angular');
  if (document.querySelector('link[href*="wp-content"],script[src*="wp-content"]')) fw.push('wordpress');
  if (window.jQuery) fw.push('jquery');
  if (document.querySelector('script[src*="/assets/index-"]')) fw.push('vite');

  const carousels = new Set();
  ['swiper', 'slick', 'owl-carousel', 'embla', 'splide', 'glide', 'flickity', 'keen-slider', 'carousel'].forEach((c) => {
    if (document.querySelector(`[class*="${c}"]`)) carousels.add(c);
  });
  let hScrollers = 0, shadowRoots = 0;
  for (let i = 0; i < all.length && i < 8000; i++) {
    const e = all[i];
    if (e.shadowRoot) shadowRoots++;
    if (e.scrollWidth > e.clientWidth + 20 && e.clientWidth > 200) {
      const ox = getComputedStyle(e).overflowX;
      if (/(auto|scroll)/.test(ox)) hScrollers++;
    }
  }

  // ¿Qué es lo clicable en las "tarjetas"? Imágenes grandes y a qué ancestro clicable pertenecen.
  const kinds = {};
  const orphans = [];
  let imgs = 0;
  const media = [...document.querySelectorAll('img, picture, [style*="background-image"]')];
  for (const m of media) {
    const r = m.getBoundingClientRect();
    if (r.width < 60 || r.height < 60 || r.bottom < -vh || r.top > vh * 3) continue;
    imgs++;
    const exp = m.closest(INTERACTIVE);
    let kind = null;
    if (exp) kind = exp.tagName.toLowerCase() + (exp.getAttribute('role') ? `[role=${exp.getAttribute('role')}]` : '') + (exp.hasAttribute('onclick') ? '[onclick]' : '');
    else {
      for (let n = m, d = 0; n && n !== document.body && d < 8; n = n.parentElement, d++) {
        if (getComputedStyle(n).cursor === 'pointer') { kind = 'pointer:' + n.tagName.toLowerCase(); break; }
      }
    }
    if (kind) kinds[kind] = (kinds[kind] || 0) + 1;
    else if (orphans.length < 4) {
      const p = m.parentElement;
      orphans.push(`${m.tagName.toLowerCase()} in ${p ? p.tagName.toLowerCase() + '.' + String(p.className).trim().split(/\s+/).slice(0, 2).join('.') : '?'} ${Math.round(r.width)}x${Math.round(r.height)}`);
    }
  }
  const orphanCount = imgs - Object.values(kinds).reduce((a, b) => a + b, 0);

  const iframes = [...document.querySelectorAll('iframe')].map((f) => {
    const r = f.getBoundingClientRect();
    let host = ''; try { host = new URL(f.src, location.href).host; } catch (e) { /* */ }
    return `${host || '(srcdoc/blank)'} ${Math.round(r.width)}x${Math.round(r.height)}`;
  }).slice(0, 6);
  const search = !!document.querySelector('input[type="search"], input[placeholder*="earch" i], input[name*="search" i], input[placeholder*="busca" i]');
  const searchLink = !!document.querySelector('a[href*="search"], button[aria-label*="earch" i]');
  const focusStyle = document.getElementById('__tvnav-style') ? 'ok' : 'missing';
  let nav = null; try { nav = JSON.parse(window.__tvNav.debug()); } catch (e) { nav = 'missing'; }
  return JSON.stringify({
    url: location.href.slice(0, 80), title: document.title.slice(0, 40), vw, vh, elements: all.length,
    fw, carousels: [...carousels], hScrollers, shadowRoots, iframes, search, searchLink, focusStyle, nav,
    imgs, imgClickable: kinds, orphanImgs: orphanCount, orphanSamples: orphans,
    anchors: document.querySelectorAll('a[href]').length, buttons: document.querySelectorAll('button').length,
    roleButtons: document.querySelectorAll('[role=button]').length, tabindex: document.querySelectorAll('[tabindex]:not([tabindex="-1"])').length
  });
})()
