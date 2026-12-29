#!/usr/bin/env bash
# Gera o Zaplaud nativo de uma tag e instala no andersonix (Linux), reabrindo o app se estava aberto.
#   bash android/desktop/install-andersonix.sh <tag>            # -Ob: ~2 min do comando ao app aberto
#   bash android/desktop/install-andersonix.sh <tag> --release  # -O3: ~7 min, binário mais rápido
# A árvore de build fica em ~/.cache/zaplaud-build e é atualizada a partir do `git archive <tag>` (nunca do working
# tree); mantê-la entre execuções deixa o Gradle incremental. GRAALVM_HOME padrão: o fixado em android/desktop/graalvm.lock
# (instale com bash android/desktop/graalvm.sh --install).
set -euo pipefail
tag=${1:?uso: install-andersonix.sh <tag> [--release]}
[[ ${2:-} == --release || -z ${2:-} ]] || { echo 'uso: install-andersonix.sh <tag> [--release]' >&2; exit 2; }
repo=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
bash "$repo/scripts/device-guard.sh" andersonix
[[ $(git -C "$repo" cat-file -t "refs/tags/$tag") == tag ]] || { echo "Tag anotada inválida: $tag" >&2; exit 2; }
GRAALVM_HOME=${GRAALVM_HOME:-$(bash "$repo/android/desktop/graalvm.sh")}  # fora do export: falha aqui encerra o script
export GRAALVM_HOME JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk}
[[ ${2:-} == --release ]] || export ZAPLAUD_RAPIDO=1
host=${ZAPLAUD_HOST:-anderson@10.10.10.247}  # fora da LAN: ZAPLAUD_HOST=anderson@100.87.7.108 (Tailscale)
ssh_opts=(-o BatchMode=yes -o HostKeyAlias=100.87.7.108)
cache=${XDG_CACHE_HOME:-$HOME/.cache}
build=$cache/zaplaud-build
start=$SECONDS

src=$(mktemp -d)
trap 'rm -rf "$src"' EXIT
git -C "$repo" archive "$tag" | tar -x -C "$src"
mkdir -p "$build"
# --delete leva o que saiu da tag; saídas de build e caches do Gradle ficam para o próximo build incremental.
rsync -a --delete --exclude build/ --exclude .gradle/ --exclude .kotlin/ --exclude local.properties "$src/" "$build/"
cp "$repo/android/local.properties" "$build/android/"
(cd "$build/android" && bash desktop/native-linux.sh) > "$cache/zaplaud-native-build.log" 2>&1 \
  || { tail -20 "$cache/zaplaud-native-build.log" >&2; exit 1; }
echo "build: $((SECONDS - start)) s"

out=$build/android/desktop/build/native-linux
rsync -a -z --compress-choice=zstd -e "ssh ${ssh_opts[*]}" "$out/zaplaud-linux-x64.tar.gz" "$build/android/desktop/install-linux.sh" \
  "$host:.cache/zaplaud-instalar/"

ssh "${ssh_opts[@]}" "$host" bash -s -- "$tag" <<'EOF'
set -euo pipefail
# Antes de versions/, o binário ficava direto em zaplaud-kotlin/.
pid=$(pgrep -f "zaplaud-kotlin/(versions/[^/ ]+/)?zaplaud -D" | head -1 || true)
if [ -n "$pid" ]; then
  kill "$pid" || true
  while kill -0 "$pid" 2>/dev/null; do sleep 0.3; done
fi
status=0
bash ~/.cache/zaplaud-instalar/install-linux.sh ~/.cache/zaplaud-instalar/zaplaud-linux-x64.tar.gz || status=$?
rm -rf ~/.cache/zaplaud-instalar
if [ -n "$pid" ]; then
  systemd-run --user --unit="zaplaud-$(date +%s)" --setenv=DISPLAY=:0 --setenv=WAYLAND_DISPLAY=wayland-1 \
    --setenv=XDG_RUNTIME_DIR=/run/user/1000 --setenv=DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus \
    "$HOME/.local/opt/zaplaud-kotlin/launch" >/dev/null
fi
[ "$status" = 0 ] || { echo "andersonix: $1 NÃO instalado; a versão anterior continua." >&2; exit "$status"; }
echo "andersonix: $1 instalado"
EOF
echo "total: $((SECONDS - start)) s"
