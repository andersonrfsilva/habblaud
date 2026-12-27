#!/usr/bin/env bash
# Instala o pacote do Zaplaud (native-linux.sh) em <destino>/versions/<versão> e aponta <destino>/current para ele.
# bash install-linux.sh <zaplaud-linux-x64.tar.gz> [destino]   # destino padrão: ~/.local/opt/zaplaud-kotlin
# Não fecha nem abre o app. O pacote publicado traz 64 bytes de assinatura no fim; tire-os antes: head -c -64.
set -euo pipefail
[[ $# -ge 1 && $# -le 2 ]] || { echo 'Uso: install-linux.sh <tar.gz> [destino]' >&2; exit 2; }
pack=$(realpath -- "$1")
mkdir -p "${2:-$HOME/.local/opt/zaplaud-kotlin}/versions"
cd "${2:-$HOME/.local/opt/zaplaud-kotlin}"

tmp=$(mktemp -d versions/.novo-XXXXXX)
trap 'rm -rf -- "$tmp"' EXIT
mkdir "$tmp/app"
tar -xzf "$pack" -C "$tmp/app"
version=$(cat "$tmp/app/VERSION")
[[ $version =~ ^[0-9]{1,9}(\.[0-9]{1,9}){1,3}$ ]] || { echo "VERSION inválido no pacote: $version" >&2; exit 1; }
[[ -x $tmp/app/zaplaud && -x $tmp/app/launch ]] || { echo 'Pacote sem zaplaud ou launch executável.' >&2; exit 1; }

# A mesma versão de novo: a pasta antiga sai inteira, para o app aberto não ler arquivos misturados.
[[ ! -e versions/$version ]] || mv -T "versions/$version" "$tmp/anterior"
mv -T "$tmp/app" "versions/$version"
ln -s "versions/$version" "$tmp/current"
mv -Tf "$tmp/current" current

cat > "$tmp/launch" <<'SH'
#!/bin/sh
exec "$(dirname -- "$(readlink -f -- "$0")")/current/launch" "$@"
SH
chmod 755 "$tmp/launch"
if [[ -e launch ]] && ! cmp -s launch "$tmp/launch"; then mv -f launch launch.anterior; fi
mv -f "$tmp/launch" launch
echo "Zaplaud $version instalado em $PWD"
