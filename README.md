# FMHY-TV

App nativa para **Android TV / Google TV** (API 26+, Kotlin + Compose for TV) que:

1. Descarga el listado de sitios de streaming de [FMHY](https://fmhy.net) y lo muestra en una grilla navegable con D-pad.
2. Abre cada sitio en un `WebView` blindado (adblock por hosts, anti pop-up/redirect) con **navegación espacial** inyectada en JS.
3. Detecta los manifiestos `.m3u8` / `.mpd` que pide la página, captura sus cabeceras (`Referer`, `Origin`, `User-Agent`, `Cookie`) y los reproduce en **Media3/ExoPlayer** a pantalla completa.

## Compilar e instalar

Requisitos: **JDK 17 o 21** para ejecutar Gradle (Gradle 8.13 no corre sobre JDK 24+) y el **Android SDK** con `platforms;android-35` y `build-tools;35.0.0`. Android Studio trae ambos (su JBR es un JDK 21).

```bash
# 1. Dependencias (Linux, necesita curl, tar y unzip). Usa un JDK 17–23 del sistema o baja Temurin 21,
#    instala el SDK en $ANDROID_HOME o ~/Android/Sdk y crea local.properties. Se puede repetir sin problema.
./setup.sh                 # solo para compilar
./setup.sh --emulator      # además el emulador, la imagen de Android TV y el AVD fmhy_tv (para launch-tv.sh)
./setup.sh --uninstall     # deshace todo y deja el repo como recién clonado (lista lo que borra y pide confirmación)

# A mano: export JAVA_HOME=<JDK 17/21> y export ANDROID_HOME=<SDK> (o local.properties con sdk.dir=...)

# 2. Compilar el APK debug (y opcionalmente los tests del parser)
./gradlew assembleDebug
./gradlew testDebugUnitTest

# APK resultante:
ls app/build/outputs/apk/debug/app-debug.apk

# 3. Para la TV: la release (minificada con R8, ~2,4 MB contra ~13 MB de la debug)
./gradlew assembleRelease
ls app/build/outputs/apk/release/app-release.apk
```

**En la TV conviene la release:** la debug es depurable (ART optimiza menos, el WebView expone
DevTools y Compose corre sin R8), y en un equipo modesto como el Chromecast se nota. La release se
firma con la clave de debug de esta PC (`~/.config/.android/debug.keystore` o `~/.android/`), así
que `adb install -r` la instala encima de la debug sin desinstalar y conserva los ajustes. Desde
otra PC (otra clave) hay que desinstalar primero. Las herramientas de `tools/` solo funcionan con la
debug.

**Desinstalar:** `./setup.sh --uninstall` borra lo compilado y las capturas del repo, `local.properties`,
el Android SDK, el JDK que haya bajado, todo lo que bajó Gradle en `~/.gradle` (salvo tu
`gradle.properties` e `init.d`, de los que solo saca la línea que agregó el setup), el emulador con su
AVD y el estado de las herramientas de Android (`~/.android`, `~/.config/.android`). Antes frena el
emulador, adb y los daemons de Gradle que corran desde ahí. El SDK y `~/.gradle` los comparten
Android Studio y otros proyectos. Además, como se borran las claves de adb y de firma, la TV va a
pedir autorizar la PC otra vez, y para instalar un APK nuevo hay que hacer antes
`adb uninstall com.fmhytv`. No toca los archivos sin versionar que sean tuyos, la app instalada en la
TV ni la config de tu shell. Con `--yes` no pide confirmación.

### Instalar en una TV física (Android TV / Google TV / Chromecast con Google TV)

1. En la TV: *Ajustes → Sistema → Acerca de → Compilación de Android TV*: pulsa OK 7 veces para activar las opciones de desarrollador.
2. *Ajustes → Sistema → Opciones de desarrollador*: activa **Depuración USB** (y **Depuración inalámbrica** si existe).

```bash
# Android TV 9-10 / la mayoría de TVs: depuración por red en el puerto 5555
adb connect 192.168.1.50:5555             # IP de la TV; acepta el diálogo que aparece en pantalla

# Google TV / Android 11+ con "Depuración inalámbrica": emparejar primero
adb pair 192.168.1.50:37123               # IP:puerto y código que muestra "Vincular dispositivo con código"
adb connect 192.168.1.50:41234            # IP:puerto que muestra la pantalla de depuración inalámbrica

adb install -r app/build/outputs/apk/release/app-release.apk   # o la debug, si vas a depurar
adb shell am start -n com.fmhytv/.MainActivity
```

Con la TV y el emulador conectados a la vez, adb pide elegir: `adb devices` y `adb -s <IP:puerto> install -r ...`.

### Instalar en un emulador de Android TV

**Todo en un comando:** `./launch-tv.sh` compila la última versión, abre el emulador (`fmhy_tv`)
con ventana, instala la app, la abre y muestra su log en la terminal. Al cerrar la ventana del
emulador (o con Ctrl+C) se cierra todo: emulador, logcat y el servidor de adb si lo levantó el
script. Opciones: `--url <sitio>` abre un sitio directo, `--cold` arranca en frío, `--no-build`,
`--no-logcat`, `--verbose` (muestra también los hosts bloqueados), `--headless`; `AVD=otro` usa
otro AVD y lo que va después de `--` se le pasa al emulador (p. ej. `-- -gpu host`). El log del
emulador queda en `build/launch-tv/emulator.log` (el de la sesión anterior, en `emulator.prev.log`).

**GPU del emulador:** el script lo arranca con `-gpu swangle` (por software). Con la GPU del host
(`-gpu host`, o `auto` con ventana), el decodificador H.264 del emulador (`c2.goldfish.h264.decoder`)
hace que el emulador se cierre con SIGSEGV en cuanto empieza un video; pasa en este equipo con
radeonsi (Radeon 680M). No es un problema de la app ni pasa en una TV real. El AVD `fmhy_tv` tiene
también `hw.gpu.mode=swangle`, para que funcione igual abierto desde Android Studio.

A mano:

```bash
sdkmanager --list | grep -i "tv"                       # elige una imagen de TV disponible
sdkmanager "system-images;android-34;android-tv;x86" "emulator"
avdmanager create avd -n tv1080 -k "system-images;android-34;android-tv;x86" -d tv_1080p
emulator -avd tv1080 &

adb wait-for-device
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.fmhytv/.MainActivity
```

Logs útiles: `adb logcat -s TvBrowser AdBlock` (en debug también lista los hosts bloqueados).

**Teclado del emulador:** si el AVD se creó con `hw.keyboard=no`, las flechas del teclado del PC no
llegan como D-pad. Poné `hw.keyboard=yes` en `~/.android/avd/<nombre>.avd/config.ini` y reiniciá el
emulador en frío (`emulator -avd <nombre> -no-snapshot-load`).

**Emulador dormido:** si la pantalla del emulador se apaga, Doze le corta la red a la app y las
páginas fallan con `ERR_INTERNET_DISCONNECTED` / `ERR_NAME_NOT_RESOLVED`. `launch-tv.sh` lo evita
(`svc power stayon true`); a mano: `adb shell 'input keyevent KEYCODE_WAKEUP; svc power stayon true'`.

### Probar sitios desde la terminal (`tools/`)

Solo con el build **debug**: el WebView es depurable y la app acepta un extra `url` que abre el
navegador directamente en un sitio, sin pasar por el directorio.

```bash
adb shell am start -n com.fmhytv/.MainActivity --es url https://cno.to/
tools/tv.sh key DOWN DOWN RIGHT CENTER     # teclas del control
tools/tv.sh shot nombre                    # captura en tools/shots/nombre.png
tools/tv.sh open https://cno.to/           # abre el sitio y conecta DevTools (CDP) en :9222
tools/tv.sh cdp eval '__tvNav.debug(true)' # candidatos visibles que ve la navegación espacial
tools/tv.sh cdp evalfile tools/focus.js    # elemento con foco ahora mismo
tools/probe.sh cno https://cno.to/         # relevamiento (survey.js) + secuencia de teclas registrada
node tools/netlog.mjs <filtro> [s]         # cabeceras reales que manda el WebView (recarga la página)
tools/tv.sh cdp evalfile tools/search_probe.js  # qué buscador detecta el atajo "Buscar en el sitio"

# Rendimiento (sobre la página abierta; --rate 8 frena la CPU 8× para parecerse al Chromecast)
node tools/perf.mjs --rate 8 --cold        # carga en frío, CPU en reposo, ms de JS por tecla, candidatos
node tools/perf.mjs --rate 8 --keys "down right"   # solo reposo y las teclas indicadas
node tools/profile.mjs idle 6              # perfil de CPU en reposo, por script y por función
node tools/profile.mjs keys "down right"   # perfil de CPU de esas teclas
node tools/netsum.mjs --cold 15            # bytes por dominio, pedidos más pesados, tamaños de TMDB
tools/tv.sh cdp evalfile tools/anims.js    # animaciones activas, videos, iframes, blur/sombras
```

`perf.mjs` vuelve el throttling a 1× al terminar (el de CDP se pierde al cerrar la conexión). El
modo liviano se guarda en `shared_prefs/browser.xml`; si una medición da raro, revisá que esté
activo (`adb shell run-as com.fmhytv cat shared_prefs/browser.xml`).

`cdp.mjs` necesita Node ≥ 22 (WebSocket nativo). `--frame <texto>` evalúa dentro del iframe cuya URL
contenga ese texto.

## Controles

| Pantalla | Tecla | Acción |
|---|---|---|
| Directorio | ◀▲▼▶ / OK | Navegar / abrir sitio |
| | OK mantenido | Elegir dominio espejo |
| | ▲ hasta arriba | Buscador y botón "Refrescar lista" |
| Navegador | ◀▲▼▶ | Mover el foco (anillo cian) entre elementos de la web |
| | OK | Clic (en un iframe con el script: "entrar" en él) |
| | OK mantenido o MENU | **Modo cursor** (ver abajo) |
| | ▶ en el borde derecho | **Panel lateral**: 🔍 Buscar en el sitio · 🖱 Cursor · ✨ Efectos livianos/completos |
| | ATRÁS | Salir del iframe → atrás en el historial → volver al directorio |
| Panel lateral | ▲ / ▼ · OK | Elegir (da la vuelta) · activar |
| | ◀ o ATRÁS | Cerrar y volver a la página |
| Modo cursor | ◀▲▼▶ | Mover el puntero (mantener acelera; contra un borde, hace scroll de lo que está debajo) |
| | OK | Clic donde está el puntero (toque nativo: atraviesa iframes cross-origin) |
| | ATRÁS, OK mantenido o MENU | Volver al modo seleccionar, con el foco en lo que quedó debajo del puntero |
| Reproductor | OK / PLAY_PAUSE | Reproducir / pausa (+ overlay 3 s) |
| | ◀ / ▶ | −10 s / +10 s |
| | ▲ / ▼ | Mostrar controles / selector de audio, subtítulos y calidad (incluye "Usar el reproductor del sitio") |
| | ATRÁS | Liberar el reproductor y volver al sitio |

**Modo cursor:** es la salida de emergencia para lo que las flechas no alcanzan: un buscador
escondido en un menú, un control raro, un reproductor que no responde. El puntero es una capa
nativa encima del WebView (la página no puede taparlo ni borrarlo) y genera eventos reales de
mouse (hover y rueda) y de toque (clic). Se apaga solo al cambiar de página y se vuelve al modo
seleccionar. "OK mantenido" se decide por cuánto duró la pulsación real (`eventTime − downTime`,
umbral de ~450 ms), no por los eventos de repetición: aunque la página tenga al WebView ocupado,
una pulsación larga no se confunde con un clic. El botón 🖱 del panel lateral es el acceso directo.

**Buscar en el sitio:** busca el buscador propio de la página y deja el teclado abierto en él. Prueba,
en orden: un campo de búsqueda ya visible (o dentro de un modal abierto), un botón o ícono de lupa
(`aria-label`/`title` "Search", íconos `lucide-search` y similares) que abre un campo, y un enlace a
`/search`. Si es un enlace, la búsqueda sigue en la página nueva. Relevado en 14 sitios (ArrowTV,
Cinejoy, Movy, Cno, Catflix, Vumeto, LE MOVIE, PrimeShows, Aether, NTV…). Si no encuentra nada, lo
avisa y sugiere el cursor.

## Rendimiento

Pensado para equipos modestos (Chromecast con Google TV) frente a sitios con mucho CSS/JS:

- **Modo liviano (por defecto, ✨ en el panel):** `lite_mode.js` se inyecta antes que la página y
  reduce animaciones y transiciones a 0,01 ms (siguen disparando `animationend`/`transitionend`, así
  que nada queda a medio abrir), apaga `box-shadow`, `backdrop-filter`, `will-change` y el scroll
  suave, y responde `prefers-reduced-motion: reduce`. Quedan intactos el layout, las imágenes, el
  texto y los colores. Además, las imágenes `original` de TMDB (varios MB) se piden en `w1280`, con
  caché en disco de 64 MB. Cambiarlo recarga la página.
- **Navegación espacial más barata:** caché de candidatos de 3 s invalidada solo por cambios
  estructurales del DOM o scroll, candidatos limitados a ±3 pantallas, scroll instantáneo en modo
  liviano y la comprobación de "tapado" (`elementFromPoint`) solo contra iframes/videos grandes.
- **Captura de streams solo por intención:** se captura un manifiesto únicamente dentro de los 90 s
  posteriores a un OK (o un clic del cursor) en la página; los avances que la portada reproduce sola
  (Cno carga una película en 1440p de fondo) ya no abren el reproductor ni gastan red.
- **Blocklist ampliada** con los dominios de pop-under y beacons que aparecieron en las mediciones.

Medido en el emulador con la CPU frenada 8× (`tools/perf.mjs`), antes → después:

| Sitio | Carga en frío | CPU en reposo | JS por tecla (mediana) |
|---|---|---|---|
| ArrowTV | 4,2 s → 3,8–5,4 s¹ | 71 % → 4–10 % | 540 → 112 ms |
| LE MOVIE | 1,5 s | 70 % → 14–21 %² | 208 → 109 ms |
| Cinejoy | no terminaba → 2,5 s³ | 60 % → 14 % | 212 → 170 ms |

¹ De los 6,8 MB de la portada, 6,2 MB eran pósters de TMDB y 3,6 MB de ellos en tamaño `original`,
  que ahora se piden en `w1280`.
² 0 % entre rotaciones del carrusel del hero; cada rotación (~9 s) recalcula los estilos de toda la
  página (~150 ms reales). Sin modo liviano, además, la nieve y las luces animadas recalculan estilos
  25 veces por segundo (35–40 % constante).
³ Evento `load`; el primer render llega recién a los ~12 s (con la CPU frenada 8×).

## Subtítulos

- Los subtítulos que trae el manifiesto (HLS `#EXT-X-MEDIA:TYPE=SUBTITLES`, DASH) aparecen en ▼.
- Los archivos `.vtt` / `.srt` / `.ass` que pide la propia página (los reproductores web suelen
  cargarlos aparte) se capturan y se agregan al reproductor con sus cabeceras; el idioma se adivina
  por la URL.
- El idioma elegido se recuerda ("Desactivados" también) y se aplica al abrir el próximo video.
- Si el servidor no tiene el archivo (ArrowTV anuncia subtítulos en el manifiesto que devuelven
  404), la pista se marca "No disponible" y aparece un aviso. **Usar el reproductor del sitio**
  vuelve a la web para usar sus propios subtítulos.

## Arquitectura

```text
app/src/main/
├── AndroidManifest.xml            # leanback, LEANBACK_LAUNCHER, banner
├── assets/
│   ├── spatial_nav.js             # Motor de navegación espacial (todos los frames)
│   ├── lite_mode.js               # Modo liviano: sin animaciones, sombras ni blur (antes que la página)
│   ├── popup_guard.js             # Neutraliza window.open / beforeunload / notificaciones
│   └── hosts_blocklist.txt        # Blocklist base (HashSet de hosts + subdominios)
└── java/com/fmhytv/
    ├── FmhyTvApplication.kt, AppContainer.kt, MainActivity.kt, BrowserPrefs.kt
    ├── navigation/AppNavigation.kt          # NavHost type-safe: Directory → Browser → Player
    ├── data/                                # FmhyParser (JVM puro, con tests), FmhyRepository (caché + ETag)
    ├── adblock/                             # AdBlockEngine (contrato estilo adblock-rust), HostSetAdBlockEngine
    └── ui/
        ├── theme/Theme.kt
        ├── directory/                       # Grilla nativa (LazyColumn de LazyRow + Cards tv-material)
        ├── browser/                         # TvBrowser, NavigationPolicy, StreamSniffer, WebViewScreen, SideRail
        └── player/                          # PlayerFactory (OkHttpDataSource + headers + subtítulos), PlayerScreen, pistas, PlayerPrefs
```

### Decisiones que se apartan de la especificación (y por qué)

- **Fuente de FMHY**: `raw.githubusercontent.com/fmhy/FMHY/main/docs/video.md` hoy devuelve **404**; FMHY movió el markdown a `fmhy/edit/main/docs/video.md` (espejado en la wiki). El repositorio prueba en orden `fmhy/edit` → wiki → URL original.
- **Marcador de recomendados**: FMHY usa `🌟` (súper) y `⭐` además de `★`; se detectan los tres. `🌐` (índices) va al final y `↪️` (referencias internas) se descarta.
- **`TvLazyRow` / `TvLazyVerticalGrid`** (`tv-foundation`) están **deprecados**: se usan `LazyRow`/`LazyColumn` de Compose Foundation, que ya traen el comportamiento de foco para TV. No se incluye `tv-foundation`.
- **ATRÁS** se maneja con `BackHandler` (no con `onBackPressed`, deprecado); las flechas y OK sí van por `setOnKeyListener` del WebView.
- **El WebView no se destruye al abrir el reproductor**: queda pausado (`onPause` + `pauseTimers` + pausa de `<video>` en todos los frames) dentro del ViewModel del destino, y al volver la página sigue donde estaba.
- **Cookie**: el WebView no la incluye en `requestHeaders`, así que se lee de `CookieManager`. Si falta `Referer`, se usa la URL del último iframe visto (suele ser el reproductor) o la de la página; `Origin` se deriva del `Referer`.

### Fase 2: adblock en Rust

`AdBlockEngine.shouldBlock(url, host, sourceUrl, type)` tiene la misma forma que `adblock::Engine::check_network_request`. Los pasos para enchufar `adblock-rust` vía `cargo-ndk` + UniFFI están documentados en `adblock/AdBlockProvider.kt`; basta con devolver la nueva implementación desde `AdBlockProvider.create()`.

## Limitaciones conocidas

- Streams servidos como `blob:` vía MSE sin un `.m3u8`/`.mpd` visible en red, o como `.mp4` directo, no se interceptan: se reproducen dentro del WebView (el fullscreen HTML5 está soportado).
- Si el manifiesto usa un token de un solo uso, ExoPlayer recibirá 403 al volver a pedirlo; la pantalla de error lo indica.
- La navegación espacial no puede entrar en iframes cross-origin donde el script no se inyectó (WebView sin `DOCUMENT_START_SCRIPT`); en ese caso OK simula un toque nativo en el centro del iframe.
- El WebView manda `X-Requested-With: com.fmhytv` en cada petición. La app intenta quitarlo (`REQUESTED_WITH_HEADER_ALLOW_LIST`), pero el WebView 143 del emulador reporta la feature como no soportada; en una TV con otro WebView puede funcionar (el log debug lo dice al abrir el navegador). Algunos hosts de embeds detectan el WebView (p. ej. con huellas en WebAssembly) y muestran "Remove sandbox attributes on the iframe tag". Los client hints sí se alinean con Chrome de escritorio.
- Los anuncios pop-under rotan dominios con nombres aleatorios: la blocklist de hosts siempre va detrás (motivo de la fase 2 con filtros EasyList).
- A 1920×1080 el viewport CSS es de 960×540 (densidad 2×): varios sitios sirven su layout de tablet/móvil. En NTV, por ejemplo, el selector de fuente queda debajo del reproductor fijo y el anillo de foco no se ve (OK igual abre el selector).
- Subtítulos que el reproductor web obtiene de una API propia (no como archivo `.vtt`/`.srt` en la red) no se pueden pasar al reproductor nativo: para esos, "Usar el reproductor del sitio".
- Si un sitio arranca la reproducción sin ningún OK (autoplay en una página de video abierta directamente), el stream no se captura: se ve en la web.
