#!/usr/bin/env bash
# Publica uma tag anotada do Habblaud no homex a partir do export da tag (_geral/release.sh export), nunca do working tree.
# ~/.local/share/habblaud/releases/<tag> recebe o export com node_modules; `current` aponta para ele e serve o auxiliar
# (habblaud-bridge) e a extensão do omp; a imagem localhost/habblaud:<tag> vira localhost/habblaud:producao.
# Cortar release: _geral/release.sh tag <repo> (ou git tag -a vX.Y.Z). Uso: deploy/podman/deploy.sh <tag>.
# Rollback: deploy/podman/deploy.sh <tag anterior>.
set -euo pipefail
# O snapshot vira imagem e é lido pelo uid do contêiner (keep-id): não herdar o umask 077 de quem chama.
umask 022

tag=${1:?uso: deploy/podman/deploy.sh <tag anotada> [--skip-verify]}
if [[ $# -gt 2 || ( $# == 2 && $2 != --skip-verify ) ]]; then
  echo 'Uso: deploy/podman/deploy.sh <tag anotada> [--skip-verify]' >&2
  exit 2
fi
repo=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
ref=refs/tags/$tag
[[ $(git -C "$repo" cat-file -t "$ref") == tag ]] || { echo "Tag anotada inválida: $tag" >&2; exit 2; }
commit=$(git -C "$repo" rev-parse "$ref^{commit}")
if [[ ${2:-} != --skip-verify ]]; then
  bash "$repo/scripts/verify.sh" "$tag"
fi
release_sh=${RELEASE_SH:-$HOME/Desenvolvimento/_geral/release.sh}
base=$HOME/.local/share/habblaud
releases=$base/releases
dir=$releases/$tag

if [[ ! -f $dir/node_modules/.package-lock.json || ! -f $dir/.release-commit || $(<"$dir/.release-commit") != "$commit" ]]; then
  [[ ! -e $dir ]] || { echo "O snapshot $dir não corresponde à tag $tag ou está incompleto." >&2; exit 1; }
  mkdir -p "$releases"
  tmp=$(mktemp -d "$releases/.tmp.XXXXXX")
  trap 'rm -rf "$tmp"' EXIT
  "$release_sh" export "$repo" "$tag" "$tmp" >/dev/null
  printf '%s\n' "$commit" > "$tmp/.release-commit"
  (cd "$tmp" && npm ci --no-audit --no-fund --loglevel=error)
  chmod -R u+rwX,go+rX,go-w -- "$tmp"  # mktemp -d cria 700; o resto já sai 644/755 com o umask acima
  mv -T "$tmp" "$dir"
  trap - EXIT
fi
podman image exists "localhost/habblaud:$tag" \
  || podman build -f "$dir/deploy/podman/Containerfile" -t "localhost/habblaud:$tag" "$dir"

units=$HOME/.config/systemd/user
live=$units/habblaud-live.socket
if [[ -f $live ]]; then
  install -m644 -t "$units" "$dir"/deploy/podman/habblaud-live.{service,socket}
fi

touch "$dir"  # a poda abaixo guarda as duas mais recentes; rollback para uma antiga a torna a atual
ln -sfn "releases/$tag" "$base/current"
podman tag "localhost/habblaud:$tag" localhost/habblaud:producao
printf '%s\n' '// @habblaud-managed-omp-extension' \
  '// Gerenciado por deploy/podman/deploy.sh: carrega a extensão do Habblaud publicado (snapshot, não o checkout).' \
  "export { default } from \"file://$base/current/mod/habblaud-omp/habblaud.ts\";" > "$HOME/.omp/agent/extensions/habblaud.ts"
# A unit vem do mesmo snapshot da tag, nunca do checkout.
install -m 644 "$dir/deploy/podman/habblaud-bridge.service" "$units/habblaud-bridge.service"
systemctl --user daemon-reload
if [[ -f $live ]]; then
  systemctl --user stop habblaud-live.service
fi
systemctl --user restart habblaud.service habblaud-bridge.service

for _ in $(seq 30); do curl -fsS --max-time 2 http://127.0.0.1:4747/api/health >/dev/null 2>&1 && break; sleep 1; done
curl -fsS --max-time 2 http://127.0.0.1:4747/api/health >/dev/null || { echo "Habblaud $tag não respondeu em /api/health" >&2; exit 1; }
systemctl --user is-active --quiet habblaud-bridge.service || { echo "habblaud-bridge não ficou ativo" >&2; exit 1; }
if [[ -f $live ]]; then
  worker_socket=${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/habblaud-live/worker.sock
  # Carga fria dos modelos (Parakeet, Kokoro) mais a primeira síntese.
  curl -fsS --max-time 120 --unix-socket "$worker_socket" \
    -H 'Content-Type: application/json' --data '{"text":"Olá"}' \
    http://localhost/api/live/speak >/dev/null || { echo "Zaplaud Live $tag não respondeu ao teste de voz" >&2; exit 1; }
fi

# Fica o atual e o anterior (para rollback rápido); as outras versões saem.
keep=$(find "$releases" -mindepth 1 -maxdepth 1 -type d ! -name '.tmp.*' -printf '%T@ %f\n' | sort -rn | sed -n '1,2s/^[^ ]* //p')
for path in "$releases"/*; do
  old=${path##*/}
  grep -Fqx -- "$old" <<<"$keep" && continue
  rm -rf "${releases:?}/$old"
  if podman image exists "localhost/habblaud:$old"; then podman rmi "localhost/habblaud:$old" >/dev/null; fi
done
echo "Habblaud $tag ($(cat "$dir/.release-commit")) em produção. Salas OMP abertas pegam a extensão nova ao reiniciar."
