# Decibelle Architecture

Decibelle is a minimalist, non-root mastering console for Android (`API 28+`, `targetSdk 35`) designed around two strict engineering principles:

1. **Deterministic pure-Kotlin DSP separation (`:core:dsp`)** — zero Android framework imports so all curve math, AutoEq parsing, psychoacoustic compensation, FFT spectrum processing, calibration signal synthesis, and ear-safety logic run locally on ARM64 in milliseconds.
2. **Hardware-safe, low-overhead Android shell (`:app`)** — exclusively uses `DynamicsProcessing` (never legacy `Equalizer`/`BassBoost`), enforces Android 14/15+ foreground service rules, and keeps Compose frame times flat on budget chipsets such as Snapdragon 680 / Galaxy A05s.

## Module Layout

```text
decibel/
├── core/dsp/                          Pure Kotlin/JVM (0 Android deps)
│   └── dev.decibelle.core.dsp
│       ├── model/                     @Serializable immutable configs & frames
│       ├── math/                      RBJ biquads, 32-band fitting, Tilt, ISO 226, ramp
│       ├── rta/                       Pre-allocated FFT→log binning & Estimated Base
│       ├── autoeq/                    ParametricEQ.txt & GraphicEQ.txt parser
│       ├── safety/                    EarSafetyGuard & OutputDeviceMatcher
│       ├── presets/                   Built-in mastering presets
│       └── generator/                 Pink noise, log sweep & reference sine PCM
└── app/                               Android Jetpack Compose app (R8 full mode)
    └── dev.decibelle.app
        ├── audio/                     DynamicsProcessing, sessions, routing, RTA, FGS, BassEarCaptureService
        ├── data/                      DataStore repository & split StateFlows (incl. HarmonySnapshot)
        ├── tile/                      Quick Settings TileService
        └── ui/                        Dual theme, floating capsule dock, Canvas, NashvilleHarmonyBar, 4 screens
```

## Signal Flow (Direct Engine)

```text
[App Audio Session]
        │
        ▼
┌─────────────────────────────────────────────┐
│        DynamicsProcessing (API 28+)         │
│   VARIANT_FAVOR_FREQUENCY_RESOLUTION (0)    │
│                                             │
│  Pre-Gain (-30 dB .. +14 dB)                │
│      │                                      │
│      ▼                                      │
│  Pre-EQ (32 log-spaced bands, 20–20 kHz)    │  ◄── Parametric nodes + Tilt + Bass
│      │                                      │
│      ▼                                      │
│  MBC (4 bands: Sub, Low-Mid, High-Mid, Air) │  ◄── Ratio, threshold, knee, gate
│      │                                      │
│      ▼                                      │
│  Post-EQ (32 bands, enabled only if active) │  ◄── ISO 226 low-volume contour
│      │                                      │
│      ▼                                      │
│  Brickwall Limiter (always wired)           │  ◄── Protects +14 dB boosts
└─────────────────────────────────────────────┘
        │
        ▼
[AudioOutput: Speaker / Wired / USB-DAC / BT]
```

## Session Attachment Strategy

Non-root Android restricts raw global audio interception. Decibelle layers three non-destructive strategies:

1. **System audio effect broadcasts (`ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` / `CLOSE`)** — zero extra permissions; attaches automatically to cooperative players.
2. **Notification Listener (`DecibelleNotificationListener`)** — detects active media sessions and package changes even when players delay broadcasts.
3. **Optional `DUMP` via Shizuku or one-time ADB (`ShizukuDumpHelper` + `DumpSessionParser`)** — discovers hidden `AudioTrack` / player sessions via `dumpsys audio` without root.
4. **Optional Global Mix (Session `0`)** — toggleable fallback for devices/OEM HALs that permit session-0 attachment.

When OEM audio managers (e.g., Samsung Dolby Atmos / system EQ) reclaim control, `OnControlStatusChangeListener` and `OnEnableStatusChangeListener` surface the exact status in the UI and offer one-tap recovery.

## Reactive State & Zero-Jank Separation

`DecibelleStateHolder` exposes **two independent flows**:
- `uiState: StateFlow<DecibelleUiState>` — low-frequency profile, toggle, routing, diagnostics, and theme state.
- `rtaFrame: StateFlow<RtaFrame>` — high-frequency spectrum data collected **only** inside `EqRtaCanvas`'s draw phase (`Canvas { ... }`), producing **0 Compose recompositions per second** during playback.

## Guardrail Compliance Matrix

| Guardrail | Enforcement |
| :--- | :--- |
| No legacy Effect APIs | `DynamicsProcessing` exclusively; zero `Equalizer`/`BassBoost` imports |
| AIDL band cap | `MAX_EQ_BANDS = 32` hard cap on Pre-EQ and Post-EQ |
| Required variant flag | `DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION` (`0`) |
| Always-wired limiter | `limiterInUse = true`, enabled whenever engine is active |
| Android 14/15+ FGS | `foregroundServiceType="mediaPlayback"`, `ServiceCompat.startForeground`, no `BOOT_COMPLETED` FGS |
| Guarded permissions | Graceful denial handling for `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `BLUETOOTH_CONNECT` |
| Pure-Kotlin math | `:core:dsp` uses zero Android dependencies |
| Honest UX | Estimated Pre-EQ trace explicitly labeled `EST. BASE (PRE-EQ)` |
