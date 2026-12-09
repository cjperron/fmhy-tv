// Qué se mueve en la página quieta: animaciones CSS/WAAPI activas, videos reproduciéndose, iframes.
(() => {
  const anims = document.getAnimations();
  const kinds = {};
  anims.forEach((a) => {
    const t = a.effect && a.effect.target;
    const name = a.animationName || a.transitionProperty || (a.constructor && a.constructor.name);
    const k = `${a.constructor.name}:${name}:${a.playState}`;
    kinds[k] = (kinds[k] || 0) + 1;
  });
  const vids = [...document.querySelectorAll('video')].map((v) => ({ playing: !v.paused, muted: v.muted, w: v.clientWidth, src: (v.currentSrc || '').slice(0, 60) }));
  const frames = [...document.querySelectorAll('iframe')].map((f) => `${f.clientWidth}x${f.clientHeight} ${(f.src || '').slice(0, 70)}`);
  let blur = 0, backdrop = 0, willChange = 0, shadows = 0;
  const all = document.body.getElementsByTagName('*');
  for (let i = 0; i < all.length; i++) {
    const cs = getComputedStyle(all[i]);
    if (cs.filter.includes('blur')) blur++;
    if (cs.backdropFilter && cs.backdropFilter !== 'none') backdrop++;
    if (cs.willChange !== 'auto') willChange++;
    if (cs.boxShadow !== 'none') shadows++;
  }
  return JSON.stringify({ anims: anims.length, kinds, vids, frames, blur, backdrop, willChange, shadows, nodes: all.length });
})()
