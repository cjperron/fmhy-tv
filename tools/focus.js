// Describe el elemento con foco de la navegación espacial (clase __tvnav-focus).
(() => { const el = document.querySelector('.__tvnav-focus'); if (!el) return 'sin foco';
  const r = el.getBoundingClientRect();
  const label = (el.getAttribute('aria-label') || el.textContent || el.getAttribute('alt') || el.getAttribute('href') || '').trim().replace(/\s+/g,' ').slice(0,50);
  return `${el.tagName.toLowerCase()}${el.className && typeof el.className==='string' ? '.'+el.className.split(' ').filter(c=>!c.startsWith('__tv')).slice(0,2).join('.') : ''} "${label}" @${Math.round(r.left)},${Math.round(r.top)} ${Math.round(r.width)}x${Math.round(r.height)} scrollY=${Math.round(scrollY)}`; })()
