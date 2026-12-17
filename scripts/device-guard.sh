#!/usr/bin/env bash
# Trava dos roteiros que tocam aparelho, simulador, Xvfb ou sessão gráfica: só com autorização expressa do dono (AGENTS.md).
# Uso: bash scripts/device-guard.sh android|android-emulator|ios-simulator|xvfb|macos-gui|andersonix
set -euo pipefail

target=${1:-}
case $target in
  android | android-emulator | ios-simulator | xvfb | macos-gui | andersonix) ;;
  *)
    echo 'Uso: scripts/device-guard.sh android|android-emulator|ios-simulator|xvfb|macos-gui|andersonix' >&2
    exit 2
    ;;
esac
[[ ${GITHUB_ACTIONS:-} == true ]] && exit 0
if [[ ${ZAPLAUD_TESTE_AUTORIZADO:-} != 1 ]]; then
  echo "Bloqueado: $target exige autorização expressa do dono nesta sessão (AGENTS.md). Depois dela, rode com ZAPLAUD_TESTE_AUTORIZADO=1." >&2
  exit 3
fi
if [[ $target == android ]]; then
  serial=${ANDROID_SERIAL:-}
  [[ -n $serial ]] || { echo 'Bloqueado: defina ANDROID_SERIAL; o Gradle roda em todos os aparelhos conectados.' >&2; exit 3; }
  if [[ $serial != emulator-* && ${ZAPLAUD_APARELHO_FISICO:-} != "$serial" ]]; then
    echo "Bloqueado: aparelho físico $serial exige ZAPLAUD_APARELHO_FISICO=$serial." >&2
    exit 3
  fi
fi
exit 0
