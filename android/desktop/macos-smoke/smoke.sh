#!/usr/bin/env bash
# Uso, na sessão gráfica do Mac: bash smoke.sh "/caminho/Zaplaud Nativo.app"
# Abre o app com perfil temporário, entra e sai da tela cheia, zoom, redimensiona, minimiza e restaura.
# Falha com app parado, passo não concluído ou exceção JNI/Java registrada pelo AppKit.
set -euo pipefail
bash "$(dirname "$0")/../../../scripts/device-guard.sh" macos-gui
app=$(cd "$1" && pwd)
here=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d)
trap 'kill "$pid" 2>/dev/null || true; rm -rf "$tmp"' EXIT
clang -dynamiclib -fobjc-arc -framework Cocoa "$here/Smoke.m" -o "$tmp/Smoke.dylib"
runtime="$app/Contents/Resources/runtime"
start=$(date '+%Y-%m-%d %H:%M:%S')
ZAPLAUD_SMOKE=1 DYLD_INSERT_LIBRARIES="$tmp/Smoke.dylib" JNU_APPKIT_TRACE=1 "$runtime/zaplaud" \
    -Djava.home="$runtime" -Djava.awt.headless=false -Dzaplaud.dataDir="$tmp/data" \
    -Dzaplaud.prefsNode="tmp/zaplaud-smoke-$$" -Dzaplaud.keyring=memory >"$tmp/run.log" 2>&1 &
pid=$!
for _ in $(seq 60); do
    sleep 1
    kill -0 "$pid" 2>/dev/null || { cat "$tmp/run.log"; echo "app terminou" >&2; exit 1; }
    grep -q -E '^smoke (ok|falhou)' "$tmp/run.log" && break
done
grep '^smoke' "$tmp/run.log" || true
errors=$(/usr/bin/log show --start "$start" --style compact --predicate "processID == $pid" 2>/dev/null \
    | grep -E 'Bad JNI lookup|JNI Lookup Exception|Java Exception' || true)
grep -v -E '^smoke|^WARNING' "$tmp/run.log" | head -40
[ -z "$errors" ] || { echo "$errors" >&2; exit 1; }
grep -q '^smoke ok' "$tmp/run.log"
