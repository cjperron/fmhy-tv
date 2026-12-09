#!/usr/bin/env bash
# probe.sh <nombre> <url> [espera]: abre el sitio, releva la estructura (survey.js) y prueba una
# secuencia de teclas registrando el elemento enfocado tras cada una (focus.js).
# KEYS="DOWN RIGHT ..." cambia la secuencia. Capturas en tools/shots/.
S="$(cd "$(dirname "$0")" && pwd)"; T="$S/tv.sh"
name="$1"; url="$2"; wait="${3:-12}"
"$T" open "$url" "$wait"
echo "=== $name ($url)"
"$T" shot "p_${name}_0" >/dev/null
echo "survey: $("$T" cdp evalfile "$S/survey.js" 2>&1 | tail -1)"
echo "init  -> $("$T" cdp evalfile "$S/focus.js" 2>&1 | tail -1)"
prev=""; stuck=0
for k in ${KEYS:-DOWN DOWN DOWN RIGHT RIGHT DOWN DOWN LEFT UP}; do
  "$T" key "$k" >/dev/null
  f="$("$T" cdp evalfile "$S/focus.js" 2>&1 | tail -1)"
  [ "$f" = "$prev" ] && stuck=$((stuck+1))
  echo "$k -> $f"; prev="$f"
done
echo "repetidos: $stuck"
"$T" shot "p_${name}_1" >/dev/null
"$T" log 6 | grep -vE 'Blocklist cargada' | cut -c1-260
