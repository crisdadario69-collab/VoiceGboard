#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TINYASR_COMMIT="c2e03f26442ab2e4b9e14c3919a85eede2f86d84"
TINYASR_DIR="$ROOT_DIR/third_party/tinyasr"
MODELS_DIR="$ROOT_DIR/app/src/main/assets/models"

if [[ ! -f "$TINYASR_DIR/Cargo.toml" || ! -d "$TINYASR_DIR/src" ]]; then
  echo "==> Fetching TinyASR source ($TINYASR_COMMIT)..."
  rm -rf "$TINYASR_DIR"
  mkdir -p "$ROOT_DIR/third_party"
  git clone --filter=blob:none --no-checkout --sparse https://github.com/dkaraush/tinyasr.git "$TINYASR_DIR"
  git -C "$TINYASR_DIR" sparse-checkout set --no-cone '/src/**' '/include/**' '/Cargo.toml' '/Cargo.lock' '/LICENSE' '/README.md'
  git -C "$TINYASR_DIR" checkout "$TINYASR_COMMIT"
fi

rm -rf "$ROOT_DIR/app/src/main/assets/models.pack.xz"
mkdir -p "$MODELS_DIR"

# Bundle ONLY Persian v2 (supports mixed FA+EN code-switching) + tiny VAD & paragraphing models
# Dedicated English model (en-ru-uk.tzf) can be imported optionally inside the app via Android's file picker
MODELS=(
  "fa.tzf.gz"
  "silero_vad.onnx.gz"
  "tinypar.tpar.gz"
)

for f in "${MODELS[@]}"; do
  if [[ -s "$MODELS_DIR/$f" ]]; then
    echo "    Model $f already present"
    continue
  fi
  echo "==> Downloading $f..."
  curl -fSL --retry 3 \
    "https://raw.githubusercontent.com/dkaraush/tinyasr/${TINYASR_COMMIT}/models/$f" \
    -o "$MODELS_DIR/$f"
done

ls -lh "$MODELS_DIR"
