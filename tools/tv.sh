#!/usr/bin/env bash
# Atajos para probar FMHY-TV en el emulador.
#   tv.sh key RIGHT DOWN CENTER ...   (nombres de KEYCODE_DPAD_* o KEYCODE_* completos)
#   tv.sh shot <nombre>               (captura a shots/<nombre>.png)
#   tv.sh fwd                         (adb forward del devtools del WebView a :9222)
#   tv.sh cdp <args de cdp.mjs>
#   tv.sh open <url> [espera]         (solo debug: abre la app directo en esa URL y conecta CDP)
#   tv.sh log [n]                     (logcat de la app, sin ruido)
# Requiere un build debug instalado (WebView depurable) y node >= 22 (WebSocket nativo) para cdp.
export PATH="$HOME/Android/Sdk/platform-tools:$PATH"
D="$(cd "$(dirname "$0")" && pwd)"
case "$1" in
  key)
    shift
    for k in "$@"; do
      case "$k" in
        UP|DOWN|LEFT|RIGHT|CENTER) code="KEYCODE_DPAD_$k" ;;
        BACK|ENTER|HOME) code="KEYCODE_$k" ;;
        LONGCENTER) adb shell input keyevent --longpress KEYCODE_DPAD_CENTER; sleep 0.8; continue ;;
        *) code="$k" ;;
      esac
      adb shell input keyevent "$code"; sleep "${KEY_DELAY:-0.7}"
    done ;;
  shot)
    mkdir -p "$D/shots"; adb exec-out screencap -p > "$D/shots/$2.png"; echo "$D/shots/$2.png" ;;
  fwd)
    pid=$(adb shell pidof com.fmhytv | tr -d '\r')
    adb forward --remove-all >/dev/null 2>&1
    adb forward tcp:9222 "localabstract:webview_devtools_remote_$pid" ;;
  cdp)
    shift; node "$D/cdp.mjs" "$@" ;;
  open)
    adb shell am force-stop com.fmhytv; adb logcat -c
    adb shell am start -n com.fmhytv/.MainActivity --es url "$2" >/dev/null
    sleep "${3:-9}"; "$D/tv.sh" fwd >/dev/null ;;
  log)
    pid=$(adb shell pidof com.fmhytv | tr -d '\r')
    adb logcat -d --pid="$pid" | grep -E 'TvBrowser|AdBlock|AndroidRuntime|FATAL|chromium.*(Uncaught|Error)' | tail -"${2:-40}" ;;
  *)
    sed -n '2,12p' "$0" ;;
esac
