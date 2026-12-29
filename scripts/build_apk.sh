#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$HOME/.cargo/bin:$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"

NDK_DIR="$(ls -d "$ANDROID_HOME/ndk/"* 2>/dev/null | sort -V | tail -n 1)"
if [[ -z "${NDK_DIR:-}" ]]; then
  echo "ERROR: Android NDK not found under $ANDROID_HOME/ndk" >&2
  exit 1
fi

TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/darwin-x86_64/bin"
if [[ ! -d "$TOOLCHAIN" ]]; then
  TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/darwin-arm64/bin"
fi

echo "==> Building libtinyasr.a for aarch64-linux-android..."
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN/aarch64-linux-android26-clang"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="$TOOLCHAIN/llvm-ar"
export CC_aarch64_linux_android="$TOOLCHAIN/aarch64-linux-android26-clang"
export AR_aarch64_linux_android="$TOOLCHAIN/llvm-ar"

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
