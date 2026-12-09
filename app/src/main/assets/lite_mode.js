/*
 * FMHY-TV · modo liviano. Se inyecta al inicio de cada documento (todos los frames), antes que los
 * scripts de la página, solo si el modo está activado (panel lateral → "Efectos").
 *
 * Conserva lo que importa (layout, imágenes, texto y colores) y apaga lo que en una TV lenta
 * cuesta cuadros sin aportar: animaciones y transiciones (terminan al instante; los eventos
 * animationend/transitionend se siguen disparando, así que los sitios que esperan por ellos
 * no se traban), scroll suave, backdrop-filter (vidrio esmerilado), sombras y will-change (cada
 * will-change crea una capa de GPU; con 2 GB de RAM pesan).
 *
 * Además, `matchMedia('(prefers-reduced-motion: reduce)')` responde que sí: las librerías que lo
 * respetan (carruseles, framer-motion con reducedMotion="user", Lottie...) se moderan solas.
 */
(function () {
  'use strict';
  if (window.__tvLite) return;
  try {
    Object.defineProperty(window, '__tvLite', { value: true, configurable: false, enumerable: false });
  } catch (e) {
    window.__tvLite = true;
  }

  var STYLE_ID = '__tvlite-style';
  var CSS =
    '*,*::before,*::after{' +
    'animation-duration:.01ms!important;animation-delay:0s!important;animation-iteration-count:1!important;' +
    'transition-duration:.01ms!important;transition-delay:0s!important;' +
    'scroll-behavior:auto!important;will-change:auto!important;box-shadow:none!important;' +
    'backdrop-filter:none!important;-webkit-backdrop-filter:none!important}' +
    'html,body{scroll-behavior:auto!important}';

  function inject() {
    if (document.getElementById(STYLE_ID)) return true;
    var root = document.head || document.documentElement;
    if (!root) return false;
    var style = document.createElement('style');
    style.id = STYLE_ID;
    style.textContent = CSS;
    root.appendChild(style);
    return true;
  }

  inject();
  // Las SPA que rehidratan el <head> pueden borrar el <style>: se repone al terminar de parsear.
  document.addEventListener('DOMContentLoaded', inject, { once: true });
  window.addEventListener('load', inject, { once: true });

  var nativeMatchMedia = window.matchMedia;
  if (typeof nativeMatchMedia === 'function' && typeof Proxy === 'function') {
    window.matchMedia = function (query) {
      var list = nativeMatchMedia.call(window, query);
      var q = String(query);
      if (!/prefers-reduced-motion/i.test(q)) return list;
      var matches = /reduce/i.test(q) && !/no-preference/i.test(q);
      try {
        return new Proxy(list, {
          get: function (target, prop) {
            if (prop === 'matches') return matches;
            var v = Reflect.get(target, prop, target);
            return typeof v === 'function' ? v.bind(target) : v;
          }
        });
      } catch (e) {
        return list;
      }
    };
  }
})();
