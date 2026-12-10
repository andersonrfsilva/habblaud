#!/usr/bin/env bash
# Publica um commit do Habblaud no homex a partir de um snapshot (git archive), nunca do working tree.
# ~/.local/share/habblaud/releases/<sha> recebe o commit com node_modules; `current` aponta para ele e serve o auxiliar
# (habblaud-bridge) e a extensão do omp; a imagem localhost/habblaud:<sha> vira localhost/habblaud:producao.
# Uso: deploy/podman/deploy.sh [ref]   (padrão: HEAD). Rollback: deploy/podman/deploy.sh <sha anterior>.
set -euo pipefail

repo=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
sha=$(git -C "$repo" rev-parse --verify "${1:-HEAD}^{commit}" | cut -c1-12)
base=$HOME/.local/share/habblaud
releases=$base/releases
dir=$releases/$sha

if [ ! -f "$dir/node_modules/.package-lock.json" ]; then
  mkdir -p "$releases"
  tmp=$(mktemp -d "$releases/.tmp.XXXXXX")
  trap 'rm -rf "$tmp"' EXIT
  git -C "$repo" archive "$sha" | tar -x -C "$tmp"
  (cd "$tmp" && npm ci --no-audit --no-fund --loglevel=error)
  rm -rf "$dir" && mv "$tmp" "$dir"
  trap - EXIT
fi
podman image exists "localhost/habblaud:$sha" \
  || podman build -f "$dir/deploy/podman/Containerfile" -t "localhost/habblaud:$sha" "$dir"

touch "$dir"  # a poda abaixo guarda as duas mais recentes; rollback para uma antiga a torna a atual
ln -sfn "releases/$sha" "$base/current"
podman tag "localhost/habblaud:$sha" localhost/habblaud:producao
printf '%s\n' '// @habblaud-managed-omp-extension' \
  '// Gerenciado por deploy/podman/deploy.sh: carrega a extensão do Habblaud publicado (snapshot, não o checkout).' \
  "export { default } from \"file://$base/current/mod/habblaud-omp/habblaud.ts\";" > "$HOME/.omp/agent/extensions/habblaud.ts"
# A unit vem do mesmo checkout deste script, não do snapshot: commits anteriores a ela apontam para ~/apps/habblaud.
install -m 644 "$(dirname "$0")/habblaud-bridge.service" "$HOME/.config/systemd/user/habblaud-bridge.service"
systemctl --user daemon-reload
systemctl --user restart habblaud.service habblaud-bridge.service

for _ in $(seq 30); do curl -fsS --max-time 2 http://127.0.0.1:4747/api/health >/dev/null 2>&1 && break; sleep 1; done
curl -fsS --max-time 2 http://127.0.0.1:4747/api/health >/dev/null || { echo "Habblaud $sha não respondeu em /api/health" >&2; exit 1; }
systemctl --user is-active --quiet habblaud-bridge.service || { echo "habblaud-bridge não ficou ativo" >&2; exit 1; }

# Fica o atual e o anterior (para rollback rápido); as outras versões saem.
keep=$(ls -1t "$releases" | head -2)  # nomes são SHAs de 12 hex
for path in "$releases"/*; do
  old=${path##*/}
  grep -qx "$old" <<<"$keep" && continue
  rm -rf "${releases:?}/$old"
  if podman image exists "localhost/habblaud:$old"; then podman rmi "localhost/habblaud:$old" >/dev/null; fi
done
echo "Habblaud $sha em produção. Salas OMP abertas pegam a extensão nova ao reiniciar."
