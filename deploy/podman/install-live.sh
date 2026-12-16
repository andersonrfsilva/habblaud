#!/usr/bin/env bash
# Antes do deploy.sh da mesma tag, execute a partir do export da release.
set -euo pipefail
unset XDG_DATA_HOME
here=$(cd "$(dirname "$0")" && pwd)
source_dir=$here/../../scripts/live
dir=$HOME/.local/share/habblaud/live
install -d -m700 "$dir"
cd "$dir"
exec 9>.install.lock
flock 9

requirements=$source_dir/requirements.txt
flags=()
if [[ $(uname -m) == x86_64 && -f $source_dir/requirements-linux-x86_64.lock ]]; then
  requirements=$source_dir/requirements-linux-x86_64.lock
  flags+=(--require-hashes --only-binary :all:)
fi
digest=$(sha256sum "$requirements")
prefix=.venv-${digest%% *}
if [[ $(readlink .venv || :) != "$prefix".* || ! -x .venv/bin/python ]]; then
  next=$(readlink .venv.previous || :)
  if [[ $next != "$prefix".* || ! -x $next/bin/python ]]; then
    next=$(mktemp -d "$prefix.XXXXXX")
    trap '[[ $(readlink .venv || :) == "$next" ]] || rm -rf -- "$next"' EXIT
    uv venv --python 3.12 "$next"
    uv pip install --python "$next/bin/python" "${flags[@]}" -r "$requirements"
    uv pip check --python "$next/bin/python"
  fi
  "$next/bin/python" -B -c 'import runpy, sys; runpy.run_path(sys.argv[1])' "$source_dir/worker.py"
fi
while read -r digest file; do
  if [[ -f $file ]] && echo "$digest  $file" | sha256sum -c --status; then continue; fi
  case "$file" in
    silero_vad.onnx) url=https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models ;;
    kokoro-*|voices-*) url=https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0 ;;
    pt_BR-faber-medium.onnx*) url=https://huggingface.co/rhasspy/piper-voices/resolve/main/pt/pt_BR/faber/medium ;;
    *) url=https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main ;;
  esac
  curl --fail --location --show-error --retry 2 -o "$file.part" "$url/$file"
  echo "$digest  $file.part" | sha256sum -c -
  mv "$file.part" "$file"
done < "$source_dir/models.sha256"

if [[ -n ${next:-} ]]; then
  if [[ -d .venv && ! -L .venv ]]; then
    # Troca atômica também na migração de uma instalação antiga, cujo .venv é um diretório.
    ln -s "$next" .venv.previous
    if ! "$next/bin/python" - <<'PY'
import ctypes
import os

renameat2 = ctypes.CDLL(None, use_errno=True).renameat2
if renameat2(-100, b'.venv.previous', -100, b'.venv', 2) != 0:  # AT_FDCWD, RENAME_EXCHANGE
    raise OSError(os.strerror(ctypes.get_errno()))
PY
    then
      rm -f .venv.previous
      exit 1
    fi
  else
    if [[ -L .venv ]]; then
      previous=$(readlink .venv)
      if [[ -d .venv.previous && ! -L .venv.previous ]]; then
        mv -T .venv.previous .venv-legacy
      fi
      ln -s "$previous" "$next.link"
      mv -Tf "$next.link" .venv.previous
    fi
    ln -s "$next" "$next.link"
    mv -Tf "$next.link" .venv
  fi
fi
install -Dm644 -t "$HOME/.config/systemd/user" "$here"/habblaud-live.{socket,service}
install -Dm644 "$here/live.conf" "$HOME/.config/containers/systemd/habblaud.container.d/live.conf"
systemctl --user daemon-reload
systemctl --user enable --now habblaud-live.socket
