/*
 * FMHY-TV · spatial_nav.js
 * Motor de navegación espacial por D-pad para páginas web arbitrarias.
 *
 * API (frame superior, la invoca Kotlin vía evaluateJavascript):
 *   window.__tvNav.move('up'|'down'|'left'|'right')  -> mueve el foco
 *   window.__tvNav.click()                            -> activa el elemento enfocado
 *   window.__tvNav.tap()                              -> toque nativo en el elemento (OK mantenido)
 *   window.__tvNav.back()                             -> true si consumió ATRÁS (salir de iframe, fullscreen)
 *   window.__tvNav.pauseMedia()                       -> pausa <video>/<audio> en todos los frames y los
 *                                                        mantiene pausados (autoplay incluido) hasta el
 *                                                        próximo click()/tap() o releaseMedia()
 *
 * Diseño:
 * - Idempotente: se inyecta al inicio del documento en TODOS los frames (addDocumentStartJavaScript)
 *   y de respaldo en onPageFinished (frame superior).
 * - Re-escanea el DOM cuando hay mutaciones, scroll o resize (bandera "dirty"), así que funciona con
 *   scroll infinito, SPAs y contenido cargado dinámicamente. Si no hay candidato en una dirección,
 *   hace scroll y reintenta cuando la página termina de cargar lo nuevo.
 * - Iframes: si el iframe también corre este script (anunció 'ready' por postMessage), OK "entra"
 *   y las teclas se reenvían; al llegar al borde se devuelve el control al padre. Si no responde,
 *   se pide a Kotlin un toque nativo en el centro del iframe.
 */
(() => {
  'use strict';
  if (window.__tvNav && window.__tvNav.version) return;

  const VERSION = 6;
  const IS_TOP = (() => { try { return window.top === window.self; } catch (e) { return false; } })();
  const MSG_KEY = '__tvNav';
  const FOCUS_CLASS = '__tvnav-focus';
  const WITHIN_CLASS = '__tvnav-within';
  const CURSOR_CLASS = '__tvnav-cursor'; // en <html> mientras el cursor nativo está activo
  const FOCUS_AT_RADIUS = 160;           // px CSS: al salir del cursor, distancia máxima para enfocar
  const STYLE_ID = '__tvnav-style';
  const DIRS = ['up', 'down', 'left', 'right'];

  const INTERACTIVE = [
    'a[href]', 'area[href]', 'button', 'input:not([type="hidden"])', 'select', 'textarea', 'summary',
    'video', 'iframe', 'label[for]', '[contenteditable=""]', '[contenteditable="true"]',
    '[role="button"]', '[role="link"]', '[role="menuitem"]', '[role="tab"]', '[role="option"]',
    '[role="checkbox"]', '[role="radio"]', '[role="switch"]', '[role="treeitem"]',
    '[onclick]', '[tabindex]:not([tabindex="-1"])'
  ].join(',');

  /* Contenedores que pueden ser "clicables" solo por CSS (cursor: pointer + listener JS). */
  const HEURISTIC_TAGS = new Set([
    'DIV', 'SPAN', 'LI', 'IMG', 'SVG', 'I', 'FIGURE', 'ARTICLE', 'SECTION', 'P', 'TD', 'TR',
    'H1', 'H2', 'H3', 'H4', 'PICTURE'
  ]);
  const TEXT_INPUT_TYPES = new Set(['', 'text', 'search', 'email', 'url', 'tel', 'password', 'number']);

  const MIN_SIZE = 8;          // px: elementos interactivos explícitos (descarta barritas de carrusel de 4 px)
  const HEURISTIC_MIN = 20;    // px: heurística cursor:pointer (> 20x20 según especificación)
  const MAX_SCAN = 8000;       // tope de elementos analizados por escaneo
  const CACHE_MS = 3000;       // validez de la lista si el DOM no cambió (la heurística depende del estilo)
  const NEAR_SCREENS = 3;      // candidatos a más de 3 pantallas: nunca se eligen directo (antes se hace scroll)
  const ACK_TIMEOUT = 800;     // ms para que un iframe confirme una tecla reenviada
  const FAR_FACTOR = 0.8;      // si el siguiente objetivo está a > 0.8 pantallas, primero scroll
  const WAKE_IDLE_MS = 2500;   // tras este tiempo sin teclas, los controles del reproductor pueden estar ocultos
  const WAKE_DELAY_MS = 250;   // espera a que el reproductor vuelva a montar sus controles
  const ROUTE_CHECKS = [300, 900, 1800, 3500]; // ms tras un cambio de ruta SPA
  const AUTOFOCUS_AT = [700, 1500, 3000, 6000, 10000]; // reintentos del foco inicial (contenido que llega tarde)
  /* Botones flotantes que en TV sobran: ARRIBA ya lleva al principio. */
  const USELESS_LABEL = /^\W*(back to top|scroll to top|go to top|to top|volver arriba|ir arriba)\W*$/i;
  const FIXED_PENALTY = 0.35;  // fracción de pantalla que "cuesta" saltar del contenido a una capa fija
  const MODAL_SEL = 'dialog[open],[role="dialog"],[role="alertdialog"],[aria-modal="true"]';
  /*
   * Verificaciones "soy humano" (Cloudflare Turnstile, reCAPTCHA, hCaptcha): el checkbox vive en un
   * iframe cross-origin, a veces dentro de un shadow root CERRADO, así que el escaneo no lo ve. Se
   * expone el contenedor del widget como candidato para que el USUARIO pueda enfocarlo y pulsar OK,
   * lo que genera un toque nativo sobre el checkbox (~30 px desde el borde izquierdo del widget).
   */
  const CAPTCHA_FRAME = /challenges\.cloudflare\.com|\/recaptcha\/|hcaptcha\.com/;
  const CAPTCHA_INPUT = 'input[name="cf-turnstile-response"],textarea[name="g-recaptcha-response"],textarea[name="h-captcha-response"]';
  const CAPTCHA_BOX_X = 30;

  /* Botón principal de una ficha/película: "Play", "Watch now", "Ver ahora"... (la frase casi entera). */
  const PLAY_EXACT = /^\W{0,3}(play|play now|play movie|play episode|watch|watch now|watch movie|watch free|watch online|start watching|resume|stream|stream now|ver|ver ahora|ver pel[ií]cula|reproducir|assistir|regarder|abspielen|jetzt ansehen)\W{0,3}$/i;
  /* "Play Clayface", "PlayClayface", "Watch now: Dune"... pero no "Watch history" ni "Play trailer". */
  const PLAY_TITLE = /^(?:play|Play|PLAY)(?:[\s:\-–]|[A-Z])/;            // sensible a mayúsculas a propósito
  const PLAY_PREFIX = /^(?:watch now|reproducir|ver ahora)\b/i;
  const NOT_PLAY = /trailer|teaser|clip|history|list|later|party|together|historial|lista/i;
  /* Flechas de carrusel: con D-pad sobran (se recorre el carrusel directamente). */
  const ARROW_LABEL = /^\W*(previous|prev|next|anterior|siguiente)\b|\b(scroll|slide|go) (left|right)\b/i;
  const ARROW_CLASS = /(swiper-button|slick-(prev|next|arrow)|carousel-control|owl-(prev|next)|splide__arrow|embla__(prev|next)|swiper-nav)/;

  const state = {
    current: null,        // elemento enfocado en ESTE frame
    lastPageRect: null,   // rect (coordenadas de página) del último foco, por si el nodo desaparece
    focusAt: 0,
    scrolledAway: false,  // hicimos scroll sin mover el foco
    entered: false,       // (iframes) el padre nos cedió el control
    cursor: false,        // modo cursor: sin anillo y sin reenfocar por cuenta propia
    delegate: null,       // { frame, win, entering } iframe hijo que controla las teclas
    readyFrames: [],      // ventanas hijas que corren este script
    ackTimer: 0,
    retryTimer: 0,
    cache: null,
    heuristic: new WeakSet(),
    cacheAt: 0,
    cacheScrollY: 0,      // scroll al escanear: la heurística solo mira cerca del viewport
    captcha: new WeakSet(),
    dirty: true,
    pageKey: '',          // ruta (pathname+search) actual, para detectar navegación SPA
    rectKey: '',          // ruta en la que se tomó lastPageRect
    holdMedia: false,     // mantener <video>/<audio> pausados (mientras corre el reproductor nativo)
    wokeAt: 0,            // último mousemove sintético sobre un reproductor
    autoFocused: false,   // el foco actual lo puso autoFocus (el usuario aún no tocó nada)
    fixedCache: new WeakMap(),
    modal: null,          // modal/diálogo abierto que atrapa la navegación
    modalBackAt: 0,
    modalBackEl: null,
    healTimer: 0,
    focusInModal: false   // el foco actual está dentro de un modal (si el modal se cierra, se re-elige)
  };

  // ---------------------------------------------------------------------------------------------
  // Utilidades
  // ---------------------------------------------------------------------------------------------

  function ensureStyle() {
    if (document.getElementById(STYLE_ID)) return;
    const root = document.head || document.documentElement;
    if (!root) return;
    const style = document.createElement('style');
    style.id = STYLE_ID;
    style.textContent =
      '.' + FOCUS_CLASS + '{outline:4px solid #00E5FF !important;outline-offset:2px !important;z-index:999999;' +
      'box-shadow:0 0 0 7px rgba(0,229,255,.28) !important;}' +
      'iframe.' + FOCUS_CLASS + ',video.' + FOCUS_CLASS + '{outline-offset:-4px !important;}' +
      '.' + WITHIN_CLASS + '{outline:2px dashed rgba(0,229,255,.6) !important;outline-offset:-2px !important;}' +
      'html.' + CURSOR_CLASS + ' .' + FOCUS_CLASS + ',html.' + CURSOR_CLASS + ' .' + WITHIN_CLASS +
      '{outline:none !important;box-shadow:none !important;}';
    root.appendChild(style);
  }

  function tagOf(el) { return (el.tagName || '').toUpperCase(); }

  /* Con el modo liviano (lite_mode.js) el scroll es instantáneo: en una TV lenta, el suave son decenas de cuadros. */
  function scrollBehavior() { return window.__tvLite ? 'instant' : 'smooth'; }

  function toPage(r) {
    return { left: r.left + scrollX, top: r.top + scrollY, right: r.right + scrollX, bottom: r.bottom + scrollY };
  }

  function toViewport(p) {
    const left = p.left - scrollX, top = p.top - scrollY, right = p.right - scrollX, bottom = p.bottom - scrollY;
    return { left, top, right, bottom, width: right - left, height: bottom - top };
  }

  function intersectsViewport(r) {
    return r.bottom > 0 && r.top < innerHeight && r.right > 0 && r.left < innerWidth;
  }

  function pageKey() { return location.pathname + location.search; }

  function labelOf(el) {
    const t = el.getAttribute('aria-label') || el.getAttribute('title') || (el.innerText || el.textContent || '');
    return t.trim().replace(/\s+/g, ' ').slice(0, 40);
  }

  function isPlayCta(el) {
    const label = labelOf(el);
    if (label && !NOT_PLAY.test(label) && (PLAY_EXACT.test(label) || PLAY_TITLE.test(label.replace(/^\W+/, '')) || PLAY_PREFIX.test(label.replace(/^\W+/, '')))) return true;
    if (NOT_PLAY.test(label)) return false;
    const cls = (typeof el.className === 'string' ? el.className : '') + ' ' + (el.id || '');
    return cls.split(/[\s_-]+/).some((t) => /^play(btn|button|now)?$/i.test(t));
  }

  /* Un reproductor "de verdad": los trailers de fondo van en silencio y sin controles. */
  function isPlayerVideo(v) { return !v.muted || v.controls; }

  function bigVideo() {
    const vids = document.getElementsByTagName('video');
    const va = innerWidth * innerHeight;
    for (let i = 0; i < vids.length; i++) {
      const r = vids[i].getBoundingClientRect();
      if (r.width * r.height > va * 0.3 && intersectsViewport(r) && isPlayerVideo(vids[i])) return { v: vids[i], r };
    }
    return null;
  }

  /*
   * Los reproductores embebidos (p-stream, Plyr, Video.js, JW...) ocultan o directamente DESMONTAN
   * sus controles tras unos segundos sin mouse. Un mousemove sintético sobre el video los trae de
   * vuelta. Devuelve true si estaban probablemente ocultos (conviene esperar antes de escanear).
   */
  function wakeControls() {
    const bv = bigVideo();
    if (!bv) return false;
    const now = Date.now();
    const idle = now - state.wokeAt > WAKE_IDLE_MS;
    state.wokeAt = now;
    const x = bv.r.left + bv.r.width / 2, y = bv.r.top + bv.r.height / 2;
    const target = document.elementFromPoint(x, y) || bv.v;
    const at = { clientX: x + (idle ? 1 : 0), clientY: y };
    fire(target, 'pointermove', at);
    fire(target, 'mousemove', at);
    if (idle) state.dirty = true;
    return idle;
  }

  function isTextField(el) {
    const tag = tagOf(el);
    if (tag === 'TEXTAREA') return true;
    if (tag === 'INPUT') return TEXT_INPUT_TYPES.has((el.getAttribute('type') || '').toLowerCase());
    return !!el.isContentEditable;
  }

  function shortText(el) {
    const t = (el.textContent || '').trim();
    return t.length > 0 && t.length <= 80;
  }

  function post(win, msg) {
    if (!win) return;
    msg[MSG_KEY] = 1;
    try { win.postMessage(msg, '*'); } catch (e) { /* ventana muerta */ }
  }

  function bridge(obj) {
    try {
      const b = window.TvBridge;
      if (b && typeof b.postMessage === 'function') b.postMessage(JSON.stringify(obj));
    } catch (e) { /* sin puente */ }
  }

  function frameForWindow(win) {
    if (!win) return null;
    const frames = document.querySelectorAll('iframe,frame');
    for (let i = 0; i < frames.length; i++) {
      try { if (frames[i].contentWindow === win) return frames[i]; } catch (e) { /* noop */ }
    }
    return null;
  }

  function fire(el, type, extra) {
    const r = el.getBoundingClientRect();
    const enterLeave = /enter|leave/.test(type);
    const init = Object.assign({
      bubbles: !enterLeave, cancelable: true, composed: true, view: window,
      clientX: r.left + r.width / 2, clientY: r.top + r.height / 2, button: 0
    }, extra || {});
    try {
      const ev = type.indexOf('pointer') === 0
        ? new PointerEvent(type, Object.assign(init, { pointerId: 1, pointerType: 'mouse', isPrimary: true }))
        : new MouseEvent(type, init);
      el.dispatchEvent(ev);
    } catch (e) { /* elemento sin soporte */ }
  }

  /* Hover sintético: muchos reproductores solo muestran sus controles con mouseover/mousemove. */
  function hover(el, on) {
    const seq = on
      ? ['pointerover', 'pointerenter', 'mouseover', 'mouseenter', 'pointermove', 'mousemove']
      : ['pointerout', 'pointerleave', 'mouseout', 'mouseleave'];
    for (let i = 0; i < seq.length; i++) fire(el, seq[i]);
  }

  // ---------------------------------------------------------------------------------------------
  // Escaneo de candidatos
  // ---------------------------------------------------------------------------------------------

  function scan() {
    const now = Date.now();
    if (!state.dirty && state.cache && now - state.cacheAt < CACHE_MS &&
        Math.abs(scrollY - state.cacheScrollY) < innerHeight * 0.5) return state.cache;
    const body = document.body;
    if (!body) return [];

    const list = [];
    const seen = new Set();
    const heuristic = new WeakSet();

    const explicit = body.querySelectorAll(INTERACTIVE);
    for (let i = 0; i < explicit.length && list.length < MAX_SCAN; i++) {
      const el = explicit[i];
      if (!seen.has(el)) { seen.add(el); list.push(el); }
    }

    // Heurística: raíces de zonas con cursor:pointer cerca del viewport (acota el costo en DOMs enormes).
    const vh = innerHeight, area = innerWidth * innerHeight, margin = vh * 1.5;
    const all = body.getElementsByTagName('*');
    const limit = Math.min(all.length, MAX_SCAN * 2);
    for (let i = 0; i < limit; i++) {
      const e = all[i];
      if (seen.has(e) || !HEURISTIC_TAGS.has(tagOf(e))) continue;
      const r = e.getBoundingClientRect();
      if (r.width < HEURISTIC_MIN || r.height < HEURISTIC_MIN) continue;
      if (r.bottom < -margin || r.top > vh + margin) continue;
      if (r.width * r.height > area * 0.85) continue; // overlays de página completa (trampas de anuncios)
      const cs = getComputedStyle(e);
      if (cs.cursor !== 'pointer') continue;
      const parent = e.parentElement;
      if (parent && parent !== body && getComputedStyle(parent).cursor === 'pointer') continue; // cursor heredado
      if (e.closest(INTERACTIVE)) continue;
      if (!e.querySelector('img,svg,picture,video,canvas') && !shortText(e)) continue;
      seen.add(e);
      heuristic.add(e);
      list.push(e);
    }

    // Verificaciones: el contenedor del widget pasa a ser candidato (su iframe puede no ser visible aquí).
    const captcha = new WeakSet();
    body.querySelectorAll(CAPTCHA_INPUT).forEach((inp) => {
      const holder = inp.parentElement;
      if (!holder) return;
      for (let c = holder.firstElementChild; c; c = c.nextElementSibling) {
        if (c === inp) continue;
        const r = c.getBoundingClientRect();
        if (r.width >= 60 && r.height >= 40) {
          captcha.add(c);
          if (!seen.has(c)) { seen.add(c); list.push(c); }
          break;
        }
      }
    });
    body.querySelectorAll('iframe').forEach((f) => { if (CAPTCHA_FRAME.test(f.src || '')) captcha.add(f); });

    state.cache = list;
    state.captcha = captcha;
    state.fixedCache = new WeakMap();
    state.heuristic = heuristic;
    state.cacheAt = now;
    state.cacheScrollY = scrollY;
    state.dirty = false;
    return list;
  }

  function isUsable(el, r, min) {
    if (r.width < min || r.height < min) return false;
    if (el.disabled === true) return false;
    const tag = tagOf(el);
    if ((tag === 'IFRAME' || tag === 'FRAME') && (r.width < 60 || r.height < 40)) return false;
    if (typeof el.checkVisibility === 'function') {
      try {
        if (!el.checkVisibility({ opacityProperty: true, visibilityProperty: true, checkOpacity: true, checkVisibilityCSS: true })) return false;
      } catch (e) { /* navegador antiguo */ }
    }
    const cs = getComputedStyle(el);
    if (cs.display === 'none' || cs.visibility === 'hidden') return false;
    if (cs.pointerEvents === 'none' && tag !== 'VIDEO') return false;
    if (parseFloat(cs.opacity) < 0.05) return false;
    return true;
  }

  /* Si un candidato contiene a otro casi del mismo tamaño (<a><button>), se conserva solo el exterior. */
  function dedupeNested(items) {
    const byEl = new Map();
    for (let i = 0; i < items.length; i++) byEl.set(items[i].el, items[i]);
    return items.filter((it) => {
      const area = it.r.width * it.r.height;
      let n = it.el.parentElement;
      for (let depth = 0; n && depth < 6; depth++, n = n.parentElement) {
        const anc = byEl.get(n);
        if (anc && anc.r.width * anc.r.height <= area * 1.35) return false;
      }
      return true;
    });
  }

  function candidates() {
    const els = scan();
    const out = [];
    const vw = innerWidth, vh = innerHeight;
    const top = -vh * NEAR_SCREENS, bottom = vh * (NEAR_SCREENS + 1);
    const left = -vw * NEAR_SCREENS, right = vw * (NEAR_SCREENS + 1);
    for (let i = 0; i < els.length; i++) {
      const el = els[i];
      if (!el.isConnected) continue;
      const r = el.getBoundingClientRect();
      // Lejos del viewport: getBoundingClientRect es barato, los estilos (isUsable) no.
      if (r.bottom < top || r.top > bottom || r.right < left || r.left > right) continue;
      if (!isUsable(el, r, state.heuristic.has(el) ? HEURISTIC_MIN : MIN_SIZE)) continue;
      if (r.right + scrollX <= 0 || r.bottom + scrollY <= 0) continue; // aparcado fuera de la página (skip-links)
      if (el.closest('[inert]')) continue;
      if (USELESS_LABEL.test(el.getAttribute('aria-label') || el.getAttribute('title') || '')) continue;
      if (tagOf(el) === 'LABEL' && el.control && el.control !== el && labelRedundant(el.control)) continue;
      out.push({ el, r });
    }
    const modal = findModal(out);
    state.modal = modal;
    const pool = dropOccluded(modal ? out.filter((c) => modal.contains(c.el)) : out);
    return mergeCaptions(mergeSameHref(dropContainers(dedupeNested(pool))));
  }

  /*
   * Elementos tapados por un reproductor (p. ej. el iframe en modo "cine" encima del selector de
   * fuentes de NTV): un clic de mouse tampoco llegaría. Solo iframes/videos grandes cuentan como
   * capa (por su área VISIBLE: el riel de un carrusel es ancho pero casi todo está fuera de
   * pantalla). elementFromPoint cuesta ~1 ms por llamada en páginas pesadas, así que solo se usa con
   * los candidatos que quedan debajo de una de esas capas (hasta tres puntos por candidato).
   * Válvula: si quedaría tapado > 70 % de lo visible, no se filtra nada.
   */
  function visibleArea(q) {
    const w = Math.min(q.right, innerWidth) - Math.max(q.left, 0);
    const h = Math.min(q.bottom, innerHeight) - Math.max(q.top, 0);
    return w > 0 && h > 0 ? w * h : 0;
  }

  function dropOccluded(items) {
    const vw = innerWidth, vh = innerHeight, va = vw * vh;
    const big = [];
    const media = document.querySelectorAll('iframe,video,embed,object');
    for (let i = 0; i < media.length; i++) {
      const q = media[i].getBoundingClientRect();
      if (visibleArea(q) >= va * 0.4) big.push({ el: media[i], q });
    }
    if (!big.length) return items;
    const clampX = (x) => Math.min(Math.max(x, 0), vw - 1);
    const clampY = (y) => Math.min(Math.max(y, 0), vh - 1);
    let visible = 0;
    const hidden = new Set();
    for (let i = 0; i < items.length; i++) {
      const c = items[i], r = c.r;
      if (!intersectsViewport(r)) continue;
      visible++;
      let suspect = false;
      for (let b = 0; b < big.length && !suspect; b++) {
        const o = big[b].el, q = big[b].q;
        if (o === c.el || o.contains(c.el) || c.el.contains(o)) continue;
        suspect = q.left < r.right && q.right > r.left && q.top < r.bottom && q.bottom > r.top;
      }
      if (!suspect) continue;
      const y = clampY((r.top + r.bottom) / 2);
      let occluder = null;
      const fx = [0.5, 0.15, 0.85];
      for (let k = 0; k < fx.length; k++) {
        const h = document.elementFromPoint(clampX(r.left + r.width * fx[k]), y);
        if (!h || h === c.el || c.el.contains(h) || h.contains(c.el)) { occluder = null; break; }
        occluder = h;
      }
      if (occluder && visibleArea(occluder.getBoundingClientRect()) >= va * 0.4) hidden.add(c);
    }
    if (!hidden.size || hidden.size > visible * 0.7) return items;
    return items.filter((c) => !hidden.has(c));
  }

  const ACTION_TAGS = new Set(['A', 'BUTTON', 'INPUT', 'SELECT', 'TEXTAREA', 'IFRAME', 'VIDEO', 'SUMMARY', 'LABEL', 'AREA']);
  const ACTION_ROLE = /^(button|link|tab|menuitem|option|checkbox|radio|switch|treeitem)$/;

  /*
   * Contenedores enfocables "de cortesía" (filas con tabindex="0" para scroll accesible, regiones
   * clicables genéricas) que envuelven a varios candidatos: el D-pad debe ir a lo de adentro, no al
   * contenedor (desde el que además no se puede "entrar").
   */
  function dropContainers(items) {
    const count = new Map();
    for (let i = 0; i < items.length; i++) count.set(items[i].el, 0);
    for (let i = 0; i < items.length; i++) {
      let n = items[i].el.parentElement;
      for (let d = 0; n && d < 10; d++, n = n.parentElement) {
        const k = count.get(n);
        if (k !== undefined) count.set(n, k + 1);
      }
    }
    return items.filter((it) => {
      if (count.get(it.el) < 2) return true;
      const el = it.el;
      if (ACTION_TAGS.has(tagOf(el)) || el.hasAttribute('onclick')) return true;
      return ACTION_ROLE.test(el.getAttribute('role') || '');
    });
  }

  /*
   * Tarjetas sin enlace (div con cursor:pointer): póster clicable + título clicable debajo.
   * Si el título es un bloque de texto corto, sin imagen, pegado al póster y del mismo ancho,
   * y ambos comparten un contenedor cercano, son la misma tarjeta: queda solo el póster.
   */
  function hasImage(el) {
    const t = tagOf(el);
    return t === 'IMG' || t === 'PICTURE' || !!el.querySelector('img,picture,video,canvas,[style*="background-image"]');
  }

  function commonAncestorWithin(a, b, depth) {
    let n = a;
    for (let i = 0; n && i <= depth; i++, n = n.parentElement) {
      if (n.contains(b)) {
        let m = b, j = 0;
        while (m && m !== n && j <= depth) { m = m.parentElement; j++; }
        return m === n;
      }
    }
    return false;
  }

  function mergeCaptions(items) {
    if (items.length < 2) return items;
    const imgs = [], texts = [];
    for (let i = 0; i < items.length; i++) {
      const it = items[i];
      if (tagOf(it.el) === 'A' && it.el.getAttribute('href')) continue; // los enlaces ya los cubre mergeSameHref
      if (hasImage(it.el)) imgs.push(it);
      else if ((it.el.textContent || '').trim().length <= 120) texts.push(it);
    }
    if (!imgs.length || !texts.length) return items;
    const drop = new Set();
    for (let i = 0; i < texts.length; i++) {
      const t = texts[i], tr = t.r;
      for (let j = 0; j < imgs.length; j++) {
        const pr = imgs[j].r;
        if (pr.width * pr.height < tr.width * tr.height * 4) continue;
        const gap = tr.top - pr.bottom;
        const ox = Math.min(pr.right, tr.right) - Math.max(pr.left, tr.left);
        if (gap < -2 || gap > 24 || ox < Math.min(pr.width, tr.width) * 0.7) continue;
        if (!commonAncestorWithin(imgs[j].el, t.el, 3)) continue;
        drop.add(t);
        break;
      }
    }
    return drop.size ? items.filter((it) => !drop.has(it)) : items;
  }

  /*
   * Tarjetas con dos enlaces al mismo destino (póster + título debajo, o un ícono "play" encima):
   * para el D-pad son una sola parada. Se conserva el más grande.
   */
  function mergeSameHref(items) {
    const groups = new Map();
    for (let i = 0; i < items.length; i++) {
      const el = items[i].el;
      if (tagOf(el) !== 'A') continue;
      const href = el.getAttribute('href');
      if (!href || href === '#' || href.indexOf('javascript:') === 0) continue;
      const key = el.href;
      const g = groups.get(key);
      if (g) g.push(items[i]); else groups.set(key, [items[i]]);
    }
    const drop = new Set();
    groups.forEach((g) => {
      if (g.length < 2 || g.length > 6) return;
      for (let i = 0; i < g.length; i++) {
        for (let j = i + 1; j < g.length; j++) {
          const a = g[i], b = g[j];
          if (drop.has(a) || drop.has(b) || !adjacent(a.r, b.r) || !sameCard(a, b)) continue;
          const small = a.r.width * a.r.height >= b.r.width * b.r.height ? b : a;
          if (isPlayCta(small.el)) continue; // "Play" + "Details" al mismo destino: son dos botones
          drop.add(small);
        }
      }
    });
    return drop.size ? items.filter((it) => !drop.has(it)) : items;
  }

  /* Póster + título, o ícono superpuesto: uno con imagen y otro sin, superpuestos, o muy distinto tamaño. */
  function sameCard(a, b) {
    const ox = Math.min(a.r.right, b.r.right) - Math.max(a.r.left, b.r.left);
    const oy = Math.min(a.r.bottom, b.r.bottom) - Math.max(a.r.top, b.r.top);
    if (ox > 0 && oy > 0) return true;
    if (hasImage(a.el) !== hasImage(b.el)) return true;
    const aa = a.r.width * a.r.height, ab = b.r.width * b.r.height;
    return Math.max(aa, ab) >= Math.min(aa, ab) * 3;
  }

  function adjacent(a, b) {
    const ox = Math.min(a.right, b.right) - Math.max(a.left, b.left);
    const oy = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
    if (ox > 0 && oy > 0) return true; // superpuestos
    const gapY = Math.max(a.top, b.top) - Math.min(a.bottom, b.bottom);
    const gapX = Math.max(a.left, b.left) - Math.min(a.right, b.right);
    if (gapY >= 0 && gapY < 24 && ox >= Math.min(a.width, b.width) * 0.6) return true; // apilados
    if (gapX >= 0 && gapX < 24 && oy >= Math.min(a.height, b.height) * 0.6) return true; // lado a lado
    return false;
  }

  /*
   * Modales de primera visita (avisos, selector de idioma, "Got it!"), menús y diálogos: mientras
   * estén abiertos, lo de atrás no es alcanzable (con showModal() incluso queda inert).
   */
  function findModal(items) {
    if (!items.length) return null;
    const va = innerWidth * innerHeight;
    const has = (m) => items.some((c) => m.contains(c.el));
    try {
      const top = document.querySelector('dialog:modal');
      if (top && has(top)) return top;
    } catch (e) { /* :modal no soportado */ }
    const sem = document.querySelectorAll(MODAL_SEL);
    for (let i = sem.length - 1; i >= 0; i--) {
      const d = sem[i];
      const r = d.getBoundingClientRect();
      if (r.width * r.height < va * 0.04 || !intersectsViewport(r) || !isUsable(d, r, 1)) continue;
      if (has(d)) return d;
    }
    // Heurística: capa fija en el centro de la pantalla que TAPA a los candidatos de atrás.
    const hit = document.elementFromPoint(innerWidth / 2, innerHeight / 2);
    for (let n = hit; n && n !== document.body && n !== document.documentElement; n = n.parentElement) {
      if (getComputedStyle(n).position !== 'fixed') continue;
      const r = n.getBoundingClientRect();
      if (r.width * r.height < va * 0.5) continue;
      const outside = items.filter((c) => !n.contains(c.el) && intersectsViewport(c.r)).slice(0, 30);
      if (!outside.length || !has(n)) return null;
      let covered = 0;
      for (let i = 0; i < outside.length; i++) {
        const o = outside[i].r;
        const x = Math.min(Math.max((o.left + o.right) / 2, 0), innerWidth - 1);
        const y = Math.min(Math.max((o.top + o.bottom) / 2, 0), innerHeight - 1);
        const h = document.elementFromPoint(x, y);
        if (h && n.contains(h) && !outside[i].el.contains(h)) covered++;
      }
      return covered >= outside.length * 0.6 ? n : null;
    }
    return null;
  }

  /* Un <label for> solo aporta si su control está oculto (checkbox/switch "custom" dibujado con CSS). */
  function labelRedundant(ctrl) {
    const r = ctrl.getBoundingClientRect();
    return isUsable(ctrl, r, MIN_SIZE);
  }

  /*
   * El nodo enfocado desapareció (re-render de React/Svelte, controles del reproductor que se
   * desmontan): se busca el candidato que ocupa el mismo lugar; si no hay y el foco lo había
   * puesto autoFocus (o force), se vuelve a elegir el foco inicial.
   */
  function healFocus(force) {
    if (state.cursor) return;
    const cur = state.current;
    if (cur && cur.isConnected && isUsable(cur, cur.getBoundingClientRect(), 1)) return;
    if (state.delegate || (!IS_TOP && !state.entered)) return;
    const wasAuto = state.autoFocused;
    const reinit = wasAuto || force || state.focusInModal;
    const p = state.lastPageRect;
    if (p && state.rectKey === state.pageKey) {
      const r0 = toViewport(p);
      const a0 = Math.max(1, (r0.right - r0.left) * (r0.bottom - r0.top));
      let best = null, bestIou = 0;
      const cands = candidates();
      for (let i = 0; i < cands.length; i++) {
        const r = cands[i].r;
        const w = Math.min(r.right, r0.right) - Math.max(r.left, r0.left);
        const h = Math.min(r.bottom, r0.bottom) - Math.max(r.top, r0.top);
        if (w <= 0 || h <= 0) continue;
        const inter = w * h;
        const iou = inter / (a0 + r.width * r.height - inter);
        if (iou > bestIou) { bestIou = iou; best = cands[i]; }
      }
      if (best && bestIou > 0.6) {
        setFocus(best.el, true);
        state.autoFocused = wasAuto;
        return;
      }
    }
    if (IS_TOP && reinit) {
      setFocus(null);
      autoFocus();
      // p. ej. un hero que rota de slide: el nuevo "Play" aparece unos cientos de ms después.
      setTimeout(autoFocus, 900);
    }
    else if (force) {
      const first = pickInitial(candidates(), null);
      if (first) setFocus(first.el);
    }
  }

  function scheduleHeal() {
    if (state.healTimer || !state.current) return;
    state.healTimer = setTimeout(() => { state.healTimer = 0; healFocus(false); }, 150);
  }

  /* ¿Está el elemento en una capa position:fixed (header, barra inferior, botón flotante, modal)? */
  function isFixed(el) {
    let v = state.fixedCache.get(el);
    if (v !== undefined) return v;
    let n = el;
    while (n.offsetParent) n = n.offsetParent;
    v = n !== document.body && n !== document.documentElement && n.nodeType === 1 &&
      getComputedStyle(n).position === 'fixed';
    state.fixedCache.set(el, v);
    return v;
  }

  // ---------------------------------------------------------------------------------------------
  // Selección direccional
  // ---------------------------------------------------------------------------------------------

  function findBest(origin, cands, dir, currentEl) {
    const ocx = (origin.left + origin.right) / 2;
    const ocy = (origin.top + origin.bottom) / 2;
    const horizontal = dir === 'left' || dir === 'right';
    const curFixed = !!currentEl && isFixed(currentEl);
    const penalty = (horizontal ? innerWidth : innerHeight) * FIXED_PENALTY;
    let best = null, bestScore = Infinity;

    for (let i = 0; i < cands.length; i++) {
      const c = cands[i];
      const r = c.r;
      if (currentEl && (c.el === currentEl || c.el.contains(currentEl) || currentEl.contains(c.el))) continue;

      const cx = (r.left + r.right) / 2, cy = (r.top + r.bottom) / 2;
      let primary, overlap;

      if (dir === 'down') {
        const tol = Math.min(origin.height, r.height) * 0.3;
        if (r.top < origin.bottom - tol || cy <= ocy) continue;
        primary = Math.max(0, r.top - origin.bottom);
        overlap = Math.min(origin.right, r.right) - Math.max(origin.left, r.left);
      } else if (dir === 'up') {
        const tol = Math.min(origin.height, r.height) * 0.3;
        if (r.bottom > origin.top + tol || cy >= ocy) continue;
        primary = Math.max(0, origin.top - r.bottom);
        overlap = Math.min(origin.right, r.right) - Math.max(origin.left, r.left);
      } else if (dir === 'right') {
        const tol = Math.min(origin.width, r.width) * 0.3;
        if (r.left < origin.right - tol || cx <= ocx) continue;
        primary = Math.max(0, r.left - origin.right);
        overlap = Math.min(origin.bottom, r.bottom) - Math.max(origin.top, r.top);
      } else {
        const tol = Math.min(origin.width, r.width) * 0.3;
        if (r.right > origin.left + tol || cx >= ocx) continue;
        primary = Math.max(0, origin.left - r.right);
        overlap = Math.min(origin.bottom, r.bottom) - Math.max(origin.top, r.top);
      }

      // Ítems de un carrusel desplazado fuera de pantalla: solo se llega moviéndose dentro de su fila.
      if ((r.left >= innerWidth || r.right <= 0) && (!horizontal || overlap <= 0)) continue;

      const orthoGap = Math.max(0, -overlap);                      // separación en el eje perpendicular
      // ◀ ▶ no saltan a otra sección de la página: sin nada en (casi) la misma fila es el borde
      // (y a la derecha, el panel lateral), no un elemento dos pantallas más abajo.
      if (horizontal && orthoGap > innerHeight * 0.5) continue;
      const orthoCenter = horizontal ? Math.abs(cy - ocy) : Math.abs(cx - ocx);
      // Distancia ponderada: prioriza alinearse en el eje perpendicular (misma fila/columna).
      let score = primary + orthoGap * (horizontal ? 6 : 2.5) + orthoCenter * 0.15 - Math.max(0, overlap) * 0.05;
      // Desde el contenido, las capas fijas (barra inferior, "volver arriba") solo ganan si no hay nada cerca.
      // Desde una barra fija, moverse a los lados se queda en la barra antes que saltar al contenido de atrás.
      const candFixed = isFixed(c.el);
      if ((candFixed && !curFixed) || (curFixed && !candFixed && horizontal)) score += penalty;
      if (score < bestScore) { bestScore = score; best = { el: c.el, r, gap: primary }; }
    }
    return best;
  }

  function pickInitial(cands, dir) {
    const vis = cands.filter((c) => intersectsViewport(c.r));
    if (!vis.length) return null;
    const row = (v) => Math.round(v / 24);
    let score;
    if (!dir) {
      // Foco inicial: 1) reproductor grande (iframe/video), 2) botón "Play", 3) orden de lectura.
      const va = innerWidth * innerHeight;
      score = (c) => {
        if (state.captcha.has(c.el)) return -1e12; // sin pasar la verificación no hay sitio
        const area = c.r.width * c.r.height;
        const tag = tagOf(c.el);
        if (area > va * 0.25 && (tag === 'IFRAME' || (tag === 'VIDEO' && isPlayerVideo(c.el)))) return -area;
        const base = row(c.r.top) * 1e5 + c.r.left;
        if (isTextField(c.el)) return 2e9 + base; // un buscador como foco inicial abre el teclado al primer OK
        if (ARROW_LABEL.test(labelOf(c.el)) || ARROW_CLASS.test(typeof c.el.className === 'string' ? c.el.className : '')) return 2e9 + base;
        return area < va * 0.25 && isPlayCta(c.el) ? 1e8 + base : 1e9 + base;
      };
    } else if (dir === 'up') score = (c) => -row(c.r.bottom) * 1e5 + c.r.left;
    else if (dir === 'right') score = (c) => row(c.r.left) * 1e5 + c.r.top;
    else if (dir === 'left') score = (c) => -row(c.r.right) * 1e5 + c.r.top;
    else score = (c) => row(c.r.top) * 1e5 + c.r.left; // 'down'
    let best = vis[0], bestScore = score(vis[0]);
    for (let i = 1; i < vis.length; i++) {
      const s = score(vis[i]);
      if (s < bestScore) { bestScore = s; best = vis[i]; }
    }
    return best;
  }

  function reveal(el) {
    const r = el.getBoundingClientRect();
    const vh = innerHeight, vw = innerWidth;
    const horizontallyVisible = r.left >= 0 && r.right <= vw;
    const comfortable = r.top >= vh * 0.08 && r.bottom <= vh * 0.92 && horizontallyVisible;
    if (comfortable) return;
    try {
      el.scrollIntoView({
        behavior: scrollBehavior(),
        block: r.height > vh * 0.8 ? 'start' : 'center',
        inline: horizontallyVisible ? 'nearest' : 'center'
      });
    } catch (e) {
      try { el.scrollIntoView(); } catch (e2) { /* noop */ }
    }
  }

  function setFocus(el, noScroll) {
    const prev = state.current;
    state.autoFocused = false;
    if (prev && prev !== el) {
      try { prev.classList.remove(FOCUS_CLASS); } catch (e) { /* noop */ }
      hover(prev, false);
    }
    state.current = el || null;
    state.scrolledAway = false;
    state.focusAt = Date.now();
    if (!el) return;
    ensureStyle();
    el.classList.add(FOCUS_CLASS);
    if (prev !== el) hover(el, true);
    const tag = tagOf(el);
    if ((tag === 'A' || tag === 'BUTTON' || tag === 'SUMMARY' || el.hasAttribute('tabindex')) && !isTextField(el)) {
      try { el.focus({ preventScroll: true }); } catch (e) { /* noop */ }
    }
    if (!noScroll) reveal(el);
    state.lastPageRect = toPage(el.getBoundingClientRect());
    state.rectKey = state.pageKey;
    state.focusInModal = !!(state.modal && state.modal.isConnected && state.modal.contains(el));
  }

  // ---------------------------------------------------------------------------------------------
  // Scroll (contenido largo, scroll infinito, contenedores con overflow)
  // ---------------------------------------------------------------------------------------------

  function canScrollEl(n, dx, dy) {
    const cs = getComputedStyle(n);
    if (dy) {
      if (!/(auto|scroll|overlay)/.test(cs.overflowY)) return false;
      return dy > 0 ? n.scrollTop + n.clientHeight < n.scrollHeight - 1 : n.scrollTop > 0;
    }
    if (!/(auto|scroll|overlay)/.test(cs.overflowX)) return false;
    return dx > 0 ? n.scrollLeft + n.clientWidth < n.scrollWidth - 1 : n.scrollLeft > 0;
  }

  function findScrollable(start, dx, dy) {
    for (let n = start; n && n !== document.body && n !== document.documentElement; n = n.parentElement) {
      if (n.nodeType === 1 && canScrollEl(n, dx, dy)) return n;
    }
    const se = document.scrollingElement || document.documentElement;
    if (dy > 0 && Math.ceil(scrollY + innerHeight) < se.scrollHeight - 1) return 'doc';
    if (dy < 0 && scrollY > 0) return 'doc';
    if (dx > 0 && Math.ceil(scrollX + innerWidth) < se.scrollWidth - 1) return 'doc';
    if (dx < 0 && scrollX > 0) return 'doc';
    return null;
  }

  function scrollStep(dir, from) {
    const vertical = dir === 'up' || dir === 'down';
    const sign = dir === 'down' || dir === 'right' ? 1 : -1;
    const amount = (vertical ? innerHeight : innerWidth) * 0.6 * sign;
    const dx = vertical ? 0 : amount, dy = vertical ? amount : 0;
    const start = from && from.isConnected ? from : document.elementFromPoint(innerWidth / 2, innerHeight / 2);
    const target = findScrollable(start, dx, dy);
    if (!target) return false;
    // Con un modal abierto, la página de atrás no se mueve: solo un contenedor dentro del modal.
    if (state.modal && state.modal.isConnected && (target === 'doc' || !state.modal.contains(target))) return false;
    if (target === 'doc') window.scrollBy({ left: dx, top: dy, behavior: scrollBehavior() });
    else target.scrollBy({ left: dx, top: dy, behavior: scrollBehavior() });
    state.scrolledAway = true;
    return true;
  }

  /* Tras un scroll sin destino, espera a que llegue contenido nuevo (lazy load) y reintenta. */
  function retryAfterScroll(dir) {
    const before = state.current;
    clearTimeout(state.retryTimer);
    state.retryTimer = setTimeout(() => {
      if (state.current !== before || state.delegate) return;
      state.dirty = true;
      const cands = candidates();
      const origin = before && before.isConnected ? before.getBoundingClientRect() : null;
      const best = origin && intersectsViewport(origin) ? findBest(origin, cands, dir, before) : pickInitial(cands, dir);
      if (best && intersectsViewport(best.r)) setFocus(best.el);
    }, 450);
  }

  // ---------------------------------------------------------------------------------------------
  // Acciones
  // ---------------------------------------------------------------------------------------------

  function move(dir) {
    if (DIRS.indexOf(dir) < 0) return 'bad-dir';
    if (state.delegate) return forward(dir);
    ensureStyle();
    checkRoute();
    const lost = !state.current || !state.current.isConnected ||
      !isUsable(state.current, state.current.getBoundingClientRect(), 1);
    if (wakeControls() && lost) {
      // Los controles estaban ocultos y el foco se fue con ellos: este primer toque solo los muestra.
      clearTimeout(state.retryTimer);
      state.retryTimer = setTimeout(() => healFocus(true), WAKE_DELAY_MS);
      return 'wake';
    }

    const cands = candidates();
    let cur = state.current;
    let origin = null;

    if (cur && cur.isConnected) {
      const r = cur.getBoundingClientRect();
      if (r.width > 0 || r.height > 0) origin = r;
    } else if (state.lastPageRect && state.rectKey === state.pageKey) {
      origin = toViewport(state.lastPageRect); // el nodo desapareció (re-render): seguimos desde su lugar
      cur = null;
    }

    // Apareció un modal y el foco quedó detrás: la primera flecha entra al modal.
    if (state.modal && (!cur || !state.modal.contains(cur))) {
      const first = pickInitial(cands, null);
      if (first) { setFocus(first.el); return 'modal'; }
    }

    // Si hicimos scroll y el foco quedó fuera de pantalla, se retoma desde lo visible.
    if (origin && state.scrolledAway && !intersectsViewport(origin)) origin = null;

    if (!origin) {
      // Sin foco previo: el mismo criterio que el foco inicial. Tras un scroll manual: lo más cercano.
      const first = pickInitial(cands, state.scrolledAway ? dir : null);
      if (first) { setFocus(first.el); return 'focus'; }
      if (scrollStep(dir, null)) { retryAfterScroll(dir); return 'scroll'; }
      return 'empty';
    }

    const best = findBest(origin, cands, dir, cur);
    const span = dir === 'up' || dir === 'down' ? innerHeight : innerWidth;

    // Objetivo muy lejos: primero desplazar para revelar el contenido intermedio (texto, imágenes).
    if (best && best.gap > span * FAR_FACTOR && scrollStep(dir, cur)) return 'scroll';
    if (best) { setFocus(best.el); return 'move'; }

    if (!IS_TOP && state.entered) { exitToParent(dir); return 'exit'; }
    if (scrollStep(dir, cur)) { retryAfterScroll(dir); return 'scroll'; }
    if (IS_TOP) bridge({ type: 'edge', dir });
    return 'edge';
  }

  function synthClick(el) {
    fire(el, 'pointerdown');
    fire(el, 'mousedown');
    fire(el, 'pointerup');
    fire(el, 'mouseup');
    if (typeof el.click === 'function') el.click();
    else fire(el, 'click');
  }

  function toggleVideo(v) {
    try {
      if (v.paused) {
        const p = v.play();
        if (p && typeof p.catch === 'function') p.catch(() => nativeTap(v));
      } else {
        v.pause();
      }
    } catch (e) {
      nativeTap(v);
    }
  }

  function click() {
    releaseMedia(); // el usuario interactúa: puede querer reproducir en el propio sitio
    checkRoute();
    if (state.delegate) return forward('click');
    const el = state.current;
    if (!el || !el.isConnected) {
      const first = pickInitial(candidates(), null);
      if (first) setFocus(first.el);
      return 'focus';
    }
    const tag = tagOf(el);

    if (state.captcha.has(el)) { tapCaptcha(el); return 'captcha'; }

    if (tag === 'IFRAME' || tag === 'FRAME') {
      let win = null;
      try { win = el.contentWindow; } catch (e) { /* noop */ }
      if (win && state.readyFrames.indexOf(win) >= 0) { enterFrame(el, win); return 'enter'; }
      nativeTap(el);
      return 'tap';
    }
    if (tag === 'VIDEO') { toggleVideo(el); return 'video'; }
    if (isTextField(el) || tag === 'SELECT') { nativeTap(el); return 'tap'; } // abre teclado / selector nativo

    const link = el.closest('a[href]');
    if (link && link.href) reportIntent(link.href);
    synthClick(el);
    state.dirty = true;
    return 'click';
  }

  function tap() {
    releaseMedia();
    if (state.delegate) return forward('tap');
    if (!state.current || !state.current.isConnected) return 'none';
    const link = state.current.closest('a[href]');
    if (link && link.href) reportIntent(link.href);
    nativeTap(state.current);
    return 'tap';
  }

  function nativeTap(el) {
    let r = el.getBoundingClientRect();
    if (r.top < 0 || r.left < 0 || r.bottom > innerHeight || r.right > innerWidth) {
      try { el.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' }); } catch (e) {
        try { el.scrollIntoView(); } catch (e2) { /* noop */ }
      }
      r = el.getBoundingClientRect();
    }
    const x = (Math.max(r.left, 0) + Math.min(r.right, innerWidth)) / 2;
    const y = (Math.max(r.top, 0) + Math.min(r.bottom, innerHeight)) / 2;
    sendTap(x, y);
  }

  /* OK del usuario sobre una verificación: toque nativo donde está el checkbox. */
  function tapCaptcha(el) {
    let r = el.getBoundingClientRect();
    if (r.top < 0 || r.bottom > innerHeight) {
      try { el.scrollIntoView({ block: 'center', behavior: 'instant' }); } catch (e) { /* noop */ }
      r = el.getBoundingClientRect();
    }
    sendTap(r.left + Math.min(CAPTCHA_BOX_X, r.width / 2), r.top + Math.min(r.height, 65) / 2);
  }

  function sendTap(x, y) {
    if (IS_TOP) {
      const vv = window.visualViewport;
      bridge({
        type: 'tap',
        x: x - (vv ? vv.offsetLeft : 0),
        y: y - (vv ? vv.offsetTop : 0),
        vw: vv ? vv.width : innerWidth,
        vh: vv ? vv.height : innerHeight
      });
    } else {
      post(parent, { t: 'tap', x, y });
    }
  }

  function reportIntent(url) {
    if (IS_TOP) bridge({ type: 'intent', url: String(url) });
    else post(parent, { t: 'intent', url: String(url) });
  }

  function back() {
    if (state.delegate) { forward('back'); return true; }
    if (!IS_TOP && state.entered) { exitToParent(null); return true; }
    if (document.fullscreenElement) {
      try { document.exitFullscreen(); } catch (e) { /* noop */ }
      return true;
    }
    if (closeModal()) return true;
    return false;
  }

  /* ATRÁS con un modal abierto: Escape (lo que escuchan casi todos). Si al 2º intento sigue ahí, se rinde. */
  function closeModal() {
    candidates(); // actualiza state.modal
    const m = state.modal;
    if (!m || !m.isConnected) return false;
    const now = Date.now();
    if (state.modalBackEl === m && now - state.modalBackAt < 4000) return false;
    state.modalBackEl = m;
    state.modalBackAt = now;
    const target = document.activeElement && document.activeElement !== document.body ? document.activeElement : m;
    const init = { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true, composed: true };
    try {
      target.dispatchEvent(new KeyboardEvent('keydown', init));
      target.dispatchEvent(new KeyboardEvent('keyup', init));
    } catch (e) { /* noop */ }
    if (tagOf(m) === 'DIALOG' && m.open) {
      try {
        if (typeof m.requestClose === 'function') m.requestClose();
        else if (m.dispatchEvent(new Event('cancel', { cancelable: true }))) m.close();
      } catch (e) { /* noop */ }
    }
    state.dirty = true;
    setTimeout(() => {
      const cur = state.current;
      if (!cur || !cur.isConnected || !isUsable(cur, cur.getBoundingClientRect(), 1) || (m.isConnected && m.contains(cur) && !candidates().some((c) => c.el === cur))) {
        if (cur) setFocus(null);
        autoFocus();
      }
    }, 350);
    return true;
  }

  /*
   * El sniffer detecta el manifiesto ANTES de que el reproductor del sitio arranque, así que una
   * pausa puntual no alcanza: el autoplay llega después. Por eso la pausa queda "retenida" y todo
   * 'play' se revierte hasta que el usuario vuelva a interactuar (click/tap) con la página.
   */
  function pauseMedia() {
    state.holdMedia = true;
    document.querySelectorAll('video,audio').forEach((m) => { try { m.pause(); } catch (e) { /* noop */ } });
    broadcast({ t: 'pause' });
    return true;
  }

  function releaseMedia() {
    if (!state.holdMedia) return false;
    state.holdMedia = false;
    broadcast({ t: 'release' });
    return true;
  }

  /*
   * ExoPlayer no pudo con el stream (segmentos ofuscados, contenedor raro...): se suelta la pausa
   * retenida y se reanuda el reproductor del propio sitio, en este frame y en los hijos.
   */
  function playMedia() {
    state.holdMedia = false;
    let best = null, bestArea = 0;
    const vids = document.getElementsByTagName('video');
    for (let i = 0; i < vids.length; i++) {
      const r = vids[i].getBoundingClientRect();
      if (intersectsViewport(r) && r.width * r.height > bestArea) { best = vids[i]; bestArea = r.width * r.height; }
    }
    if (best) {
      try { const p = best.play(); if (p && p.catch) p.catch(() => { /* el sitio decide */ }); } catch (e) { /* noop */ }
    }
    broadcast({ t: 'play' });
    return true;
  }

  // ---------------------------------------------------------------------------------------------
  // Modo cursor: el puntero lo mueve y lo dibuja Kotlin (TvCursor); acá solo se acompaña.
  // ---------------------------------------------------------------------------------------------

  function cursorMode(on) {
    state.cursor = !!on;
    ensureStyle();
    try { document.documentElement.classList.toggle(CURSOR_CLASS, state.cursor); } catch (e) { /* noop */ }
    broadcast({ t: 'cursor', on: state.cursor });
    if (!state.cursor) state.dirty = true;
    return true;
  }

  /* Centro del foco actual (px CSS del viewport), para que el cursor arranque ahí. */
  function focusRect() {
    const el = state.current;
    if (!el || !el.isConnected) return null;
    const r = el.getBoundingClientRect();
    if (!intersectsViewport(r)) return null;
    return {
      x: (Math.max(r.left, 0) + Math.min(r.right, innerWidth)) / 2,
      y: (Math.max(r.top, 0) + Math.min(r.bottom, innerHeight)) / 2,
      vw: innerWidth
    };
  }

  /* Al volver al modo seleccionar: enfocar lo que quedó debajo del puntero (o lo más cercano). */
  function focusAt(x, y) {
    const d = state.delegate;
    if (d) {
      const fr = d.frame.getBoundingClientRect();
      if (x >= fr.left && x <= fr.right && y >= fr.top && y <= fr.bottom) return 'kept';
      clearTimeout(state.ackTimer);
      state.delegate = null;
      d.frame.classList.remove(WITHIN_CLASS);
      post(d.win, { t: 'cursor', on: false, leave: true });
    }
    let best = null, bestScore = Infinity;
    const cands = candidates();
    for (let i = 0; i < cands.length; i++) {
      const r = cands[i].r;
      if (!intersectsViewport(r)) continue;
      const dx = x < r.left ? r.left - x : (x > r.right ? x - r.right : 0);
      const dy = y < r.top ? r.top - y : (y > r.bottom ? y - r.bottom : 0);
      const d2 = dx * dx + dy * dy;
      // Debajo del puntero gana el más chico: el botón y no la tarjeta que lo contiene.
      const score = d2 === 0 ? r.width * r.height - 1e12 : d2;
      if (score < bestScore) { bestScore = score; best = cands[i]; }
    }
    if (best && bestScore < FOCUS_AT_RADIUS * FOCUS_AT_RADIUS) {
      setFocus(best.el, true);
      return 'focused';
    }
    if (!state.current || !state.current.isConnected) autoFocus();
    return 'none';
  }

  /* href del link que hay debajo del punto (para registrar la intención antes del clic del cursor). */
  function intentAt(x, y) {
    const el = document.elementFromPoint(x, y);
    const link = el && el.closest ? el.closest('a[href]') : null;
    return link && link.href ? String(link.href) : null;
  }

  // Un toque o clic REAL (cursor, mouse del emulador) también suelta la pausa retenida del video.
  addEventListener('pointerdown', (ev) => { if (ev.isTrusted) releaseMedia(); }, true);

  function broadcast(msg) {
    document.querySelectorAll('iframe,frame').forEach((f) => {
      try { post(f.contentWindow, msg); } catch (e) { /* noop */ }
    });
  }

  function onMediaPlay(ev) {
    if (!state.holdMedia) return;
    const m = ev.target;
    if (m && typeof m.pause === 'function') { try { m.pause(); } catch (e) { /* noop */ } }
  }
  document.addEventListener('play', onMediaPlay, true);
  document.addEventListener('playing', onMediaPlay, true);

  // ---------------------------------------------------------------------------------------------
  // Delegación a iframes
  // ---------------------------------------------------------------------------------------------

  function armAck() {
    clearTimeout(state.ackTimer);
    state.ackTimer = setTimeout(reclaimFromChild, ACK_TIMEOUT);
  }

  function forward(k) {
    post(state.delegate.win, { t: 'key', k });
    armAck();
    return 'delegated';
  }

  function enterFrame(frame, win) {
    state.delegate = { frame, win, entering: true };
    frame.classList.remove(FOCUS_CLASS);
    frame.classList.add(WITHIN_CLASS);
    post(win, { t: 'enter' });
    armAck();
  }

  /* El hijo no respondió (navegó, murió o no tiene el script): recuperamos el control. */
  function reclaimFromChild() {
    const d = state.delegate;
    if (!d) return;
    state.delegate = null;
    state.readyFrames = state.readyFrames.filter((w) => w !== d.win);
    d.frame.classList.remove(WITHIN_CLASS);
    if (d.frame.isConnected) {
      setFocus(d.frame, true);
      if (d.entering) nativeTap(d.frame);
    }
  }

  function onChildExit(dir) {
    clearTimeout(state.ackTimer);
    const frame = state.delegate.frame;
    state.delegate = null;
    frame.classList.remove(WITHIN_CLASS);
    setFocus(frame, true);
    if (dir) move(dir);
  }

  function onEnterFromParent() {
    state.entered = true;
    ensureStyle();
    const enter = () => {
      if (!state.entered) return;
      const target = state.current && state.current.isConnected ? { el: state.current } : pickInitial(candidates(), null);
      if (target) setFocus(target.el);
      else exitToParent(null); // nada enfocable aquí dentro
    };
    if (wakeControls()) setTimeout(enter, WAKE_DELAY_MS);
    else enter();
  }

  function exitToParent(dir) {
    const el = state.current;
    if (el) {
      try { el.classList.remove(FOCUS_CLASS); } catch (e) { /* noop */ }
      hover(el, false);
    }
    state.entered = false;
    post(parent, { t: 'exit', dir: dir || null });
  }

  function onKeyFromParent(k) {
    if (!state.entered) onEnterFromParent();
    if (!state.entered) return;
    if (DIRS.indexOf(k) >= 0) move(k);
    else if (k === 'click') click();
    else if (k === 'tap') tap();
    else if (k === 'back') back();
  }

  window.addEventListener('message', (ev) => {
    const d = ev.data;
    if (!d || typeof d !== 'object' || d[MSG_KEY] !== 1) return;
    ev.stopImmediatePropagation(); // nuestro protocolo no debe llegar a los listeners de la página
    const src = ev.source;
    const fromParent = !IS_TOP && src === parent;

    switch (d.t) {
      case 'ready':
        if (src && state.readyFrames.indexOf(src) < 0 && frameForWindow(src)) state.readyFrames.push(src);
        break;
      case 'enter':
        if (fromParent) { post(src, { t: 'ack' }); onEnterFromParent(); }
        break;
      case 'key':
        if (fromParent) { post(src, { t: 'ack' }); onKeyFromParent(d.k); }
        break;
      case 'ack':
        if (state.delegate && src === state.delegate.win) {
          clearTimeout(state.ackTimer);
          state.delegate.entering = false;
        }
        break;
      case 'exit':
        if (state.delegate && src === state.delegate.win) onChildExit(d.dir);
        break;
      case 'tap': {
        const f = frameForWindow(src);
        if (f) {
          const r = f.getBoundingClientRect();
          sendTap(r.left + f.clientLeft + Number(d.x || 0), r.top + f.clientTop + Number(d.y || 0));
        }
        break;
      }
      case 'intent':
        if (frameForWindow(src)) reportIntent(d.url);
        break;
      case 'pause':
        if (fromParent) pauseMedia();
        break;
      case 'release':
        if (fromParent) releaseMedia();
        break;
      case 'play':
        if (fromParent) playMedia();
        break;
      case 'cursor':
        if (fromParent) {
          cursorMode(d.on);
          if (d.leave && state.entered) { setFocus(null); state.entered = false; }
        }
        break;
    }
  }, true);

  // ---------------------------------------------------------------------------------------------
  // Atajo "Buscar": encuentra el buscador del sitio y deja el teclado listo
  // ---------------------------------------------------------------------------------------------

  /*
   * Patrones relevados en 14 sitios: un campo visible (LE MOVIE, Aether, PrimeShows, NTV), un botón
   * "Search"/lupa que abre un modal o una barra (ArrowTV, Cinejoy, Movy, Cno, Catflix, Vumeto,
   * Zetmoon) o un link a /search. Si hay campo visible se usa; si no, se toca el botón y se espera
   * el campo; si el botón navega a otra página, la página nueva retoma la búsqueda (sessionStorage).
   */
  const SEARCH_WORD = /search|buscar|busca|pesquis|recherche|suche|cerca|zoek|szukaj|поиск|検索|搜索/i;
  const SEARCH_ICON = /search|magnif|loupe|lupa/i;
  const SEARCH_NOT = /close|cerrar|clear|limpiar|recent|history|historial|advanced/i;
  const SEARCH_HREF = /\/search\b|[?&](s|q|query|keyword)=/i;
  const SEARCH_PENDING = '__tvSearchAt';
  const SEARCH_WAIT_MS = 3500;

  function classText(el) {
    const c = el.className;
    return typeof c === 'string' ? c : (c && c.baseVal) || '';
  }

  function searchInputScore(el) {
    if (!isTextField(el)) return 0;
    const type = (el.getAttribute('type') || '').toLowerCase();
    if (type && type !== 'text' && type !== 'search') return 0; // email, password, number...
    const attrs = [el.getAttribute('name'), el.id, el.getAttribute('placeholder'), el.getAttribute('aria-label'),
      el.getAttribute('title'), classText(el)].join(' ');
    let s = 0;
    if (type === 'search') s += 5;
    if (SEARCH_WORD.test(attrs)) s += 4;
    if (/^(q|s|query|keyword|keywords|k|term|search|title)$/i.test(el.getAttribute('name') || '')) s += 3;
    if (el.closest('[role="search"]')) s += 3;
    const form = el.closest('form');
    if (form && SEARCH_WORD.test((form.getAttribute('action') || '') + ' ' + form.id + ' ' + classText(form))) s += 3;
    return s;
  }

  function findSearchInput() {
    let best = null, bestScore = 0;
    const els = document.querySelectorAll('input,textarea,[contenteditable="true"]');
    for (let i = 0; i < els.length; i++) {
      const el = els[i];
      const s = searchInputScore(el);
      if (s > bestScore && isUsable(el, el.getBoundingClientRect(), 4)) { best = el; bestScore = s; }
    }
    return best;
  }

  function findSearchToggle() {
    let best = null, bestScore = 0;
    const els = document.querySelectorAll('button,a[href],[role="button"],[onclick],[aria-label],[title]');
    for (let i = 0; i < els.length; i++) {
      const el = els[i];
      const tag = tagOf(el);
      if (tag === 'NAV' || tag === 'UL' || tag === 'HEADER' || tag === 'FOOTER' || tag === 'MAIN' || tag === 'SECTION') continue;
      const text = (el.textContent || '').trim();
      const own = [el.getAttribute('aria-label'), el.getAttribute('title'), text.length <= 24 ? text : ''].join(' ');
      if (SEARCH_NOT.test(own)) continue;
      const form = el.closest('form');
      if (form && form.querySelector('input:not([type="hidden"])')) continue; // el submit de un formulario
      let s = 0;
      if (SEARCH_WORD.test(own)) s += 3;
      const icons = el.querySelectorAll('svg,i,use,img');
      for (let k = 0; k < icons.length && k < 4; k++) {
        const ic = icons[k];
        const desc = classText(ic) + ' ' + (ic.getAttribute('href') || ic.getAttribute('xlink:href') || '') + ' ' +
          (ic.getAttribute('data-icon') || '') + ' ' + (ic.getAttribute('alt') || '');
        if (SEARCH_ICON.test(desc)) { s += 3; break; }
      }
      if (SEARCH_HREF.test(el.getAttribute('href') || '')) s += 3;
      if (s < 3) continue;
      const r = el.getBoundingClientRect();
      if (!isUsable(el, r, 8)) continue;
      if (r.width * r.height > innerWidth * innerHeight * 0.2) continue; // un contenedor, no un botón
      if (s > bestScore) { best = el; bestScore = s; }
    }
    return best;
  }

  /*
   * Toque confiable sobre el campo: el sitio lo enfoca y Android abre el teclado. Si el campo acaba
   * de aparecer (modal recién montado), el primer toque puede llegar antes de que acepte el foco:
   * se espera [settleMs] y se reintenta mientras el campo no quede enfocado.
   */
  function focusSearch(inp, settleMs) {
    setFocus(inp);
    let tries = 0;
    // El primer toque va siempre: aunque el sitio ya haya enfocado el campo por JS, sin un toque
    // real Android no abre el teclado (Cno). Los reintentos, solo si no quedó enfocado.
    const tapIt = () => {
      if (!inp.isConnected || state.current !== inp) return;
      if (tries > 0 && document.activeElement === inp) return;
      nativeTap(inp);
      if (++tries < 3) setTimeout(tapIt, 700);
      // Si el sitio ya lo había enfocado por JS, el toque no cambia el foco y Android ignora el
      // pedido de teclado: Kotlin reinicia la entrada de texto y lo muestra.
      if (tries === 1) setTimeout(() => { if (document.activeElement === inp) bridge({ type: 'showime' }); }, 450);
    };
    if (settleMs) setTimeout(tapIt, settleMs);
    else tapIt();
  }

  function waitForSearchInput(ms, done) {
    const until = Date.now() + ms;
    const tick = () => {
      const inp = findSearchInput();
      if (inp) { focusSearch(inp, 300); if (done) done(true); return; }
      if (Date.now() < until) setTimeout(tick, 200);
      else if (done) done(false);
    };
    setTimeout(tick, 200);
  }

  function search() {
    if (!IS_TOP) return 'frame';
    releaseMedia();
    if (state.cursor) cursorMode(false);
    const d = state.delegate;
    if (d) { // el buscador está en la página, no dentro del reproductor
      clearTimeout(state.ackTimer);
      state.delegate = null;
      d.frame.classList.remove(WITHIN_CLASS);
      post(d.win, { t: 'cursor', on: false, leave: true });
    }
    if (state.modal && state.modal.isConnected) {
      const inModal = findSearchInput();
      if (inModal && state.modal.contains(inModal)) { focusSearch(inModal); return 'input'; }
    }
    const inp = findSearchInput();
    if (inp) { focusSearch(inp); return 'input'; }
    const toggle = findSearchToggle();
    if (!toggle) return 'none';
    const link = toggle.closest('a[href]');
    if (link && link.href && !/^(javascript:|#)/i.test(link.getAttribute('href') || '')) {
      reportIntent(link.href);
      try { sessionStorage.setItem(SEARCH_PENDING, String(Date.now())); } catch (e) { /* noop */ }
    }
    setFocus(toggle, true);
    nativeTap(toggle);
    // Hay botones que ignoran el toque y solo responden al clic (la paleta de Catflix): si a los
    // 1,2 s no apareció un campo, se clickea por JS y se sigue esperando.
    setTimeout(() => {
      if (toggle.isConnected && !findSearchInput()) synthClick(toggle);
    }, 1200);
    waitForSearchInput(SEARCH_WAIT_MS, (ok) => {
      if (ok) { try { sessionStorage.removeItem(SEARCH_PENDING); } catch (e) { /* noop */ } }
    });
    return 'toggle';
  }

  /* El botón "Buscar" llevó a otra página (/search): ahí se enfoca el campo apenas aparezca. */
  function resumePendingSearch() {
    let at = 0;
    try { at = Number(sessionStorage.getItem(SEARCH_PENDING) || 0); sessionStorage.removeItem(SEARCH_PENDING); } catch (e) { return; }
    if (at && Date.now() - at < 20000) waitForSearchInput(6000, null);
  }

  // ---------------------------------------------------------------------------------------------
  // Inicialización
  // ---------------------------------------------------------------------------------------------

  function announce() { if (!IS_TOP) post(parent, { t: 'ready' }); }

  /* Mientras el usuario no toque nada, cada reintento puede "mejorar" el foco (p. ej. el hero llegó tarde). */
  function autoFocus() {
    if (state.cursor || state.delegate || document.hidden) return;
    if (state.current && state.current.isConnected && !state.autoFocused) return;
    const first = pickInitial(candidates(), null);
    if (first && first.el !== state.current) {
      setFocus(first.el, true);
      state.autoFocused = true;
    }
  }

  /*
   * Navegación SPA (Next.js, React Router, Vue Router...): la URL cambia sin recargar y el elemento
   * enfocado (la tarjeta en la que se hizo click) suele desaparecer. Sin esto, el foco quedaría en un
   * nodo huérfano y la siguiente flecha partiría de la posición vieja (p. ej. el final de la grilla).
   */
  function checkRoute() {
    const k = pageKey();
    if (k === state.pageKey) return;
    state.pageKey = k;
    state.dirty = true;
    if (!IS_TOP) return;
    ROUTE_CHECKS.forEach((ms) => setTimeout(() => {
      if (state.cursor) return;
      const cur = state.current;
      if (cur && cur.isConnected && isUsable(cur, cur.getBoundingClientRect(), 1)) {
        if (state.autoFocused) autoFocus(); // lo puso un chequeo anterior: puede haber llegado algo mejor
        return; // sigue vigente (p. ej. pestañas)
      }
      if (cur) setFocus(null);
      state.lastPageRect = null;
      autoFocus();
    }, ms));
  }

  state.pageKey = pageKey();
  try {
    if (window.navigation && typeof window.navigation.addEventListener === 'function') {
      window.navigation.addEventListener('currententrychange', () => checkRoute());
    } else {
      ['pushState', 'replaceState'].forEach((m) => {
        const orig = history[m];
        if (typeof orig !== 'function') return;
        history[m] = function () {
          const r = orig.apply(this, arguments);
          try { checkRoute(); } catch (e) { /* noop */ }
          return r;
        };
      });
    }
  } catch (e) { /* noop */ }
  addEventListener('popstate', () => checkRoute());

  function onDomReady() {
    ensureStyle();
    try {
      // Solo altas/bajas de nodos cambian la lista; un cambio de class/style (animaciones, hover)
      // se re-evalúa igual en candidates(). Antes, el propio anillo de foco invalidaba todo en cada tecla.
      new MutationObserver((records) => {
        for (let i = 0; i < records.length; i++) {
          if (records[i].type === 'childList') { state.dirty = true; break; }
        }
        scheduleHeal();
      }).observe(document.documentElement, {
        childList: true, subtree: true, attributes: true,
        attributeFilter: ['style', 'class', 'hidden', 'disabled', 'aria-hidden']
      });
    } catch (e) { /* noop */ }
    if (IS_TOP) {
      AUTOFOCUS_AT.forEach((ms) => setTimeout(autoFocus, ms));
      resumePendingSearch();
    } else announce();
  }

  // Avisa a Kotlin si hay un campo de texto con foco: ENTER debe enviar el formulario, no "clicar".
  if (IS_TOP) {
    let lastText = false;
    const syncTextFocus = () => {
      const a = document.activeElement;
      const on = !!(a && isTextField(a));
      if (on !== lastText) { lastText = on; bridge({ type: 'textfocus', on }); }
    };
    document.addEventListener('focusin', syncTextFocus, true);
    document.addEventListener('focusout', () => setTimeout(syncTextFocus, 0), true);
  }

  addEventListener('resize', () => { state.dirty = true; }, { passive: true });
  if (!IS_TOP) addEventListener('load', announce);

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', onDomReady, { once: true });
  else onDomReady();

  const api = Object.freeze({
    version: VERSION,
    move,
    click,
    tap,
    back,
    pauseMedia,
    releaseMedia,
    playMedia,
    cursorMode,
    focusRect,
    focusAt,
    intentAt,
    search,
    rescan: () => { state.dirty = true; return true; },
    focusFirst: () => { autoFocus(); return !!state.current; },
    debug: (verbose) => {
      const cands = candidates();
      return JSON.stringify({
        top: IS_TOP,
        current: state.current ? tagOf(state.current) : null,
        delegated: !!state.delegate,
        frames: state.readyFrames.length,
        modal: state.modal ? tagOf(state.modal) : null,
        candidates: cands.length,
        list: verbose ? cands.filter((c) => intersectsViewport(c.r)).slice(0, 60).map((c) =>
          `${tagOf(c.el).toLowerCase()} "${labelOf(c.el).slice(0, 24)}" @${Math.round(c.r.left)},${Math.round(c.r.top)} ${Math.round(c.r.width)}x${Math.round(c.r.height)}`) : undefined
      });
    }
  });
  try {
    Object.defineProperty(window, '__tvNav', { value: api, writable: false, configurable: false, enumerable: false });
  } catch (e) {
    window.__tvNav = api;
  }
})();
