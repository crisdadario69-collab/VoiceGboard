#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

"$ROOT_DIR/scripts/fetch_tinyasr.sh"

echo "==> Building libtinyasr.a for aarch64-linux-android..."
(
  cd "$ROOT_DIR/third_party/tinyasr"
  cargo build --release --target aarch64-linux-android --features c-api
)

mkdir -p "$ROOT_DIR/app/src/main/cpp/prebuilt/arm64-v8a"
cp "$ROOT_DIR/third_party/tinyasr/target/aarch64-linux-android/release/libtinyasr.a" \
   "$ROOT_DIR/app/src/main/cpp/prebuilt/arm64-v8a/libtinyasr.a"

echo "==> Building Android APK with Gradle..."
cd "$ROOT_DIR"
./gradlew assembleRelease

mkdir -p "$ROOT_DIR/dist"
cp "$ROOT_DIR/app/build/outputs/apk/release/app-release.apk" "$ROOT_DIR/dist/VoiceGboard-arm64-offline.apk"
ls -lh "$ROOT_DIR/dist/VoiceGboard-arm64-offline.apk"
