#!/usr/bin/env bash
# FMHY-TV · setup.sh: baja lo necesario para compilar (Linux).
#   · un JDK 17–23 (Gradle 8.13 no corre sobre JDK 24+); si no hay uno en el sistema, baja Temurin 21
#   · el Android SDK (platform-tools, platforms;android-35, build-tools;35.0.0) en $ANDROID_HOME o ~/Android/Sdk
# Con --emulator, además el emulador, la imagen de Android TV y el AVD fmhy_tv que usa launch-tv.sh.
# Las librerías de la app las baja ./gradlew solo en la primera compilación.
# Se puede correr las veces que haga falta: lo que ya está instalado no se vuelve a bajar.
set -euo pipefail
cd "$(dirname "$0")"

EMU=0
case "${1:-}" in
  '') ;;
  --emulator) EMU=1 ;;
  *) echo "Uso: ./setup.sh [--emulator]"; exit 1 ;;
esac

LOCAL_JDK="$HOME/.local/share/fmhy-tv/jdk-21"
TOOLS_ZIP="https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip"
TV_IMAGE="system-images;android-36;android-tv;x86_64"
PACKAGES=("platform-tools" "platforms;android-35" "build-tools;35.0.0")

say() { printf '\e[1;32m==>\e[0m %s\n' "$*"; }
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
GRADLE_PROPS="${GRADLE_USER_HOME:-$HOME/.gradle}/gradle.properties"
if ! jdk_ok "$DEFAULT_JDK" && ! grep -qs '^org.gradle.java.home=' "$GRADLE_PROPS"; then
  mkdir -p "$(dirname "$GRADLE_PROPS")"
  echo "org.gradle.java.home=$JDK" >>"$GRADLE_PROPS"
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
