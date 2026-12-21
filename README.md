<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/decibelle-icon-dark.svg" />
    <img src="docs/assets/decibelle-icon.svg" width="96" height="96" alt="Decibelle icon" />
  </picture>
</p>

<h1 align="center">Decibelle</h1>

<p align="center">
  <strong>Pocket mastering console for Android.</strong><br/>
  System-wide multi-band EQ, 4-band dynamics &amp; noise gate, sub-minimum quiet mode (−30 dB), limiter-protected loudness boost (+14 dB), live spectrum analyzer with estimated pre-EQ trace, and automatic per-output profiles — zero root required.
</p>

<p align="center">
  <a href="https://github.com/TawanaState/decibel/actions/workflows/android-apk.yml">
    <img src="https://github.com/TawanaState/decibel/actions/workflows/android-apk.yml/badge.svg" alt="CI status" />
  </a>
  <a href="https://github.com/TawanaState/decibel/releases/latest">
    <img src="https://img.shields.io/github/v/release/TawanaState/decibel?color=3716AF&label=Download%20APK" alt="Latest release" />
  </a>
  <img src="https://img.shields.io/badge/Android-9.0%2B%20(API%2028–35)-156947" alt="Android API 28-35" />
</p>

---

## Highlights

- **Mastering Signal Flow (`DynamicsProcessing`, API 28+):**  
  `Pre-Gain (−30 .. +14 dB)` → `32-band Pre-EQ` → `4-band MBC & Noise Gate` → `32-band Post-EQ (ISO 226)` → `Always-Wired Brickwall Limiter`
- **Live RTA + Honest Estimated Base Trace:**  
  Interactive parametric EQ canvas with draggable nodes (double-tap to reset), smooth log-frequency spectrum, decaying peak-hold ticks, limiter ceiling LED, and a dashed **Estimated Base (Pre-EQ)** overlay (`Live(f) − ActiveEQ(f)`).
- **Per-Output Memory & Ear-Safety Guard:**  
  Automatically tracks Phone Speaker, Wired Headphones, USB-DAC, and Bluetooth devices. Never carries a speaker boost onto headphones or earbuds — clamps and ramps smoothly.
- **Mastering Extras, Zero Bloat:**  
  AutoEq `ParametricEQ.txt` / `GraphicEQ.txt` importer, one-finger `Tilt` & `Bass` macros, `ISO 226` low-volume contour, loudness-matched `A/B` bypass, built-in pink noise / log sine sweep / reference tone generator, and Quick Settings Tile bypass.
- **Engineered for Budget & Mid-Tier Androids:**  
  Optimized for devices like the **Samsung Galaxy A05s** (Snapdragon 680 / 4 GB RAM / Adreno 610): zero per-frame Canvas allocations, 0 Compose recompositions/sec during live RTA, `Eco 20 Hz` mode, automatic `Visualizer` pause when backgrounded, and R8 full-mode shrinking.
- **+24 dB Clean-Punch Bass Macro:**  
  Full `-6 .. +24 dB` low-end boost with toggleable **Clean Bass Punch** (tighter `95 Hz` sub shelf + proportional `250 Hz` mud-carve + subtle `850 Hz` harmonic growl) or classic raw `120 Hz` shelf.
- **Nashville Number System Key, Bass Root & Chord Tracker:**  
  Zero-prompt passive key & chord estimation (`EST · FFT`) plus opt-in **Studio Bass Ear** (`AudioPlaybackCapture`, API 29+) featuring a 33-note semitone Goertzel bass detector (`B0–G3`), bass-anchored slash chords (`1 → 5/7 → 6m → 4`), manual key lock, and toggleable **Relative Major (`6m`)** vs **Minor Tonic (`1m`)** notation.
- **Per-Device Stereo L/R Balance & Slimmer Capsule Dock:**  
  Attenuate-only L/R balance (`±12 dB`, zero clipping, saved per output device) in **Dynamics** with a live clickable `BAL` readout on **Console**, paired with a refined `60.dp` floating hairline capsule dock.
- **Dual Signature Themes:**  
  **Retro-Sonic Linen** (`#FBF9F6` / `#3716AF`), **Matte Studio Dark** (`#0E0F12` / `#8E7BFF`), and **System Auto** with tabular monospace (`tnum`) readouts.

## Install

1. Download the latest APK from [GitHub Releases](https://github.com/TawanaState/decibel/releases/latest) (pick the slim R8-minified `release` APK for everyday use).
2. Enable **Install unknown apps** if prompted and install.
3. Optional: grant `RECORD_AUDIO` in-app for the Live RTA spectrum analyzer (DSP & EQ work 100% even without it).

## Optional Power-User Session Discovery (`DUMP`)

Apps that omit standard Android audio effect broadcasts can still be discovered via Shizuku or a one-time ADB grant:

```bash
adb shell pm grant dev.decibelle.app android.permission.DUMP
```

See [docs/shizuku-adb-guide.md](docs/shizuku-adb-guide.md) for Shizuku and troubleshooting details.

## Repository Structure

```text
├── core/dsp/        Pure-Kotlin DSP engine (RBJ biquads, RTA, AutoEq, ISO 226, safety, PCM gen)
├── app/             Minimalist Jetpack Compose app (DynamicsProcessing, FGS, Tile, 4 screens)
├── docs/            Architecture, DSP math, low-end tuning, brand/icon, Shizuku/ADB guide
├── log.md           Living engineering & verification log
└── .github/         Free public-repo CI & tag-based APK release workflow
```

## Documentation

- [Architecture & Guardrails](docs/architecture.md)
- [DSP Mathematics Reference](docs/dsp-math.md)
- [Low-End Android Optimization](docs/low-end-optimization.md)
- [Brand & Parametric Crest Icon](docs/brand-and-icon.md)
- [Shizuku & ADB Session Guide](docs/shizuku-adb-guide.md)
- [Testing & Release Guide](docs/testing-and-release.md)
- [Engineering Log](log.md)

## Development & Tests

Pure-JVM DSP tests run natively on ARM64 Linux or x86_64 with JDK 21 (no Android SDK required):

```bash
./gradlew -PjvmOnly=true :core:dsp:test
```

Full Android unit tests, lint, debug APK, and R8 release APK builds run automatically in GitHub Actions (`.github/workflows/android-apk.yml`).

---

## Credits

Built as a hobby project by **Tawananyasha Mukoriwo** ([@TawanaState](https://github.com/TawanaState)) — a drummer and bassist who loves making the low end punch and the whole mix shine.
