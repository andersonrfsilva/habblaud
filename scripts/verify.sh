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
kotlin=(:shared:testAndroidHostTest :shared:jvmTest :app:testDebugUnitTest)
if $dry; then
  if [[ -n $tag ]]; then printf 'git archive %s (%s); npm ci\n' "$tag" "$ref"; fi
  printf '%s\n' 'npm run typecheck; npm test; npm run i18n:check' "Gradle em cópia temporária: ${kotlin[*]}"
  if [[ -x $model_dir/.venv/bin/python ]]; then
    echo 'Worker Live: scripts/live/test_worker.py no diretório dos modelos.'
  else
    echo 'Worker Live: ambiente não instalado, teste ignorado.'
  fi
  echo 'Instrumentados Android: fora deste gate (rode python3 scripts/android-instrumented-ci.py com autorização do dono).'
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
rsync -a --exclude build --exclude .gradle "$source/android/" "$work/android/"
if [[ -f $repo/android/local.properties ]]; then
  cp "$repo/android/local.properties" "$work/android/"
fi
(cd "$work/android" && ./gradlew --max-workers=2 "${kotlin[@]}")
if [[ -x $model_dir/.venv/bin/python ]]; then
  (cd "$model_dir" && .venv/bin/python -B "$source/scripts/live/test_worker.py")
else
  echo 'Worker Live: ambiente não instalado, teste ignorado.'
fi
# grep sem resultado sai 1; com pipefail e set -e isso derrubaria o gate.
quarantined=$({ grep -rho '@Ignore("Quarentena' "$source/android/app/src/androidTest" "$source/android/shared/src/androidDeviceTest" || true; } | wc -l)
echo "Instrumentados Android: NÃO executados por este gate; em quarentena: $quarantined teste(s) (@Ignore \"Quarentena\")."
