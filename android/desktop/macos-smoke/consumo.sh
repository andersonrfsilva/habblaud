#!/usr/bin/env bash
# Uso (Mac na tomada, sem uso): bash consumo.sh "/caminho/Zaplaud Nativo.app" "V0|" "V1|-Dsun.java2d.metal=false -Dsun.java2d.opengl=true" ...
# Fecha o Zaplaud Nativo, sobe cada variante com o perfil real pela sessão gráfica (Chaveiro), mede repouso,
# rolagem e a janela escondida (minimizada; fechada com ZAPLAUD_CONSUMO_FECHAR=1), e reabre o app no fim.
# Uma linha por variante.
set -euo pipefail
bash "$(dirname "$0")/../../../scripts/device-guard.sh" macos-gui
app=$(cd "$1" && pwd); shift
here=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d)
uid=$(id -u)
label=br.com.xlinx.zaplaud.consumo
runtime="$app/Contents/Resources/runtime"
profile="$HOME/Library/Application Support/Zaplaud Nativo"
# Só o essencial do lançador; as flags do Skiko vão na variante (copie as do lançador para medir o app como está).
base=(-Djava.home="$runtime" -Djava.awt.headless=false -Dzaplaud.dataDir="$profile/data"
    -Dzaplaud.prefsNode=br/com/xlinx/zaplaud-nativo -Xmx256m)
trap 'launchctl bootout "gui/$uid/$label" 2>/dev/null || true; rm -rf "$tmp"; open "$app"' EXIT
clang -dynamiclib -fobjc-arc -framework Cocoa "$here/Scroll.m" -o "$tmp/Scroll.dylib"

running() { pgrep -f "$runtime/zaplaud" || true; }
cpu() { ps -o time= -p "$1" | awk -F'[:.]' '{print ($1*60+$2)+$3/100}'; }
wakeups() { top -l 4 -s 5 -pid "$1" -stats pid,idlew | awk -v p="$1" '$1==p {gsub(/\+|-/,"",$2); n++; if (n>1) s+=$2} END {printf "%.0f", s/(n-1)}'; }
mem() { footprint -p "$1" 2>/dev/null | awk '/Footprint:/ {f=$4" "$5} /IOAccelerator \(graphics\)/ {a=$1$2} /IOSurface$/ {s=$1$2} END {printf "%s gpu=%s surf=%s", f, a, s}'; }

osascript -e 'quit app "Zaplaud Nativo"' 2>/dev/null || true
for _ in $(seq 20); do [ -z "$(running)" ] && break; sleep 1; done
[ -z "$(running)" ] || { echo "Zaplaud Nativo não fechou" >&2; exit 1; }

for variant in "$@"; do
    name=${variant%%|*}; read -r -a flags <<< "${variant#*|}"
    log="$tmp/$name.log"
    {
        echo '<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict>'
        echo "<key>Label</key><string>$label</string><key>ProgramArguments</key><array>"
        # ${x+...}: o bash 3.2 do macOS trata array vazio como não definido sob set -u.
        for a in "$runtime/zaplaud" "${base[@]}" ${flags[@]+"${flags[@]}"}; do printf '<string>%s</string>' "$a"; done
        echo "</array><key>EnvironmentVariables</key><dict><key>DYLD_INSERT_LIBRARIES</key><string>$tmp/Scroll.dylib</string>"
        echo "<key>ZAPLAUD_CONSUMO</key><string>1</string>"
        [ -z "${ZAPLAUD_CONSUMO_FECHAR:-}" ] || echo "<key>ZAPLAUD_CONSUMO_FECHAR</key><string>1</string>"
        echo "</dict><key>RunAtLoad</key><true/>"
        echo "<key>StandardErrorPath</key><string>$log</string></dict></plist>"
    } > "$tmp/$label.plist"
    launchctl bootstrap "gui/$uid" "$tmp/$label.plist"
    for _ in $(seq 60); do grep -q '^consumo janela' "$log" 2>/dev/null && break; sleep 1; done
    pid=$(running)
    [ -n "$pid" ] && grep -q '^consumo janela' "$log" || { echo "$name: não abriu"; cat "$log"; launchctl bootout "gui/$uid/$label" || true; continue; }
    sleep 40
    c0=$(cpu "$pid"); idle_w=$(wakeups "$pid"); sleep 40; c1=$(cpu "$pid"); idle_m=$(mem "$pid")
    for _ in $(seq 30); do grep -q 'rolagem-inicio' "$log" && break; sleep 1; done
    s0=$(cpu "$pid"); sleep 20; s1=$(cpu "$pid"); scroll_m=$(mem "$pid")
    for _ in $(seq 30); do grep -q 'escondido' "$log" && break; sleep 1; done
    # Logo após esconder há rajada de rede (streams param e religam); meça depois dela.
    sleep 40; min_w=$(wakeups "$pid"); min_m=$(mem "$pid")
    printf '%s | repouso cpu=%.1f%% acordadas=%s %s | rolagem cpu=%.1f%% %s | escondido acordadas=%s %s | %s\n' \
        "$name" "$(echo "($c1-$c0)/0.6" | bc -l)" "$idle_w" "$idle_m" "$(echo "($s1-$s0)/0.2" | bc -l)" "$scroll_m" \
        "$min_w" "$min_m" "$(grep -c -E 'Exception|ERROR' "$log" || true) erros"
    launchctl bootout "gui/$uid/$label"
    for _ in $(seq 20); do [ -z "$(running)" ] && break; sleep 1; done
done
