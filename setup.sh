#!/usr/bin/env bash
# FMHY-TV · setup.sh: baja lo necesario para compilar (Linux).
#   · un JDK 17–23 (Gradle 8.13 no corre sobre JDK 24+); si no hay uno en el sistema, baja Temurin 21
#   · el Android SDK (platform-tools, platforms;android-35, build-tools;35.0.0) en $ANDROID_HOME o ~/Android/Sdk
# Con --emulator, además el emulador, la imagen de Android TV y el AVD fmhy_tv que usa launch-tv.sh.
# Las librerías de la app las baja ./gradlew solo en la primera compilación.
# Se puede correr las veces que haga falta: lo que ya está instalado no se vuelve a bajar.
#
# Con --uninstall deshace todo: borra lo compilado, el SDK, el JDK que bajó, lo que bajó Gradle,
# el emulador y su AVD, y la config local, y deja el repo como recién clonado. Antes muestra la
# lista y pide confirmación (--yes la saltea).
set -euo pipefail
cd "$(dirname "$0")"

usage() { echo "Uso: ./setup.sh [--emulator]   ·   ./setup.sh --uninstall [--yes]"; exit 1; }
EMU=0 UNINSTALL=0 YES=0
for arg in "$@"; do
  case "$arg" in
    --emulator) EMU=1 ;;
    --uninstall) UNINSTALL=1 ;;
    -y | --yes) YES=1 ;;
    *) usage ;;
  esac
done
((UNINSTALL ? EMU : YES)) && usage

LOCAL_DIR="$HOME/.local/share/fmhy-tv"
LOCAL_JDK="$LOCAL_DIR/jdk-21"
TOOLS_ZIP="https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip"
TV_IMAGE="system-images;android-36;android-tv;x86_64"
PACKAGES=("platform-tools" "platforms;android-35" "build-tools;35.0.0")
GRADLE_HOME="${GRADLE_USER_HOME:-$HOME/.gradle}"
GRADLE_PROPS="$GRADLE_HOME/gradle.properties"
# Marca la línea que este script agrega a gradle.properties, para que --uninstall la encuentre.
GRADLE_MARK='# fmhy-tv: JDK para Gradle (lo agregó setup.sh; ./setup.sh --uninstall lo saca)'

say() { printf '\e[1;32m==>\e[0m %s\n' "$*"; }

# --- Desinstalar -------------------------------------------------------------------------------
uninstall() {
  local repo home sdk android_home ans p i paths
  repo="$(pwd -P)"
  home="$(realpath -m -- "$HOME")"
  tilde() { local r; r="$(realpath -ms -- "$1")"; [[ "$r" == "$home"/* ]] && echo "~${r#"$home"}" || echo "$r"; }
  # Nunca se borra /, el HOME, el repo ni una carpeta que lo contenga.
  forbidden() { local r; r="$(realpath -m -- "$1")"; [[ "$r" == / || "$r" == "$home" || "$repo/" == "$r/"* ]]; }

  # El SDK que usa el proyecto: el de local.properties, si no $ANDROID_HOME, si no ~/Android/Sdk.
  sdk=''
  [[ ! -f local.properties ]] || sdk="$(sed -n 's/^sdk\.dir=//p' local.properties | tail -n 1)"
  [[ -n "$sdk" ]] || sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
  android_home="${ANDROID_USER_HOME:-$HOME/.android}"

  # Lo que se va a borrar, en grupos: descripción + rutas (solo cuentan las que existen).
  local labels=() groups=() all=()
  item() {
    local label="$1" found=() q; shift
    for q in "$@"; do [[ -e "$q" || -L "$q" ]] && found+=("$q"); done
    ((${#found[@]})) || return 0
    labels+=("$label")
    groups+=("$(printf '%s\x1f' "${found[@]}")")
    all+=("${found[@]}")
  }

  local repo_junk=(build app/build .gradle .kotlin .cxx app/.cxx .externalNativeBuild captures tools/shots)
  local shown=() d
  for d in "${repo_junk[@]}"; do [[ -e "$d" ]] && shown+=("$d/"); done
  item "Repo: lo compilado, caches y capturas (${shown[*]:-})" "${repo_junk[@]}"
  item "Repo: local.properties" local.properties
  item "JDK 21 que bajó setup.sh ($(tilde "$LOCAL_DIR"))" "$LOCAL_DIR"

  local skip_sdk=''
  if [[ -e "$sdk" ]]; then
    if forbidden "$sdk"; then
      skip_sdk="es el HOME o contiene el repo"
    elif [[ ! -e "$sdk/platform-tools" && ! -e "$sdk/cmdline-tools" && ! -e "$sdk/platforms" &&
      ! -e "$sdk/build-tools" && ! -e "$sdk/licenses" ]]; then
      skip_sdk="no parece un Android SDK"
    elif [[ ! -w "$sdk" ]]; then
      skip_sdk="no es tuyo (es del sistema)"
    else
      item "Android SDK ($(tilde "$sdk")): compartido con Android Studio y cualquier otro proyecto Android" "$sdk"
    fi
  fi

  # De ~/.gradle todo menos la configuración del usuario (gradle.properties, init.d, init.gradle*).
  local gradle_stuff=()
  if [[ -d "$GRADLE_HOME" ]]; then
    for p in "$GRADLE_HOME"/* "$GRADLE_HOME"/.[!.]*; do
      [[ -e "$p" ]] || continue
      case "${p##*/}" in gradle.properties | init.d | init.gradle | init.gradle.kts) ;; *) gradle_stuff+=("$p") ;; esac
    done
  fi
  item "Gradle: la distribución, las librerías que bajó y los daemons ($(tilde "$GRADLE_HOME"), salvo tu configuración): compartido con otros proyectos Gradle" "${gradle_stuff[@]}"

  local avds=()
  for p in "$android_home"/avd/*.ini; do [[ -e "$p" && "${p##*/}" != fmhy_tv.ini ]] && avds+=("$(basename "$p" .ini)"); done
  item "Emulador y herramientas de Android: AVD fmhy_tv${avds[*]:+ (y también los AVDs: ${avds[*]})}, claves de adb y de firma debug, ajustes ($(tilde "$android_home"), ~/.config/.android, …)" \
    "$android_home" "$HOME/.config/.android" "$HOME/.config/Android Open Source Project" \
    "$HOME/.emulator_console_auth_token" "$HOME/.java/.userPrefs/google"
  item "Daemon de Kotlin (~/.local/share/kotlin)" "$HOME/.local/share/kotlin"

  # La línea que setup.sh agregó a gradle.properties (o una vieja, sin marca, que apunte al JDK bajado).
  local fix_props=0
  if grep -qsxF -e "$GRADLE_MARK" -e "org.gradle.java.home=$LOCAL_JDK" "$GRADLE_PROPS"; then fix_props=1; fi

  if ((${#labels[@]} == 0 && !fix_props)); then
    say "No hay nada que borrar: el repo ya está limpio."
    [[ -z "$skip_sdk" ]] || echo "    No se toca el SDK de $sdk: $skip_sdk."
    return 0
  fi

  say "Esto borra lo que dejaron setup.sh, Gradle y el emulador, y deja el repo como recién clonado:"
  for i in "${!labels[@]}"; do
    IFS=$'\x1f' read -ra paths <<<"${groups[$i]}"
    printf '  %7s  %s\n' "$(du -sch -- "${paths[@]}" 2>/dev/null | tail -n 1 | cut -f1)" "${labels[$i]}"
  done
  ((!fix_props)) || printf '  %7s  %s\n' '' "La línea org.gradle.java.home que agregó setup.sh en $(tilde "$GRADLE_PROPS")"
  ((${#all[@]} == 0)) || printf '  %7s  %s\n' "$(du -sch -- "${all[@]}" 2>/dev/null | tail -n 1 | cut -f1)" 'en total'
  [[ -z "$skip_sdk" ]] || echo "  No se toca el SDK de $sdk: $skip_sdk."
  echo "  Antes frena el emulador, adb y los daemons de Gradle y Kotlin que corran desde ahí."
  if [[ -e "$android_home/adbkey" || -e "$HOME/.config/.android/debug.keystore" || -e "$android_home/debug.keystore" ]]; then
    echo "  Ojo: con la clave de adb nueva la TV pide autorizar la PC otra vez, y la app que ya está en la TV"
    echo "  no se actualiza con un APK firmado con la clave nueva: antes hay que hacer adb uninstall com.fmhytv."
  fi

  if ((!YES)); then
    [[ -t 0 ]] || { echo "No hay terminal para confirmar: corré ./setup.sh --uninstall --yes"; exit 1; }
    read -rp "¿Borrar todo esto? [s/N] " ans
    [[ "$ans" == [sSyY]* ]] || { echo "No se borró nada."; return 0; }
  fi

  # Frena lo que corre desde lo que se va a borrar: emulador, adb y el JDK bajado (por su ejecutable)
  # y los daemons de Gradle y Kotlin (java con ~/.gradle en la línea de comandos). Si siguieran vivos,
  # volverían a escribir ahí al cerrarse.
  local roots=("$LOCAL_DIR") pids=() pid exe
  [[ -n "$skip_sdk" ]] || roots+=("$(realpath -m -- "$sdk")")
  for pid in /proc/[0-9]*; do
    pid="${pid#/proc/}"
    [[ "$pid" != "$$" ]] && exe="$(readlink "/proc/$pid/exe" 2>/dev/null)" || continue
    for d in "${roots[@]}"; do [[ "$exe" == "$d"/* ]] && { pids+=("$pid"); continue 2; }; done
    [[ "${exe##*/}" == java ]] && tr '\0' '\n' <"/proc/$pid/cmdline" 2>/dev/null | grep -qF -- "$GRADLE_HOME/" &&
      pids+=("$pid")
  done
  if ((${#pids[@]})); then
    kill "${pids[@]}" 2>/dev/null || true
    alive() { local q; for q in "$@"; do kill -0 "$q" 2>/dev/null && return 0; done; return 1; }
    for i in {1..50}; do alive "${pids[@]}" || break; sleep 0.1; done
    kill -9 "${pids[@]}" 2>/dev/null || true
  fi

  for p in "${all[@]}"; do
    if forbidden "$p"; then echo "  No borro $p: es el HOME o contiene el repo."; else rm -rf -- "$p"; fi
  done

  if ((fix_props)); then
    awk -v mark="$GRADLE_MARK" -v old="org.gradle.java.home=$LOCAL_JDK" \
      '$0 == mark { drop = 1; next } drop { drop = 0; next } $0 == old { next } { print }' \
      "$GRADLE_PROPS" >"$GRADLE_PROPS.tmp"
    if grep -q '[^[:space:]]' "$GRADLE_PROPS.tmp"; then mv "$GRADLE_PROPS.tmp" "$GRADLE_PROPS"; else rm -f "$GRADLE_PROPS.tmp" "$GRADLE_PROPS"; fi
  fi
  # Carpetas que quedaron vacías (las preferencias de Java sin nodos solo tienen sus archivos de lock).
  if [[ -d "$HOME/.java/.userPrefs" && -z "$(find "$HOME/.java/.userPrefs" -mindepth 1 -type d -print -quit)" ]]; then
    rm -rf -- "$HOME/.java/.userPrefs"
  fi
  rmdir "$GRADLE_HOME" "$HOME/Android" "$HOME/.java" 2>/dev/null || true

  say "Listo: quedó el repo como recién clonado. Para volver a instalar: ./setup.sh"
  if [[ -d .git ]] && command -v git >/dev/null; then
    local left; left="$(git status --short --ignored)"
    [[ -z "$left" ]] || printf '    Quedan sin tocar en el repo (tuyos, no del setup ni de la compilación):\n%s\n' "$(sed 's/^/      /' <<<"$left")"
  fi
  echo "    Si agregaste JAVA_HOME o ANDROID_HOME a la config de tu shell, sacalo a mano."
}

if ((UNINSTALL)); then uninstall; exit 0; fi

for cmd in curl tar unzip; do
  command -v "$cmd" >/dev/null || { echo "Falta '$cmd': instalalo con el gestor de paquetes."; exit 1; }
done

# --- JDK ---------------------------------------------------------------------------------------
jdk_ok() { # $1 = JAVA_HOME candidato: tiene javac y es 17–23
  [[ -x "$1/bin/javac" ]] || return 1
  local v
  v="$("$1/bin/java" -version 2>&1 | sed -nE '1s/.*version "([0-9]+).*/\1/p')"
  [[ -n "$v" ]] && ((v >= 17 && v <= 23))
}

DEFAULT_JDK="${JAVA_HOME:-}"
if [[ -z "$DEFAULT_JDK" ]] && command -v java >/dev/null; then
  DEFAULT_JDK="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
fi

JDK=''
for candidate in "$DEFAULT_JDK" /usr/lib/jvm/* /opt/android-studio/jbr "$LOCAL_JDK"; do
  if jdk_ok "$candidate"; then JDK="$candidate"; break; fi
done
if [[ -z "$JDK" ]]; then
  say "Descargando JDK 21 (Temurin) en $LOCAL_JDK"
  arch="$(uname -m)"; [[ "$arch" == x86_64 ]] && arch=x64
  rm -rf "$LOCAL_JDK" && mkdir -p "$LOCAL_JDK"
  curl -fL "https://api.adoptium.net/v3/binary/latest/21/ga/linux/$arch/jdk/hotspot/normal/eclipse" |
    tar xz -C "$LOCAL_JDK" --strip-components=1
  JDK="$LOCAL_JDK"
fi
say "JDK: $JDK"

# Si el JDK por defecto no sirve, Gradle usa este (sin pisar una configuración que ya exista).
if ! jdk_ok "$DEFAULT_JDK" && ! grep -qs '^org.gradle.java.home=' "$GRADLE_PROPS"; then
  mkdir -p "$GRADLE_HOME"
  [[ ! -s "$GRADLE_PROPS" || -z "$(tail -c 1 "$GRADLE_PROPS")" ]] || echo >>"$GRADLE_PROPS"
  printf '%s\norg.gradle.java.home=%s\n' "$GRADLE_MARK" "$JDK" >>"$GRADLE_PROPS"
  say "Gradle va a usar ese JDK (org.gradle.java.home en $GRADLE_PROPS)"
fi

# --- Android SDK -------------------------------------------------------------------------------
SDK="$HOME/Android/Sdk"
[[ -n "${ANDROID_HOME:-}" && -w "${ANDROID_HOME}" ]] && SDK="$ANDROID_HOME"
export JAVA_HOME="$JDK" ANDROID_HOME="$SDK" ANDROID_SDK_ROOT="$SDK"
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"

if [[ ! -x "$SDKMANAGER" ]]; then
  say "Descargando las command-line tools de Android en $SDK"
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  curl -fL -o "$tmp/tools.zip" "$TOOLS_ZIP"
  unzip -q "$tmp/tools.zip" -d "$tmp"
  mkdir -p "$SDK/cmdline-tools"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
fi

((EMU)) && PACKAGES+=("emulator" "$TV_IMAGE")
say "Instalando en el SDK: ${PACKAGES[*]}"
say "(si pregunta por licencias, leelas y respondé y)"
"$SDKMANAGER" --sdk_root="$SDK" --install "${PACKAGES[@]}"

if [[ ! -f local.properties ]]; then
  echo "sdk.dir=$SDK" >local.properties
  say "Creado local.properties (sdk.dir=$SDK)"
fi

# --- Emulador (opcional) -----------------------------------------------------------------------
if ((EMU)) && ! "$SDK/emulator/emulator" -list-avds 2>/dev/null | grep -x fmhy_tv >/dev/null; then
  say "Creando el AVD fmhy_tv"
  AVDMANAGER="$SDK/cmdline-tools/latest/bin/avdmanager"
  echo no | "$AVDMANAGER" create avd -n fmhy_tv -k "$TV_IMAGE" -d tv_1080p
  # Flechas del teclado como D-pad, GPU por software (la del host crashea con video) y 4 GB de RAM.
  cfg="$("$AVDMANAGER" list avd | sed -nE 's/^ *Path: (.*fmhy_tv\.avd)$/\1/p')/config.ini"
  sed -i '/^hw\.keyboard=/d; /^hw\.gpu\./d; /^hw\.ramSize=/d' "$cfg"
  printf 'hw.keyboard=yes\nhw.gpu.enabled=yes\nhw.gpu.mode=swangle\nhw.ramSize=4096\n' >>"$cfg"
fi

say "Listo. Compilar: ./gradlew assembleDebug$( ((EMU)) && echo '   ·   Emulador: ./launch-tv.sh')"
[[ -n "$DEFAULT_JDK" ]] || echo "Ojo: no hay 'java' en el PATH. Agregá a tu shell: export JAVA_HOME=$JDK"
