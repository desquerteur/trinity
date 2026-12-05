#!/usr/bin/env bash
# Downloads prebuilt third-party artefacts that are too large to commit, verifying SHA-256.
set -euo pipefail
cd "$(dirname "$0")/.."
fetch() { # url dest sha256
  if [ -f "$2" ] && echo "$3  $2" | sha256sum -c --status; then echo "ok  $2"; return; fi
  mkdir -p "$(dirname "$2")"
  curl -fL --retry 3 -o "$2.part" "$1"
  echo "$3  $2.part" | sha256sum -c --status || { echo "SHA-256 mismatch for $1"; rm -f "$2.part"; exit 1; }
  mv "$2.part" "$2"; echo "got $2"
}
# sherpa-onnx (Apache-2.0): runs Piper VITS voices on-device
fetch https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-2.0.3.aar \
  app/libs/sherpa-onnx-2.0.3.aar 4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50
