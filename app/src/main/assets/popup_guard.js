/*
 * FMHY-TV · popup_guard.js
 * Se inyecta antes que cualquier script de la página (en todos los frames). Complementa al bloqueo
 * nativo (setSupportMultipleWindows(false) + shouldOverrideUrlLoading) neutralizando las APIs que
 * usan los pop-unders.
 */
(() => {
  'use strict';
  if (window.__tvPopupGuard) return;
  try { Object.defineProperty(window, '__tvPopupGuard', { value: true }); } catch (e) { window.__tvPopupGuard = true; }

  /*
   * window.open: no abre nada, pero devuelve una ventana FALSA inerte en vez de null. Las librerías
   * de pop-unders de los embeds detectan "sandbox" con `window.open('about:blank') === null` y
   * reemplazan el reproductor por "Remove sandbox attributes on the iframe tag"; otras insisten o
   * piden "desactiva tu bloqueador de pop-ups". Con un objeto que parece una ventana (se puede
   * cerrar, enfocar, cambiar su location...) creen que el pop-up salió y siguen de largo.
   */
  const noop = function () {};
  const fakeWindow = function () {
    let closed = false;
    const loc = {
      href: 'about:blank', protocol: 'about:', host: '', hostname: '', pathname: 'blank', search: '', hash: '',
      assign: noop, replace: noop, reload: noop, toString: () => 'about:blank'
    };
    const doc = {
      readyState: 'complete', body: null, head: null, documentElement: null, title: '', cookie: '',
      write: noop, writeln: noop, open: noop, close: noop, addEventListener: noop, removeEventListener: noop,
      createElement: (t) => document.createElement(t), querySelector: () => null, querySelectorAll: () => [],
      getElementById: () => null
    };
    const w = {
      get closed() { return closed; },
      close() { closed = true; },
      focus: noop, blur: noop, postMessage: noop, print: noop, stop: noop,
      moveTo: noop, moveBy: noop, resizeTo: noop, resizeBy: noop, scrollTo: noop, scrollBy: noop,
      addEventListener: noop, removeEventListener: noop, dispatchEvent: () => true,
      setTimeout: (f, ms) => window.setTimeout(f, ms), clearTimeout: (id) => window.clearTimeout(id),
      opener: window, name: '', length: 0, frames: [], document: doc,
      innerWidth: 0, innerHeight: 0, outerWidth: 0, outerHeight: 0, screenX: 0, screenY: 0
    };
    Object.defineProperty(w, 'location', { get: () => loc, set: noop });
    w.window = w; w.self = w; w.top = w; w.parent = w;
    return w;
  };
  const blockedOpen = function open() { return fakeWindow(); };
  try { Object.defineProperty(blockedOpen, 'toString', { value: () => 'function open() { [native code] }' }); } catch (e) { /* noop */ }
  try {
    Object.defineProperty(window, 'open', { value: blockedOpen, writable: false, configurable: false });
  } catch (e) {
    try { window.open = blockedOpen; } catch (e2) { /* noop */ }
  }

  // Diálogos "¿Seguro que quieres salir?" usados para retener al usuario en páginas de anuncios.
  window.addEventListener('beforeunload', (e) => { e.stopImmediatePropagation(); }, true);

  // Notificaciones push: muchos sitios piden permiso para spamear anuncios.
  try {
    if (window.Notification) {
      Object.defineProperty(Notification, 'permission', { get: () => 'denied' });
      Notification.requestPermission = () => Promise.resolve('denied');
    }
  } catch (e) { /* noop */ }
})();
