#!/usr/bin/env bash
# Imprime o GRAALVM_HOME do GraalVM fixado em graalvm.lock; --install baixa, confere o sha256 e instala fora do /tmp.
#   bash android/desktop/graalvm.sh [--install]
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
case "$(uname -s) $(uname -m)" in
    'Linux x86_64') platform=linux-x64 root=${ZAPLAUD_GRAALVM_ROOT:-$HOME/.local/opt/graalvm} sum=(sha256sum) ;;
    'Darwin arm64') platform=macos-aarch64 root=${ZAPLAUD_GRAALVM_ROOT:-$HOME/opt/graalvm} sum=(shasum -a 256) ;;
    *) echo "Plataforma sem GraalVM fixado: $(uname -s) $(uname -m)." >&2; exit 1 ;;
esac
read -r _ version url sha <<< "$(awk -v p="$platform" '$1 == p' "$here/graalvm.lock")"
[[ -n ${sha:-} ]] || { echo "GraalVM não fixado para $platform em $here/graalvm.lock." >&2; exit 1; }
dest=$root/$version
home=$dest
[[ $platform == macos-* ]] && home=$dest/Contents/Home  # o tar da Oracle para macOS põe o JDK em Contents/Home
installed() { grep -qx "GRAALVM_VERSION=\"$version\"" "$home/release" 2>/dev/null; }
verified() { [[ -f $1 ]] && printf '%s  %s\n' "$sha" "$1" | "${sum[@]}" -c --status >/dev/null 2>&1; }  # stdout é só o GRAALVM_HOME

case ${1:-} in
    '') installed || { echo "GraalVM $version não instalado em $dest; rode bash android/desktop/graalvm.sh --install." >&2; exit 1; } ;;
    --install)
        if ! installed; then
            [[ ! -e $dest ]] || { echo "$dest existe, mas não é o GraalVM $version; remova-o e rode de novo." >&2; exit 1; }
            cache=$HOME/.cache/zaplaud
            archive=$cache/graalvm-$version-$platform.tar.gz
            mkdir -p "$cache" "$root"
            if ! verified "$archive"; then
                curl -fL --retry 3 -o "$archive.part" "$url"
                mv -f "$archive.part" "$archive"
                verified "$archive" || { rm -f "$archive"; echo "sha256 de $url não confere com graalvm.lock." >&2; exit 1; }
            fi
            # Extrai na mesma partição do destino para o mv final ser atômico.
            tmp=$(mktemp -d "$root/.tmp.XXXXXX")
            trap 'rm -rf -- "$tmp"' EXIT
            tar -xzf "$archive" -C "$tmp"
            top=("$tmp"/*)
            [[ ${#top[@]} == 1 && -d ${top[0]} ]] || { echo "Arquivo do GraalVM fora do formato esperado (um diretório de topo)." >&2; exit 1; }
            mv "${top[0]}" "$dest"
            installed || { echo "GraalVM instalado em $dest não declara GRAALVM_VERSION=\"$version\"." >&2; exit 1; }
        fi
        ;;
    *) echo 'Uso: graalvm.sh [--install]' >&2; exit 2 ;;
esac
printf '%s\n' "$home"
