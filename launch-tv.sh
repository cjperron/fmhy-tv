#!/usr/bin/env bash
# FMHY-TV · launch-tv.sh
#
# Compila la última versión, levanta el emulador de Android TV con ventana, instala la app y la abre.
# Mientras el emulador está abierto muestra el log de la app en esta terminal.
# Al cerrar la ventana del emulador (o con Ctrl+C acá) se cierra todo: emulador, logcat y, si lo
# arrancó este script, el servidor de adb.
set -uo pipefail

usage() {
  cat <<'EOF'
Uso: ./launch-tv.sh [opciones] [-- argumentos extra para el emulador]

  -u, --url URL   abre ese sitio directo en el navegador de la app (solo build debug)
      --cold      arranque en frío (ignora el snapshot de quick boot)
      --no-build  no compila: instala el APK que ya exista
      --no-logcat no muestra el log de la app en esta terminal
      --verbose   incluye en el log los hosts que bloquea el adblock
      --headless  sin ventana (pruebas automáticas)
  -h, --help      esta ayuda

Variables: AVD=nombre usa otro AVD (por defecto fmhy_tv).
           GPU=modo   renderer del emulador (por defecto swangle, por software). Con GPU=host el
                      emulador se cae al reproducir video en este equipo (driver radeonsi).
Ejemplos:
  ./launch-tv.sh
  ./launch-tv.sh --url https://cno.to/
  ./launch-tv.sh -- -memory 6144
EOF
}

PROJECT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
AVD="${AVD:-fmhy_tv}"
# Con la GPU del host, el decodificador H.264 del emulador (c2.goldfish.h264.decoder) hace que qemu
# muera con SIGSEGV en cuanto empieza un video. SwiftShader vía ANGLE es estable.
GPU="${GPU:-swangle}"
PKG=com.fmhytv
APK="$PROJECT/app/build/outputs/apk/debug/app-debug.apk"
RUN_DIR="$PROJECT/build/launch-tv"
EMU_LOG="$RUN_DIR/emulator.log"
BOOT_TIMEOUT=300
LOG_TAGS=(TvBrowser:V AdBlock:V Player:V ExoPlayerImplInternal:E AndroidRuntime:E)
# Avisos inofensivos del JDK nuevo con el que corre el cliente de Gradle, y del SDK.
GRADLE_NOISE='^WARNING: (A restricted method|java\.lang\.System::load|Restricted methods|Use --enable-native-access)|SDK processing|SDK XML version|^[[:space:]]*$'

if [[ -t 1 ]]; then
  B=$'\e[1m' G=$'\e[32m' Y=$'\e[33m' R=$'\e[31m' N=$'\e[0m'
else
  B='' G='' Y='' R='' N=''
fi
step() { printf '%s==>%s %s\n' "$B$G" "$N" "$*"; }
warn() { printf '%s!! %s%s\n' "$B$Y" "$*" "$N" >&2; }
die()  { printf '%sxx %s%s\n' "$B$R" "$*" "$N" >&2; exit 1; }

# ------------------------------------------------------------------------------------------------
# Opciones
# ------------------------------------------------------------------------------------------------
URL='' COLD=0 BUILD=1 LOGCAT=1 VERBOSE=0 HEADLESS=0
EXTRA=()
while (($#)); do
  case "$1" in
    -u|--url) [[ $# -ge 2 ]] || die "--url necesita una URL"; URL="$2"; shift 2 ;;
    --cold) COLD=1; shift ;;
    --no-build) BUILD=0; shift ;;
    --no-logcat) LOGCAT=0; shift ;;
    --verbose) VERBOSE=1; shift ;;
    --headless) HEADLESS=1; shift ;;
    -h|--help) usage; exit 0 ;;
    --) shift; EXTRA=("$@"); break ;;
    *) usage >&2; die "Opción desconocida: $1" ;;
  esac
done

# ------------------------------------------------------------------------------------------------
# SDK: el de local.properties (o ~/Android/Sdk). Se fijan las dos variables al mismo valor porque
# el paquete del sistema en /opt/android-sdk exporta las suyas y Gradle aborta si difieren.
# ------------------------------------------------------------------------------------------------
SDK=''
[[ -f "$PROJECT/local.properties" ]] && SDK="$(sed -n 's/^sdk\.dir=//p' "$PROJECT/local.properties" | tail -n 1)"
[[ -n "$SDK" && -x "$SDK/emulator/emulator" ]] || SDK="$HOME/Android/Sdk"
export ANDROID_HOME="$SDK" ANDROID_SDK_ROOT="$SDK"
ADB="$SDK/platform-tools/adb"
EMULATOR="$SDK/emulator/emulator"

[[ -x "$EMULATOR" ]] || die "No encuentro el emulador en $EMULATOR (instalalo con: sdkmanager emulator)"
[[ -x "$ADB" ]] || die "No encuentro adb en $ADB (instalalo con: sdkmanager platform-tools)"
AVDS="$("$EMULATOR" -list-avds 2>/dev/null)"
grep -qx -- "$AVD" <<<"$AVDS" || die "No existe el AVD '$AVD'. Disponibles: $(paste -sd ' ' <<<"$AVDS")"
[[ -r /dev/kvm && -w /dev/kvm ]] || warn "/dev/kvm no es accesible: el emulador va a ir lentísimo o no va a arrancar."
if ((!HEADLESS)) && [[ -z "${DISPLAY:-}" && -z "${WAYLAND_DISPLAY:-}" ]]; then
  die "No hay sesión gráfica (DISPLAY vacío): corré el script desde el escritorio o usá --headless."
fi

# ------------------------------------------------------------------------------------------------
# Limpieza: se ejecuta SIEMPRE al salir (ventana cerrada, Ctrl+C, error o fin normal)
# ------------------------------------------------------------------------------------------------
EMU_PID='' SERIAL='' LOGCAT_PID='' ADB_STARTED=0 CLEANED=0

emu_alive() { [[ -n "$EMU_PID" ]] && kill -0 "$EMU_PID" 2>/dev/null; }

cleanup() {
  local rc=$?
  ((CLEANED)) && return
  CLEANED=1
  trap '' INT TERM HUP # que un segundo Ctrl+C no deje el emulador a medio cerrar
  [[ -n "$LOGCAT_PID" ]] && kill "$LOGCAT_PID" 2>/dev/null
  if emu_alive; then
    step "Cerrando el emulador…"
    # Apagado ordenado por la consola (como cerrar la ventana); si no responde, a la fuerza.
    if timeout 5 "$ADB" -s "$SERIAL" emu kill >/dev/null 2>&1; then
      for _ in $(seq 60); do emu_alive || break; sleep 0.5; done
    fi
    if emu_alive; then
      warn "El emulador no respondió; forzando el cierre."
      kill -TERM -- "-$EMU_PID" 2>/dev/null
      sleep 3
      emu_alive && kill -KILL -- "-$EMU_PID" 2>/dev/null
    fi
  fi
  # Restos de su grupo de procesos (crash handler, etc.) aunque el emulador haya salido solo.
  [[ -n "$EMU_PID" ]] && kill -TERM -- "-$EMU_PID" 2>/dev/null
  if ((ADB_STARTED)); then
    "$ADB" kill-server >/dev/null 2>&1
  fi
  case $rc in
    0 | 130 | 143) step "Todo cerrado." ;; # fin normal, Ctrl+C o kill
    *) warn "Terminado con error (código $rc)." ;;
  esac
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

# ------------------------------------------------------------------------------------------------
# adb y una instancia previa del mismo AVD (dos instancias del mismo AVD no pueden convivir)
# ------------------------------------------------------------------------------------------------
port_busy() { (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null; }

port_busy 5037 || ADB_STARTED=1
"$ADB" start-server >/dev/null 2>&1 || die "No se pudo iniciar el servidor de adb."

serial_of_avd() {
  local s name
  for s in $("$ADB" devices | awk '/^emulator-[0-9]+/ {print $1}'); do
    name="$("$ADB" -s "$s" emu avd name 2>/dev/null | awk 'NR == 1' | tr -d '\r')"
    [[ "$name" == "$AVD" ]] && { echo "$s"; return 0; }
  done
  return 1
}

avd_pids() {
  local p cmd
  for p in $(pgrep -x 'emulator|qemu-system-x86' 2>/dev/null); do
    cmd="$(tr '\0' ' ' <"/proc/$p/cmdline" 2>/dev/null)"
    [[ "$cmd" =~ -avd\ $AVD( |$) ]] && echo "$p"
  done
}

if old="$(serial_of_avd)" || [[ -n "$(avd_pids)" ]]; then
  warn "El AVD '$AVD' ya está abierto${old:+ en $old} (quizá sin ventana)."
  if [[ -t 0 ]]; then
    read -r -p "¿Cerrarlo y relanzarlo? [S/n] " ans
    [[ -z "$ans" || "$ans" =~ ^[sSyY] ]] || die "Cancelado."
  else
    die "Cerralo primero${old:+ (adb -s $old emu kill)}."
  fi
  [[ -n "$old" ]] && timeout 5 "$ADB" -s "$old" emu kill >/dev/null 2>&1
  for _ in $(seq 60); do [[ -z "$(avd_pids)" ]] && break; sleep 0.5; done
  [[ -z "$(avd_pids)" ]] || die "La instancia anterior no se cerró (PIDs: $(avd_pids | paste -sd ' '))."
fi

# Puerto explícito: así se sabe de antemano el serial (emulator-PUERTO) aunque haya otros emuladores.
PORT=''
for p in $(seq 5554 2 5584); do
  if ! port_busy "$p" && ! port_busy $((p + 1)); then PORT=$p; break; fi
done
[[ -n "$PORT" ]] || die "No hay puertos libres para el emulador (5554-5585)."
SERIAL="emulator-$PORT"

# ------------------------------------------------------------------------------------------------
# Emulador (arranca mientras se compila)
# ------------------------------------------------------------------------------------------------
EMU_ARGS=(-avd "$AVD" -port "$PORT" -no-boot-anim -gpu "$GPU")
((COLD)) && EMU_ARGS+=(-no-snapshot-load)
((HEADLESS)) && EMU_ARGS+=(-no-window -no-audio)
EMU_ARGS+=("${EXTRA[@]}")

mkdir -p "$RUN_DIR"
[[ -f "$EMU_LOG" ]] && mv -f "$EMU_LOG" "$RUN_DIR/emulator.prev.log" # el de la sesión anterior
step "Levantando el emulador '$AVD' en $SERIAL (log: ${EMU_LOG#"$PROJECT"/})"
# setsid: grupo de procesos propio, para que Ctrl+C lo maneje la limpieza (apagado ordenado) y
# para poder terminar también a sus hijos.
setsid "$EMULATOR" "${EMU_ARGS[@]}" >"$EMU_LOG" 2>&1 </dev/null &
EMU_PID=$!
STARTED_AT=$SECONDS

# ------------------------------------------------------------------------------------------------
# Compilación
# ------------------------------------------------------------------------------------------------
if ((BUILD)); then
  step "Compilando la última versión (assembleDebug)…"
  (cd "$PROJECT" && ./gradlew assembleDebug --console=plain -q) 2>&1 | grep -vE "$GRADLE_NOISE"
  ((PIPESTATUS[0] == 0)) || die "Falló la compilación."
fi
[[ -f "$APK" ]] || die "No existe $APK (¿probaste sin --no-build?)."

# ------------------------------------------------------------------------------------------------
# Arranque, instalación y lanzamiento
# ------------------------------------------------------------------------------------------------
step "Esperando que arranque Android…"
deadline=$((SECONDS + BOOT_TIMEOUT))
until [[ "$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; do
  if ! emu_alive; then
    tail -n 15 "$EMU_LOG" >&2
    die "El emulador se cerró antes de terminar de arrancar (log completo: $EMU_LOG)."
  fi
  ((SECONDS < deadline)) || die "Android no terminó de arrancar en ${BOOT_TIMEOUT}s (log: $EMU_LOG)."
  sleep 1
done
step "Android listo en $((SECONDS - STARTED_AT)) s."
# Sin esto, con la pantalla apagada Android entra en Doze y corta la red de las apps
# (los sitios fallan con net::ERR_INTERNET_DISCONNECTED). stayon: siempre encendido mientras está enchufado.
"$ADB" -s "$SERIAL" shell 'input keyevent KEYCODE_WAKEUP; svc power stayon true' >/dev/null 2>&1

# Justo después del arranque el gestor de paquetes puede no estar listo todavía: se reintenta.
step "Instalando la app…"
for try in 1 2 3 4 5; do
  if out="$("$ADB" -s "$SERIAL" install -r "$APK" 2>&1)" && [[ "$out" == *Success* ]]; then break; fi
  ((try == 5)) && die "No se pudo instalar el APK: $out"
  sleep 3
done

LAUNCH=(shell am start -W -n "$PKG/.MainActivity")
if [[ -n "$URL" ]]; then
  # adb shell pasa todo por el shell del dispositivo: comillas simples para que '&' o '?' no se rompan.
  LAUNCH+=(--es url "'${URL//\'/\'\\\'\'}'")
fi
((LOGCAT)) && "$ADB" -s "$SERIAL" logcat -c >/dev/null 2>&1
step "Abriendo FMHY-TV${URL:+ en $URL}…"
"$ADB" -s "$SERIAL" "${LAUNCH[@]}" >/dev/null 2>&1 || warn "No se pudo abrir la app (abrila desde el launcher)."

if ((LOGCAT)); then
  if ((VERBOSE)); then
    "$ADB" -s "$SERIAL" logcat -v time -s "${LOG_TAGS[@]}" 2>/dev/null &
  else
    "$ADB" -s "$SERIAL" logcat -v time -s "${LOG_TAGS[@]}" 2>/dev/null > >(grep --line-buffered -v 'Bloqueado:') &
  fi
  LOGCAT_PID=$!
fi

if ((HEADLESS)); then
  step "Listo (sin ventana). Ctrl+C para cerrar todo."
else
  step "Listo. Cerrá la ventana del emulador (o Ctrl+C acá) para cerrar todo."
fi

# ------------------------------------------------------------------------------------------------
# Esperar a que se cierre el emulador
# ------------------------------------------------------------------------------------------------
wait "$EMU_PID"
EMU_RC=$?
if ((EMU_RC > 128)); then
  tail -n 8 "$EMU_LOG" >&2
  warn "El emulador se cayó (señal $((EMU_RC - 128))$( ((EMU_RC == 139)) && echo ', SIGSEGV')). Log: $EMU_LOG"
elif ((EMU_RC != 0)); then
  warn "El emulador terminó con código $EMU_RC (log: $EMU_LOG)."
fi
step "Emulador cerrado."
exit 0
