# DSP Mathematics Reference

All DSP calculations live in pure Kotlin inside `:core:dsp` (`dev.decibelle.core.dsp`).

## 1. 32-Band Log-Spaced Center Grid (`BiquadCurveFitter`)

Android 15+ AIDL Audio HAL clamps `DynamicsProcessing` EQ stages to **32 bands maximum**. Decibelle uses a deterministic logarithmically spaced grid spanning `20 Hz` to `20,000 Hz`:

$$f_i = 20 \cdot \left(\frac{20000}{20}\right)^{\frac{i}{31}}, \quad i \in [0, 31]$$

Each band `i` is assigned a cutoff frequency equal to the geometric midpoint between neighboring centers (or `20 kHz` for the top band) and receives the summed dB response of:
- User parametric nodes (`PEAKING`, `LOW_SHELF`, `HIGH_SHELF`, `LOW_PASS`, `HIGH_PASS`)
- Master `Tilt EQ` macro
- Dynamic `Bass` macro

### RBJ Biquad Magnitude Evaluation

Using the Audio EQ Cookbook coefficients $(b_0, b_1, b_2, a_0, a_1, a_2)$ normalized by $a_0$ at reference sample rate `48 kHz`, the frequency response magnitude in dB at $\omega = 2\pi f / f_s$ is computed from:

$$|H(e^{j\omega})|^2 = \frac{(b_0 + b_1\cos\omega + b_2\cos 2\omega)^2 + (b_1\sin\omega + b_2\sin 2\omega)^2}{(1 + a_1\cos\omega + a_2\cos 2\omega)^2 + (a_1\sin\omega + a_2\sin 2\omega)^2}$$

$$G_{\text{dB}}(f) = 10 \log_{10}(\max(|H(e^{j\omega})|^2, 10^{-12}))$$

Outputs are strictly sanitized against `NaN`/`Infinity` and clamped safely to `[-24 dB, +24 dB]`.

## 2. Tilt EQ & Dynamic Bass (`TiltEqMath`)

- **Tilt EQ:** Pivots symmetrically around `1000 Hz` (`slope` from `-6` to `+6 dB/oct`):
  $$\Delta G_{\text{tilt}}(f) = \text{clamp}\left(\text{slope} \cdot \log_2\left(\frac{f}{1000}\right), -12, +12\right)$$
  Positive tilt brightens air and gently tucks bass; negative tilt warms tone without muddying mids.
- **Bass Macro:** Smooth low-shelf contour below `~120 Hz` scaled to avoid bloating vocal fundamentals.

## 3. ISO 226 Low-Volume Loudness (`Iso226Loudness`)

Human ear sensitivity drops sharply at bass and extreme treble frequencies at low listening levels. When `ISO 226` is enabled, Decibelle applies an automatic **Post-EQ** contour proportional to attenuation depth below `0 dB` (ramping smoothly from `0` at `>= 0 dB` Pre-Gain to full compensation at `-30 dB`) scaled by the user's `intensity` (`0.0..1.0`). Because it runs in **Post-EQ**, the main Pre-EQ curve stays uncluttered and honest.

## 4. Live Spectrum & Estimated Base Trace (`FftSpectrumProcessor`)

1. **Window/Magnitude:** Android `Visualizer` returns interleaved `(real, imag)` bytes from a capture FFT. Decibelle computes bin magnitudes into pre-allocated `FloatArray` buffers.
2. **Log Binning:** Linear FFT bins are energy-averaged into logarithmically spaced display bins (`20 Hz – 20 kHz`).
3. **Display Tilt Slope:** Optional visual slope (`Flat`, `3.0 dB/oct`, `4.5 dB/oct` centered at `1 kHz`) so pink-noise-like music reads horizontally.
4. **Asymmetric Ballistics:** Fast attack (`0.65`) catches transients; gentle exponential decay keeps the curve musical and readable.
5. **Peak-Hold Ticks:** Hold peaks briefly before decaying smoothly downward.
6. **Estimated Base (Pre-EQ) Ghost Curve:**
   $$\text{Base}_{\text{est}}(f) = \text{Live}(f) - \text{ActiveEQ}(f)$$
   This provides a mathematically honest approximation of the source spectrum before cuts and boosts without claiming raw pre-FX tap access (which non-root `Visualizer` cannot supply).

## 5. Gain Staging & Ear-Safety (`EarSafetyGuard`, `GainRampMath`)

- **Sub-minimum Quiet Floor:** `-30 dB` Pre-Gain (~3.16% linear amplitude) below hardware step 1.
- **Loudness Boost:** Up to `+14 dB` Pre-Gain (~5.01× linear amplitude), always routed into the brickwall limiter (`-1.0` to `-0.1 dBFS` ceiling).
- **Ear-Safety Transition:** Switching from Speaker (or a boosted route `> +3 dB`) to Wired Headphones, USB-DAC, or Bluetooth earbuds automatically loads the target device's saved profile and clamps unsafe carryover boosts to `<= 0 dB` (or target safe max), ramping gain smoothly over ~220–300 ms to avoid startling pops.

## 6. Loudness-Matched A/B Bypass (`LoudnessMatchCalculator`)

Compares the perceptual energy delta introduced by `Pre-Gain + EQ + Tilt + Bass` so toggling A/B applies inverse makeup gain during bypass—preventing "louder = better" bias when evaluating EQ changes.

## 7. Calibration Signal Math (`CalibrationSignalMath`)

- **Pink Noise:** Paul Kellet 7-state Voss-McCartney filter normalized safely to `-12 dBFS` peak ceiling.
- **Logarithmic Sine Sweep:** `20 Hz` → `20 kHz` constant-phase chirp revealing speaker resonances and earbud treble peaks.
- **Reference Tone:** Pure phase-continuous sine wave at user-selected frequency (`20 Hz`..`20 kHz`).
