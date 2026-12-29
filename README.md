# VoiceGboard — 100% Offline Persian + English Voice Typing for Android

VoiceGboard adds a draggable floating offline microphone button that automatically appears whenever Gboard (or any text input field) is active—no root, no cloud, and **no `INTERNET` permission**.

Powered by [TinyASR](https://github.com/dkaraush/tinyasr) (Apache-2.0) running natively on ARM64 (`arm64-v8a`) with big-core thread pinning.

## Features
- **100% Offline from first install**: All models are bundled inside the APK and unpacked once to app storage:
  - `fa.tzf` — TinyASR Persian v2 (ZWNJ-preserving, colloquial Persian, **native English code-switching**)
  - `en-ru-uk.tzf` — Dedicated English model
  - `silero_vad.onnx` — Voice Activity Detection
  - `tinylid.bin` — Spoken Language ID (`fa` / `en` auto-detection)
  - `tinypar.tpar` — Automatic punctuation & paragraphing
- **3 Language Modes** (1-tap switch on the floating pill):
  - **FA+EN (Default)**: Mixed Persian + English code-switching via Persian v2
  - **EN**: Pure English via dedicated English model
  - **AUTO**: Live preview + TinyLID re-decoding when pure English is spoken
- **Designed for stock Android + Gboard**:
  - Auto-shows only when a text field or keyboard (Gboard) is open (optional Always-Show toggle)
  - Draggable mic bubble (persists position—park it right over Gboard's mic corner)
  - Compact floating live-streaming caption pill (auto-RTL for Persian, LTR for English)
  - Full-context 2nd-pass beam search refinement on stop (with 2.2s silence auto-stop)
  - Inserts directly at the cursor via Accessibility, with automatic `ACTION_PASTE` and clipboard copy fallbacks

## Building from Source

```bash
./scripts/build_apk.sh
```

The built APK is output to `app/build/outputs/apk/release/app-release.apk` (and copied to `dist/VoiceGboard-arm64-offline.apk`).
