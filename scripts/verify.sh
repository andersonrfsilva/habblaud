#!/usr/bin/env bash
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)
dry=false
tag=
for arg in "$@"; do
  case $arg in
    --dry-run) dry=true ;;
    -*) echo 'Uso: scripts/verify.sh [--dry-run] [tag]' >&2; exit 2 ;;
    *) [[ -z $tag && -n $arg ]] || { echo 'Informe uma única tag.' >&2; exit 2; }; tag=$arg ;;
  esac
done
if [[ -n $tag ]]; then
  ref=$(git -C "$repo" rev-parse --verify "refs/tags/$tag^{commit}")
fi

model_dir=$HOME/.local/share/habblaud/live
if $dry; then
  if [[ -n $tag ]]; then printf 'git archive %s (%s); npm ci\n' "$tag" "$ref"; fi
  printf '%s\n' 'npm run typecheck; npm test; npm run i18n:check'
  if [[ -x $model_dir/.venv/bin/python ]]; then
    echo 'Worker Live: scripts/live/test_worker.py no diretório dos modelos.'
  else
    echo 'Worker Live: ambiente não instalado, teste ignorado.'
  fi
  exit 0
fi

work=$(mktemp -d /tmp/habblaud-verify.XXXXXX)
trap 'rm -rf -- "$work"' EXIT
source=$repo
if [[ -n $tag ]]; then
  source=$work/tag
  mkdir "$source"
  git -C "$repo" archive "$ref" | tar -x -C "$source"
  (cd "$source" && npm ci --no-audit --no-fund)
fi
(cd "$source" && npm run typecheck && npm test && npm run i18n:check)
if [[ -x $model_dir/.venv/bin/python ]]; then
  (cd "$model_dir" && .venv/bin/python -B "$source/scripts/live/test_worker.py")
else
  echo 'Worker Live: ambiente não instalado, teste ignorado.'
fi
