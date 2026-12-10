#!/usr/bin/env bash
# Publica uma tag anotada do Habblaud no homex a partir do export da tag (_geral/release.sh export), nunca do working tree.
# ~/.local/share/habblaud/releases/<tag> recebe o export com node_modules; `current` aponta para ele e serve o auxiliar
# (habblaud-bridge) e a extensão do omp; a imagem localhost/habblaud:<tag> vira localhost/habblaud:producao.
# Cortar release: _geral/release.sh tag <repo> (ou git tag -a vX.Y.Z). Uso: deploy/podman/deploy.sh <tag>.
# Rollback: deploy/podman/deploy.sh <tag anterior>.
set -euo pipefail

tag=${1:?uso: deploy/podman/deploy.sh <tag anotada>}
repo=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
release_sh=${RELEASE_SH:-$HOME/Desenvolvimento/_geral/release.sh}
base=$HOME/.local/share/habblaud
releases=$base/releases
dir=$releases/$tag

if [ ! -f "$dir/node_modules/.package-lock.json" ]; then
  mkdir -p "$releases"
  tmp=$(mktemp -d "$releases/.tmp.XXXXXX")
  trap 'rm -rf "$tmp"' EXIT
  "$release_sh" export "$repo" "$tag" "$tmp" >/dev/null
  git -C "$repo" rev-parse "$tag^{commit}" > "$tmp/.release-commit"
  (cd "$tmp" && npm ci --no-audit --no-fund --loglevel=error)
  rm -rf "$dir" && mv "$tmp" "$dir"
  trap - EXIT
fi
podman image exists "localhost/habblaud:$tag" \
  || podman build -f "$dir/deploy/podman/Containerfile" -t "localhost/habblaud:$tag" "$dir"

touch "$dir"  # a poda abaixo guarda as duas mais recentes; rollback para uma antiga a torna a atual
ln -sfn "releases/$tag" "$base/current"
podman tag "localhost/habblaud:$tag" localhost/habblaud:producao
printf '%s\n' '// @habblaud-managed-omp-extension' \
  '// Gerenciado por deploy/podman/deploy.sh: carrega a extensão do Habblaud publicado (snapshot, não o checkout).' \
  "export { default } from \"file://$base/current/mod/habblaud-omp/habblaud.ts\";" > "$HOME/.omp/agent/extensions/habblaud.ts"
# A unit vem do mesmo snapshot da tag, nunca do checkout.
install -m 644 "$dir/deploy/podman/habblaud-bridge.service" "$HOME/.config/systemd/user/habblaud-bridge.service"
systemctl --user daemon-reload
systemctl --user restart habblaud.service habblaud-bridge.service

for _ in $(seq 30); do curl -fsS --max-time 2 http://127.0.0.1:4747/api/health >/dev/null 2>&1 && break; sleep 1; done
curl -fsS --max-time 2 http://127.0.0.1:4747/api/health >/dev/null || { echo "Habblaud $tag não respondeu em /api/health" >&2; exit 1; }
systemctl --user is-active --quiet habblaud-bridge.service || { echo "habblaud-bridge não ficou ativo" >&2; exit 1; }

# Fica o atual e o anterior (para rollback rápido); as outras versões saem.
keep=$(ls -1t "$releases" | head -2)  # nomes são tags
for path in "$releases"/*; do
  old=${path##*/}
  grep -qx "$old" <<<"$keep" && continue
  rm -rf "${releases:?}/$old"
  if podman image exists "localhost/habblaud:$old"; then podman rmi "localhost/habblaud:$old" >/dev/null; fi
done
echo "Habblaud $tag ($(cat "$dir/.release-commit")) em produção. Salas OMP abertas pegam a extensão nova ao reiniciar."
