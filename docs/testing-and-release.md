# Testing & Release Guide

## 1. Local Pure-JVM Tests (ARM64 Linux or x86_64)

No Android SDK is required to run the full DSP test suite:

```bash
./gradlew -PjvmOnly=true :core:dsp:test
```

Covers:
- RBJ biquad magnitude curves & 32-band projection (`BiquadCurveFitterTest`)
- Tilt EQ pivot, ISO 226 equal-loudness contours, loudness-matched A/B, raised-cosine gain ramps (`TiltAndIso226Test`)
- FFT-to-log binning, slope compensation, asymmetric ballistics, Estimated Base trace, peak-hold decay (`FftSpectrumProcessorTest`)
- AutoEq `ParametricEQ.txt` and `GraphicEQ.txt` parsing & malformed input warnings (`AutoEqParserTest`)
- Ear-Safety boost clamps & device key normalization (`EarSafetyGuardTest`)
- Pink noise, log sine sweep, and reference tone PCM ceiling checks (`CalibrationSignalMathTest`)

## 2. Remote CI Verification (GitHub Actions)

Every push to `main` and every `v*` tag triggers `.github/workflows/android-apk.yml` on `ubuntu-latest`:

```bash
./gradlew --stacktrace \
  :core:dsp:test \
  :app:testDebugUnitTest \
  :app:lintDebug \
  :app:assembleDebug \
  :app:assembleRelease
```

Artifacts are retained for **7 days** (free on public repositories) with `SHA256SUMS.txt`.

## 3. Physical Hardware QA Checklist (Including Budget Phones)

Recommended target baseline: **Samsung Galaxy A05s** (Snapdragon 680, 4 GB RAM, Adreno 610) or equivalent mid-tier Android 12–15 device.

1. **Cold Launch & Theme Switching:** Launch in both light and dark system modes; confirm zero white/black flash on startup and clean status-bar icon contrast across `System`, `Linen`, and `Studio Dark`.
2. **Core Audio Path & Bypass:** Enable master switch with a cooperative player (e.g., Spotify, VLC, Poweramp). Sweep `Pre-Gain` down to `-30 dB` (night floor) and up to `+14 dB` (confirm brickwall limiter catches peaks without harsh digital clipping). Toggle Quick Settings Tile bypass from the notification shade.
3. **Ear-Safety Routing Guard:** Boost speaker profile to `+10 dB`, then plug in wired headphones or connect Bluetooth earbuds. Confirm the orange safety banner appears and gain clamps safely with a smooth ramp (no loud pop).
4. **Live RTA & Estimated Base:** Grant `RECORD_AUDIO`, play music, verify smooth log spectrum, dashed `EST. BASE (PRE-EQ)` trace, decaying peak-hold ticks, and limiter LED. Revoke `RECORD_AUDIO` and confirm EQ/DSP continues working seamlessly with the unobtrusive `Enable Live RTA` pill.
5. **Low-End Fluidity:** Switch Lab → Analyzer to `Eco 20 Hz`, drag EQ nodes rapidly while audio plays, and verify smooth touch tracking. Lock the screen and confirm DSP stays active while Visualizer pauses.
6. **AutoEq Import:** Import `docs/samples/sample-parametric-eq.txt` and `docs/samples/sample-graphic-eq.txt` from the Profiles screen and verify preamp headroom and node placement.
7. **OEM Reclamation (Samsung):** Toggle Dolby Atmos / SoundAlive EQ; confirm honest reclamation notice appears in Console and `RECLAIM` recovers cleanly.

## 4. Publishing a Release

```bash
git tag -a v0.1.0 -m "Decibelle v0.1.0"
git push origin v0.1.0
```

GitHub Actions automatically builds both APKs, generates `SHA256SUMS.txt`, and publishes them to the matching GitHub Release.

### Optional Release Keystore Secrets
Without repository secrets, `assembleRelease` falls back to signing with the debug key so release APKs remain immediately installable for testing. To sign with your own release key in CI, configure:
- `DECIBELLE_KEYSTORE_PATH`
- `DECIBELLE_KEYSTORE_PASSWORD`
- `DECIBELLE_KEY_ALIAS`
- `DECIBELLE_KEY_PASSWORD`
