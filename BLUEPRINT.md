# Decibelle — Project Blueprint & Source of Truth

> **Pocket mastering console for Android.**  
> System-wide multi-band EQ, dynamic bass control, sub-minimum quiet mode, limiter-protected loudness boost, live spectrum analysis, and per-output audio profiles—wrapped in a minimalist, precision-hardware interface.

---

## 1. Philosophy & Agent Autonomy

This document defines **what** Decibelle must be, **how** it should look and feel, and the **hard platform guardrails** that prevent dead ends.

**How coding agents should use this file:**
- **You are free to innovate** on internal architecture, module layout, state management, DSP curve-fitting math, smoothing algorithms, gesture ergonomics, and storage choices. Optimize for clean, idiomatic, maintainable Kotlin + Jetpack Compose.
- **Respect the Hard Guardrails (Section 6).** Every guardrail exists because of an Android OS, OEM HAL, or ARM64 build-host constraint that breaks naive implementations.
- **Ship in working vertical slices.** Every milestone should compile cleanly in CI and produce an installable APK you can test immediately on a physical Android device.

---

## 2. Core Product Goals

1. **Pro-grade audio shaping without root:** Give the user real mastering-style control over EQ, dynamics, gain staging, and bass across apps on standard (non-rooted) Android devices.
2. **Extreme volume freedom, safely:** Go *far* below Android's lowest hardware volume step for late-night listening (`-30 dB` floor) and push quiet sources up to `+14 dB` (~500% amplitude) cleanly through a brickwall limiter—with automatic ear-safety protection when switching outputs.
3. **See what you're shaping:** Show a real-time frequency analyzer right behind the interactive EQ curve, including an honest, live **Estimated Base (Pre-EQ)** reference trace so the user knows what the source audio looks like before cuts and boosts.
4. **Zero-friction control:** One unmistakable master bypass toggle (in-app and in Quick Settings), automatic preset switching per audio device, and a calm, clutter-free cockpit UI.

---

## 3. Feature Specification

### 3.1 DSP Engine (Primary Mode — Direct Engine)
Built on Android's native `DynamicsProcessing` pipeline (`API 28+`), exposing a clean mastering signal flow:

`Pre-Gain (dB)` → `Pre-EQ` → `Multi-Band Compressor + Noise Gate (MBC)` → `Post-EQ` → `Brickwall Limiter`

- **Parametric-Style Multi-Band EQ:** Present a fluid, musical parametric/graphic UX (draggable frequency/gain nodes + optional Q control) that fits cleanly onto Android's hardware-safe band budget (max 32 bands).
- **Dynamic Bass Control:** Shape low-end using EQ shelves paired with a dedicated low-frequency MBC band and limiter ceiling—tight, punchy bass without mud or clipping.
- **Compression & Gating:** Expose multi-band dynamics (4 bands recommended as default: Sub/Low, Low-Mid, High-Mid, Air) with intuitive controls for threshold, ratio, attack/release, and noise gate—tucked neatly behind a secondary tab or expandable rack so the main screen stays minimalist.
- **Sub-Minimum Volume (Night Floor):** Negative `Pre-Gain` down to `-30 dB` below Android's step-1 volume floor.
- **Loudness Boost (+14 dB / ~500% Amplitude):** Positive `Pre-Gain` driving into an always-available brickwall `Limiter` ceiling (e.g., `-1.0 dBFS` to `-0.1 dBFS`) so loud boosts increase perceived loudness without harsh digital square-wave clipping.

### 3.2 Session Attachment & System-Wide Coverage
Non-root Android restricts global audio interception. Support a layered attachment strategy:
- **Standard layer:** Listen to system audio effect session open/close broadcasts + `NotificationListenerService` to attach automatically to active media players.
- **Power-user layer (Optional, Guided In-App):** Support granting `android.permission.DUMP` via **Shizuku** or one-time **ADB** to discover and attach to apps that do not broadcast their audio sessions.
- **Graceful Recovery:** Detect when the OS or OEM audio managers (e.g., Samsung Dolby Atmos / system EQ) reclaim or disable effects, surface clear status feedback, and recover cleanly.
- *(Future / V2 Optional Engine):* An optional **Pro DSP Mode** using `AudioPlaybackCapture` + native C++/Oboe custom DSP for capture-allowed apps (enabling true custom biquads/FIR convolvers, sub-harmonic synthesis, and true raw pre-FX FFT). Do not block V1 on NDK/C++.

### 3.3 Per-Output Audio Profiles & Ear-Safety Guard
- **Automatic Output Detection:** Monitor connected outputs via `AudioDeviceCallback` and distinguish between Phone Speaker, Wired Headphones/Headset, USB-C Audio/DAC, and specific Bluetooth devices (by device type, product name, and hardware address where permitted).
- **Per-Device Memory:** Automatically load and save separate EQ curves, Pre-Gain, MBC settings, and Limiter ceilings for each output device.
- **Ear-Safety Routing Guard (Mandatory):**
  - Never allow a high positive speaker boost (e.g., `+6 dB` to `+14 dB`) to carry over accidentally when earbuds or wired headphones connect.
  - Auto-clamp or switch safely to the target output's saved profile, with a brief smooth gain ramp on profile transitions.

### 3.4 Live Spectrum Analyzer (RTA) & Estimated Base Trace
Integrate a real-time analyzer behind the interactive EQ canvas using `android.media.audiofx.Visualizer`:
- **Three Visual Layers on One Canvas:**
  1. **Live Spectrum Trace:** Smooth, logarithmically spaced frequency response (`20 Hz – 20 kHz`) with musical attack/decay ballistics (fast rise, gentle fall).
  2. **Estimated Base (Pre-EQ) Ghost Trace:** A subtle dashed/ghost curve approximating the un-EQ'd signal by mathematically subtracting the active EQ curve from the live analyzer response (`Live(f) - ActiveEQ(f)`). Clearly label it as an **Estimated Base** reference so it remains technically honest.
  3. **Interactive EQ Curve:** Crisp vector filter curve with directly draggable control nodes (double-tap to reset a node, smooth interpolation across log-frequency space).
- **Pro Analyzer Controls:** Selectable visual tilt slope (`Flat`, `3 dB/oct`, `4.5 dB/oct`), decaying peak-hold ticks, and a subtle limiter/peak ceiling LED indicator.

### 3.5 Master On / Off Control
The user must be able to toggle the entire engine cleanly with zero guesswork:
- **In-App Master Switch:** Prominent, tactile bypass switch always visible in the top header.
- **Quick Settings Tile (`TileService`):** One-tap system-wide bypass from Android's notification shade without opening the app.
- **Foreground Service Notification:** Lightweight, informative ongoing notification showing active output profile + quick bypass action.

### 3.6 Signature Mastering Extras (High Value, Zero Bloat)
Include these thoughtfully integrated tools once the core engine is rock-solid:
- **AutoEq Importer:** Parse standard `ParametricEQ.txt` and `GraphicEQ.txt` profiles (compatible with `jaakkopasanen/AutoEq`) and fit them onto Decibelle's EQ bands automatically.
- **One-Finger Tilt EQ:** A single master macro pivoting around `~1 kHz` to warm up or brighten any track instantly.
- **Dynamic Loudness (ISO 226):** Optional toggle that gently lifts bass and air frequencies as volume drops into quiet/night levels to compensate for human hearing sensitivity.
- **Loudness-Matched A/B Bypass:** Optional toggle that applies inverse gain compensation during A/B comparisons so raw volume changes don't trick the user's ears.
- **Built-in Calibration Generator:** Lightweight pink noise and sine-sweep generator inside the app to help users identify harsh earbud peaks or speaker resonances.

---

## 4. Visual Identity & UI/UX Guidelines

**Aesthetic Mandate: Precision Pocket Hardware.**  
Decibelle should feel like an ultra-clean, tactile piece of industrial audio equipment—not a flashy "gaming bass booster" or generic template app.

- **Strict Minimalism:** Generous whitespace, razor-sharp hairlines (`1dp` subtle borders), deliberate typography (clean geometric sans for labels, monospace/tabular numerals for dB, Hz, and ms readouts).
- **Strictly Forbidden:** Bloated card padding, heavy drop shadows, glossy 3D knobs, generic purple/blue "AI gradients", neon clutter, or cramped multi-row toolbars.
- **Dual Signature Themes (User-Selectable + System Auto):**
  - **Retro-Sonic Linen (Light):**
    - Canvas: Warm Linen (`#FBF9F6`)
    - Primary Accent (Active curve, master active state, key sliders): Deep Violet-Blue (`#3716AF`)
    - Surfaces & Dividers: Subtle warm off-whites and hairline stone dividers
    - Text: High-contrast charcoal ink + muted slate secondary labels
    - Ghost Base Trace: Muted translucent slate dashed line
  - **Matte Studio Dark (Dark):**
    - Canvas: Deep matte charcoal (`#0E0F12` – `#121317` range)
    - Primary Accent: Luminous Violet-Blue (calibrated for dark-surface contrast) with restrained Amber/Coral strictly for peak/limiter clipping indicators
    - Surfaces & Dividers: Hairline low-contrast technical gridlines and flat tonal steps
    - Text: Crisp off-white primary + cool grey tabular metrics
- **Single-Screen Cockpit Hierarchy:**
  1. **Header Bar:** Active output device pill (tappable to manage profiles) + **Master Bypass Toggle**.
  2. **Hero Stage:** Interactive EQ + Live RTA + Estimated Base ghost canvas occupying the prime visual focus.
  3. **Core Strip:** Tactile `Pre-Gain` slider (`-30 dB` to `+14 dB` with clear `0 dB` detent), `Tilt` / `Bass` quick macro, and `Limiter` ceiling readout.
  4. **Secondary Views (Clean bottom nav or sheet tabs):** `Dynamics` (4-band MBC & Gate), `Profiles` (Per-output manager + AutoEq import), and `Lab / Settings` (Theme, Analyzer slope, ISO 226, Calibration tone, Shizuku/DUMP helper).

---

## 5. Development Environment & Free CI/CD Workflow

### 5.1 Host Environment Reality (ARM64)
Primary development happens via SSH on an **ARM64 (`aarch64`) Linux** workstation using agentic coding tools. Official Google Android SDK native host binaries (`aapt2`, `zipalign`, `aidl`, NDK) are **not** officially distributed for Linux ARM64.

- **Rule for Coding Agents:** Do **not** spend time hacking local ARM64 Android toolchains or trying to run `./gradlew assembleDebug` locally unless an explicit verified toolchain is already configured.
- **Build & Verify Loop:** Write clean code → push to GitHub → let **GitHub Actions** (`ubuntu-latest` x86_64) compile, lint, and run JVM unit tests → inspect logs via `gh run view --log-failed` if anything breaks → install the resulting `.apk` directly on hardware from GitHub Actions artifacts or Releases.

### 5.2 Free Public-Repo CI Requirements
Because Decibelle lives in a **public GitHub repository**, standard `ubuntu-latest` runners are **free**.
- Maintain `.github/workflows/android-apk.yml` using modern runner/action majors (`actions/checkout`, `actions/setup-java` with Temurin JDK 17+, `gradle/actions/setup-gradle`, `actions/upload-artifact`).
- Configure artifact retention to **7 days** (keeps artifact storage minimal and free).
- Automatically publish signed or debug APKs to **GitHub Releases** whenever a `v*` tag is pushed so anyone can download and test with one tap.
- Run fast pure-JVM unit tests (DSP curve math, AutoEq parser, profile matching logic, safety clamp rules) on every push.

---

## 6. Hard Technical Guardrails (Non-Negotiable)

Coding agents have full architectural freedom **inside** these boundaries:

1. **No Legacy Effect APIs:** Never use deprecated/unreliable `android.media.audiofx.Equalizer` or `android.media.audiofx.BassBoost`. Use `DynamicsProcessing` (API 28+) exclusively for the Direct Engine.
2. **AIDL Band Cap:** Cap `DynamicsProcessing` EQ stages at **32 bands maximum** (Android 15+ AIDL Audio HAL clamps/ignores bands above 32).
3. **Required Variant Flag:** Always initialize `DynamicsProcessing.Config.Builder` with `VARIANT_FAVOR_FREQUENCY_RESOLUTION` (`0`). The time-resolution variant fails on Android.
4. **Limiter Protection Always Wired:** Positive `Pre-Gain` boosts must always feed through the active `Limiter` stage to prevent unclipped raw digital overload.
5. **Android 14 / 15+ Foreground Service Compliance:**
   - Declare explicit `foregroundServiceType` attributes in `AndroidManifest.xml`.
   - Handle `POST_NOTIFICATIONS` (API 33+) and `BLUETOOTH_CONNECT` (API 31+) gracefully without crashing when denied.
   - Never start a `mediaPlayback` foreground service from `BOOT_COMPLETED` (prohibited on Android 15+).
6. **Visualizer Threading & Permissions:**
   - Guard `Visualizer` cleanly behind `RECORD_AUDIO` permission; if denied, the DSP engine and EQ controls must still work 100% with the analyzer gracefully showing an unobtrusive enable prompt.
   - Do FFT magnitude conversion, log-frequency binning, and smoothing off the UI main thread so Compose stays locked at 60/120 fps.
7. **Deterministic Math Separation:** Keep parametric-to-32-band curve fitting, AutoEq file parsing, ISO 226 compensation curves, and output-routing safety clamp logic in pure Kotlin (zero Android framework dependencies) so they are fast and easy to unit-test in CI.
8. **No Fake Features:** If a feature relies on an estimation (like the Estimated Pre-EQ trace) or optional permission (like Shizuku/`DUMP` for hidden sessions), communicate it transparently in the UI.

---

## 7. Milestone Skeleton

Work through these phases sequentially, keeping `main` green and shippable at the end of every milestone:

- **Milestone 0 — Skeleton & Green CI:**  
  Initialize modern Kotlin + Jetpack Compose project, set up the dual theme token system (`Retro-Sonic Linen` & `Matte Studio Dark`), add `.github/workflows/android-apk.yml`, verify green APK build + Release upload on GitHub.
- **Milestone 1 — Core Audio Engine & Master Bypass:**  
  Implement `ForegroundService`, `DynamicsProcessing` controller (32-band Pre/Post EQ, 4-band MBC, Limiter, `-30 dB` to `+14 dB` Pre-Gain), session tracking (broadcasts + `NotificationListenerService` + optional `DUMP`/Shizuku path), in-app Master Toggle, and Quick Settings `TileService`.
- **Milestone 2 — Per-Output Profiles & Ear-Safety Guard:**  
  Implement `AudioDeviceCallback` device fingerprinting, persistent per-output profile storage, automatic profile switching, and the speaker-to-headphone boost clamp / smooth gain ramp.
- **Milestone 3 — Hero EQ Canvas & Live RTA:**  
  Build the custom Compose `Canvas` with draggable parametric nodes (mapped via pure-Kotlin curve fitting to the 32 bands), `Visualizer` background FFT pipeline, smoothed live trace, **Estimated Base (Pre-EQ)** ghost overlay, tilt slope selector, and peak/limiter indicator.
- **Milestone 4 — Mastering Extras & Polish:**  
  Add `Dynamics` rack UI (4-band MBC + Gate), `Tilt EQ` macro, `AutoEq` text importer, `ISO 226` low-volume loudness compensation, `Loudness-Matched A/B` compare, and the pink-noise / sine-sweep `Calibration Generator`.
- **Milestone 5 — Public Release Readiness (and Optional V2 Pro Engine):**  
  Write a crisp public `README.md` with screenshots, Shizuku/ADB setup guide, APK download badge, and (optionally) explore a toggleable `AudioPlaybackCapture` + Oboe/C++ Pro DSP mode for capture-allowed apps.