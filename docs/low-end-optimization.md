# Low-End Android Optimization Guide

Decibelle is engineered to feel instant, calm, and battery-friendly on budget and mid-tier phones (for example: **Samsung Galaxy A05s** — Snapdragon 680, 4 GB RAM, Adreno 610 GPU, 90 Hz LCD).

## Performance Budget & Architecture Choices

| Area | Strategy | Concrete Impact |
| :--- | :--- | :--- |
| **APK Size & Startup** | R8 full mode (`isMinifyEnabled = true`, `isShrinkResources = true`), zero Hilt/Room/Retrofit/Compose-icon-pack bloat | Slim APK, faster cold start and lower Dalvik/ART RAM footprint |
| **Live RTA Rendering** | Live `RtaFrame` read exclusively inside `Canvas` draw scope | **0 Compose recompositions/sec** during live audio playback |
| **GC Pressure** | Pre-allocated `FloatArray` FFT buffers in `FftSpectrumProcessor`, `remember { Path() }` + `path.rewind()` in `EqRtaCanvas` | Virtually zero per-frame allocations → no GC stutter on 4 GB devices |
| **Text Layout** | Grid frequency/dB labels measured once via `TextMeasurer` in `remember` | Eliminates per-frame text shaping overhead |
| **GPU Overdraw** | Flat tonal surfaces, `1dp` hairlines, zero `Modifier.blur`, zero drop shadows, zero animated gradients | Locked frame pacing even on Adreno 610 / Mali-G52 |
| **Adaptive Frame Rate** | `Eco 20 Hz` / `Balanced 30 Hz` / `Smooth 60 Hz` selectable in Lab (`Eco` auto-recommended on low-RAM devices) | Cuts CPU/GPU wakeups dramatically during long sessions |
| **Background CPU** | `LifecycleEventEffect` pauses/releases `Visualizer` on `ON_STOP` and resumes on `ON_START` | Audio DSP stays active with **0% visualizer CPU** when screen is off or backgrounded |
| **Tabular Numerals** | `fontFeatureSettings = "tnum"` on monospace readouts | Zero horizontal relayout jitter as dB/Hz numbers update |
| **Lazy Post-EQ** | Post-EQ stage disabled when `ISO 226` compensation is flat/off | Saves native audio HAL cycles |
| **Bass Ear Harmony DSP** | 8× decimation (`48 kHz → 6 kHz`), 33-note Goertzel bank (`B0–G3`), pre-allocated 4096-pt radix-2 FFT run at `~8 Hz` (`120 ms` cadence) off-main | Exact bass root & Nashville chords with ~2% CPU and zero GC stutter |

## Testing Checklist on Budget Hardware

- Play audio continuously for 30+ minutes with screen off → confirm DSP stays attached and battery impact remains negligible.
- Open Console with live RTA on `Eco 20 Hz` → drag EQ nodes rapidly and confirm touch response stays locked without frame drops.
- Toggle `RECORD_AUDIO` off in system settings → confirm EQ, Dynamics, Profiles, and Quick Settings Tile continue working with zero errors.
- Switch rapidly between Speaker (`+10 dB` boost) and wired earbuds/Bluetooth → confirm Ear-Safety clamp engages with a smooth ramp and no pop.
- Test alongside Samsung Dolby Atmos / SoundAlive → confirm OEM reclamation banner appears honestly when overridden and one-tap Reclaim recovers control.
