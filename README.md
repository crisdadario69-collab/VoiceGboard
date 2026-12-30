<div align="center">

<img src="docs/images/hero-banner.jpg" alt="VoiceGboard — 100% Offline Persian + English Voice Typing for Android" width="100%" />

<br />
<br />

[![Build Offline APK](https://github.com/crisdadario69-collab/VoiceGboard/actions/workflows/build-apk.yml/badge.svg)](https://github.com/crisdadario69-collab/VoiceGboard/actions/workflows/build-apk.yml)
[![Latest Release](https://img.shields.io/github/v/release/crisdadario69-collab/VoiceGboard?include_prereleases&label=APK%20Release&color=4F8CFF)](https://github.com/crisdadario69-collab/VoiceGboard/releases/tag/latest)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B%20(API%2026–35)-3DDC84?logo=android&logoColor=white)](https://github.com/crisdadario69-collab/VoiceGboard/releases/tag/latest)
[![ABI arm64-v8a](https://img.shields.io/badge/ABI-arm64--v8a%20(16KB%20aligned)-1A1D27)](https://github.com/crisdadario69-collab/VoiceGboard/releases/tag/latest)
[![Air-Gapped](https://img.shields.io/badge/Air--Gapped-0%20Network%20Permissions-22C55E)](#air-gap-privacy-guarantees)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](https://github.com/dkaraush/tinyasr/blob/main/LICENSE)

**Air-gapped, 100% offline Persian & English voice typing over Gboard on stock Android — powered by [TinyASR](https://github.com/dkaraush/tinyasr).**

[**Download Latest Offline APK (`arm64-v8a`, ~40 MB)**](https://github.com/crisdadario69-collab/VoiceGboard/releases/download/latest/VoiceGboard-arm64-offline.apk) · [**Installation Guide**](#installation--setup) · [**Architecture**](#architecture)

</div>

---

## Why VoiceGboard?

On stock Android, **Gboard hardcodes its built-in microphone button** to Google's proprietary speech stack—it ignores Android's system-wide voice input provider and cannot be pointed to a local ASR engine without root.

**VoiceGboard** solves this cleanly on **unrooted stock Android**:
- Keep using **Gboard** (with all your layouts, swipe typing, emojis, and clipboard).
- A lightweight, draggable **floating offline microphone button** appears strictly while Gboard (the soft keyboard) is open, and disappears immediately when you dismiss Gboard with Back—even if the text field stays focused.
- Tap to dictate in **mixed Persian + English** completely offline—even in Airplane Mode—and VoiceGboard inserts the refined 2nd-pass transcript straight at your cursor.

---

## How It Works

<div align="center">
  <img src="docs/images/app-showcase.jpg" alt="VoiceGboard 3-step offline dictation workflow over Gboard" width="100%" />
</div>

1. **Air-Gapped Setup & Settings** — TinyASR Persian v2 (`fa.tzf`), Silero VAD, and TinyPar are bundled inside the ~40 MB R8-shrunk APK and unpacked once on first launch—zero internet required.
2. **Live Offline Streaming Over Gboard** — Tap the floating mic bubble to stream real-time captions in a compact dark RTL/LTR pill above your app, with live audio meter and configurable silence auto-stop (`0.8s` – `5.0s`).
3. **Refined 2nd-Pass Text Insertion** — On stop (manual or silence auto-stop), TinyASR runs a full-context beam-search 2nd pass (`beam=4`) with punctuation & ZWNJ preservation and splices the result right at your cursor via Accessibility (with sensitive-clipboard `ACTION_PASTE` and copy fallbacks for apps that block direct editing).

---

## Key Features

- **Native Mixed Persian + English (`FA+EN`)**: Uses TinyASR's latest **Persian v2 (`fa.tzf`)** Zapformer model—preserves Persian ZWNJ half-spaces (`می‌خواهم`), understands colloquial spoken Persian, and supports **native English code-switching** inside Persian sentences without switching modes.
- **Lean APK (~40 MB)**: Bundles only `fa.tzf` + Silero VAD + TinyPar with R8 code & resource shrinking (`isMinifyEnabled = true`, `isShrinkResources = true`)—nearly half the size of multi-model bundles.
- **True Air-Gapped Privacy**: Zero network permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` are all absent and verified in CI + at runtime), no cloud/device backups, no transcript logging, and `EXTRA_IS_SENSITIVE` clipboard protection.
- **Built for Android 8–15 Stability**: Uses `TYPE_ACCESSIBILITY_OVERLAY` with proper Android 11–15 `WindowContext` / `currentWindowMetrics`, lazy model loading (~0.25s from disk), and automatic model unloading after 3 minutes idle so background RAM stays minimal (~15 MB).
- **Big-Core ARM64 Performance**: Cross-compiled Rust static library (`libtinyasr.a`) linked via JNI with Android `cpu_capacity` big-core thread affinity pinning (`NEON` / `dotprod` / `i8mm` SIMD) and 16 KB page-size alignment for Android 15+ devices.

---

## Bundled Offline Models

All models are Apache-2.0 licensed from [`dkaraush/tinyasr`](https://github.com/dkaraush/tinyasr) (pinned commit `c2e03f2`) and bundled directly inside the APK:

| Model File | Role | Compressed Size | Highlights |
| :--- | :--- | :---: | :--- |
| `fa.tzf` | **Persian v2 + Mixed English** | ~34 MiB | Zapformer INT4, ZWNJ-preserving, colloquial Persian, native English code-switching (5.5% FLEURS WER / 1.9% CER) |
| `silero_vad.onnx` | **Voice Activity Detection** | ~1.8 MiB | Speech segmentation & end-of-turn detection |
| `tinypar.tpar` | **Paragraph & Line Formatting** | ~0.7 MiB | Automatic line/paragraph breaks for longer dictations |

---

## Architecture

```mermaid
flowchart LR
    A["Microphone<br/>16 kHz Mono PCM"] --> B["TinyAsrEngine<br/>(Big-Core Pinned Worker)"]
    B --> C["JNI Bridge<br/>libtinyasr_jni.so (ARM64)"]
    C --> D["TinyASR Rust Core<br/>fa.tzf + Silero VAD + TinyPar"]
    D -- "Live Partial JSON" --> E["Floating Preview Pill<br/>(RTL/LTR Streaming UI)"]
    D -- "2nd-Pass Beam=4 Final" --> F["VoiceAccessibilityService"]
    F -- "1. ACTION_SET_TEXT at cursor" --> G["Active App / Gboard Field"]
    F -. "2. Sensitive Clipboard Fallback" .-> G
```

---

## Installation & Setup

### 1. Download & Install
Download the latest signed, air-gapped APK directly on your Android phone:

> **[`VoiceGboard-arm64-offline.apk`](https://github.com/crisdadario69-collab/VoiceGboard/releases/download/latest/VoiceGboard-arm64-offline.apk)**

Open the downloaded `.apk` to install (enable *"Install unknown apps"* for your browser/file manager if prompted).

> [!TIP]
> **Play Protect Blocking Install or Updates:**
> - **First-time sideload warning:** Because VoiceGboard is sideloaded (not on Google Play) and uses Accessibility + Microphone, Google Play Protect may display *"Unsafe app blocked"* or *"Blocked by Play Protect"*. Tap **More details → Install anyway** (or **Scan app** first). If no *"Install anyway"* button appears, open **Play Store → Profile icon → Play Protect → ⚙ Settings**, temporarily turn off **Scan apps with Play Protect**, install the APK, and turn Play Protect back **ON**.
> - **Updating cleanly in place:** Starting with **v1.2.0**, all GitHub Releases are signed with the same persistent release certificate (v1+v2+v3), so future updates install directly over the previous version without losing settings or Accessibility permission. *(If upgrading from v1.0/v1.1 debug-signed builds, uninstall the old version once before installing v1.2.0.)*

### 2. Grant Permissions
Open **VoiceGboard**—on first launch it unpacks the bundled models (~3–5 seconds, 100% offline). Then grant:
1. **Microphone Permission**
2. **Accessibility Service** → enable **VoiceGboard Offline Dictation**

> [!IMPORTANT]
> **Android 13–15 Sideload Quirk ("For your security, this setting is currently unavailable"):**
> Android locks Accessibility for sideloaded APKs by default. To unlock it in 15 seconds:
> 1. Tap **VoiceGboard Offline Dictation** in Accessibility once so the warning popup appears.
> 2. Return to VoiceGboard and tap **Open App Info** (or long-press the VoiceGboard icon → **App info**).
> 3. Tap the top-right **`⋮` menu → Allow restricted settings** *(on Samsung / some Android 15 phones, scroll down on the App info page to find it)* and confirm with your fingerprint/PIN.
> 4. Return to Accessibility and toggle **VoiceGboard Offline Dictation** ON.

### 3. Recommended Tweaks
- **Hide Gboard's online mic:** Open *Gboard Settings → Voice typing → Use voice typing (**Off**)*, then drag VoiceGboard's floating mic right into that top-right corner of Gboard.
- **Keep alive on aggressive OEMs (Samsung / Xiaomi / OnePlus):** Tap **Open App Info → Battery → Unrestricted** inside VoiceGboard so the OS doesn't kill the Accessibility service when you swipe the app away.
- **Tune silence auto-stop:** Use the in-app slider (`0.8s` – `5.0s`, default `2.2s`) or switch auto-stop off to finish dictations manually.

---

## Air-Gap Privacy Guarantees

VoiceGboard is verified both **at build time (in CI)** and **at runtime (inside the app)**:

- **Zero Network Permissions:** No `INTERNET`, `ACCESS_NETWORK_STATE`, or `ACCESS_WIFI_STATE`. The CI workflow fails the build automatically if `aapt2 dump permissions` detects any network permission.
- **No Cloud or Device Backups:** `android:allowBackup="false"` with explicit `backup_rules.xml` and `data_extraction_rules.xml` excluding all files and preferences from cloud backup and device transfer.
- **No Transcript Logging:** Recognized text is never written to Logcat or disk—audio buffers live solely in RAM for the duration of an utterance.
- **Sensitive Clipboard Protection:** When an app blocks `ACTION_SET_TEXT` and VoiceGboard falls back to `ACTION_PASTE`, the temporary clip is flagged `ClipDescription.EXTRA_IS_SENSITIVE = true` (Android 13+) and cleared immediately after pasting.

---

## Project Structure

```text
VoiceGboard/
├── .github/workflows/build-apk.yml   # Fast cached CI: Rust ARM64 + Gradle APK + Release
├── app/src/main/
│   ├── cpp/
│   │   ├── CMakeLists.txt            # Links libtinyasr.a with 16KB page-size alignment
│   │   └── tinyasr_jni.c             # C JNI bridge + Android big-core CPU affinity pinning
│   ├── java/com/voicegboard/tinyasr/
│   │   ├── asr/                      # ModelManager, TinyAsrNative, TinyAsrEngine, EventParser
│   │   ├── overlay/                  # VoiceOverlayController (WindowContext + draggable bubble/pill)
│   │   ├── service/                  # VoiceAccessibilityService, DictationForegroundService
│   │   └── ui/                       # MainActivity (Air-Gap verifier, setup guide, sandbox)
│   └── res/                          # Dark Material 3 layouts, vector icons, no-backup XMLs
├── docs/images/                      # README hero banner and UI showcase graphics
└── scripts/
    ├── fetch_tinyasr.sh              # Sparse-fetches pinned TinyASR source & 5 FA/EN models
    └── build_apk.sh                  # One-command local cross-compile & APK assembly
```

---

## Building from Source

### Via GitHub Actions (Recommended)
Fork this repository and trigger **Actions → Build Offline VoiceGboard APK → Run workflow**. The pipeline caches TinyASR (`libtinyasr.a` + models) and Gradle packages, producing a verified, signed `VoiceGboard-arm64-offline.apk` in ~1.5–2 minutes.

### Locally
Requires JDK 17, Rust stable + `aarch64-linux-android` target, Android SDK 35, Build-Tools 35.0.0, CMake 3.22.1, and Android NDK 27:

```bash
./scripts/fetch_tinyasr.sh
./scripts/build_apk.sh
# Output: dist/VoiceGboard-arm64-offline.apk
```

---

## Credits & License

- **ASR Engine & Quantized Models:** [TinyASR](https://github.com/dkaraush/tinyasr) by Dmytro Karaush (Apache License 2.0)
- **VAD:** [Silero VAD](https://github.com/snakers4/silero-vad) (MIT License)
- **VoiceGboard:** Released under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)
