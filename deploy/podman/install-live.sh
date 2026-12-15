#!/usr/bin/env bash
# Antes do deploy.sh da mesma tag, execute a partir do export da release.
set -euo pipefail
unset XDG_DATA_HOME
here=$(cd "$(dirname "$0")" && pwd)
source_dir=$here/../../scripts/live
dir=$HOME/.local/share/habblaud/live
install -d -m700 "$dir"
cd "$dir"
if [[ ! -x .venv/bin/python ]]; then uv venv --python 3.12 .venv; fi
uv pip install --python .venv/bin/python -r "$source_dir/requirements.txt"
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
install -Dm644 -t "$HOME/.config/systemd/user" "$here"/habblaud-live.{socket,service}
install -Dm644 "$here/live.conf" "$HOME/.config/containers/systemd/habblaud.container.d/live.conf"
systemctl --user daemon-reload
systemctl --user enable --now habblaud-live.socket
