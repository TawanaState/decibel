# Decibelle Build & Engineering Log

> Living engineering log tracking architecture decisions, DGX Spark host specs, Claude Code collaboration splits, verification results, and CI/Release milestones.

## Host Environment Snapshot
- **Machine:** DGX Spark (`Linux aarch64`, 20-core Cortex-X925/A725, 121 GiB RAM, 2.5 TiB free NVMe, NVIDIA GB10)
- **Local Toolchain:** OpenJDK 21 (`aarch64`) + Gradle 8.13 wrapper (strictly for pure-JVM `:core:dsp:test` — **zero** local Android SDK builds per `AGENT.md` / `BLUEPRINT.md` §5.1)
- **Remote Build Host:** GitHub Actions `ubuntu-latest` (x86_64) via `.github/workflows/android-apk.yml`
- **Multi-Agent Workflow:** Antigravity + Claude Code CLI (`opus`, `--effort high`) working on strictly disjoint directory scopes to avoid collisions and conserve tokens.

## Verified Stack (`gradle/libs.versions.toml`)
- Gradle `8.13` · AGP `8.10.1` · Kotlin `2.1.21` (Compose + Serialization plugins)
- `compileSdk = 35` · `targetSdk = 35` · `minSdk = 28`
- Compose BOM `2025.05.01` · `core-ktx:1.16.0` · `activity-compose:1.10.1` · `lifecycle:2.9.0` · `datastore-preferences:1.1.6`
- `kotlinx-coroutines:1.10.2` · `kotlinx-serialization-json:1.8.1`
- `dev.rikka.shizuku:api:13.1.5` · `dev.rikka.shizuku:provider:13.1.5`
- Zero bloat: no `material-icons-extended`, Hilt, Room, Retrofit, or third-party charting libraries.

---

## Milestone 0 — Skeleton, Scalable Icon, Dual Theme & CI Pipeline
**Status:** ✅ GREEN CI (`3f79af5`)
- GitHub Actions Run [`50761402719`](https://github.com/TawanaState/decibel/actions/runs/50761402719): `success` in `4m5s` — `:core:dsp:test`, `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleRelease` (R8 full mode), and APK artifact upload (7-day retention) all passed on first attempt.

---

## Parallel Sprint — Milestones 1–4 (Disjoint Multi-Agent Execution)
**Status:** ✅ GREEN CI (`d386f5e`) — now hardening from Claude Opus audit before `v0.1.0`
- Commit `a8df04e` (58 files, +9,990 / -50 lines) compiled cleanly on **both** `compileDebugKotlin` and `compileReleaseKotlin` on first attempt in CI run [`50765390606`](https://github.com/TawanaState/decibel/actions/runs/50765390606).
- Commit `d386f5e` fixed `StateHolderTest`, `DUMP` lint annotation, and API 33+ notification guard -> **GitHub Actions Run [`50766250701`](https://github.com/TawanaState/decibel/actions/runs/50766250701): `success` in `2m40s`!**
  - `:core:dsp:test`: **66/66 passed**
  - `:app:testDebugUnitTest`: **20/20 passed**
  - `:app:lintDebug`: **0 errors**
  - `app-debug.apk`: **29 MB** (`6edd9793...`)
  - `app-release.apk` (R8 full mode + shrunk): **2.5 MB** (`a2419987...`)

---

## Pre-Release Hardening (Claude Opus Read-Only Audit Fixes)
**Status:** ✅ GREEN CI (`575c49a`) & Released as [`v0.1.0`](https://github.com/TawanaState/decibel/releases/tag/v0.1.0)
- **H-1 (Ear safety):** Bypassed 250 ms debounce in `OutputRouteMonitor` when high-sensitivity sinks connect; capped downward safety ramp in `EarSafetyGuard` at `30 ms` (verified with `highSensitivityDownwardClampRampsWithin40ms`).
- **H-2 (Cold-start race):** Added touched-field merging + ear-safety sanitization on DataStore restore in `DecibelleStateHolder` so cold-start route changes and QS Tile toggles cannot be overwritten.
- **H-3 (Snapdragon 680 binder flood):** Added per-stage dirty versioning in `DynamicsEngineController` + `conflate()` / `33 ms` pacing in `DecibelleAudioService`.
- **H-4 (Permissions):** Combined `POST_NOTIFICATIONS` + `BLUETOOTH_CONNECT` into one `RequestMultiplePermissions` launch in `DecibelleRoot`.
- **M-1 / M-3 / M-4 / M-5 / M-7 / M-8 / M-10:** Fixed double-reclaim, FGS start refusal rollback, Console-only RTA visibility (`isAnalyzerVisible`), conditional `DUMP` polling, empty-range MBC cutoff clamp, per-entry corrupt JSON recovery, and bounded off-main AutoEq file reading + 200 ms parse debounce.
- **L-1 / L-2 / L-7 / L-8 / L-9:** Fixed low-RAM `BALANCED`/`ECO` default (`analyzerPerformanceMode: String?`), `NaN` pre-gain rejection + `CoroutineExceptionHandler`, limiter ratio floor `>= 4`, Nyquist bin floor in `FftSpectrumProcessor`, and honest ear-safety cap text.
- Added regression tests covering `H-1`, `H-2`, `M-8`, `L-1`, and `L-2`.

---

## Milestone 5 — Public Release `v0.1.0`
**Status:** ✅ PUBLISHED
- Local pure-JVM `:core:dsp:test`: **67/67 passed** (`BUILD SUCCESSFUL in 1s`).
- CI run [`50767136277`](https://github.com/TawanaState/decibel/actions/runs/50767136277) (`575c49a`): `success` in `2m31s` (`:core:dsp:test`, `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleRelease`).
- Tag `v0.1.0` release run [`50767638869`](https://github.com/TawanaState/decibel/actions/runs/50767638869): `success` in `1m05s` (`Build, Lint & Test in 53s` + `Publish GitHub Release in 12s`).
- **GitHub Release:** [`https://github.com/TawanaState/decibel/releases/tag/v0.1.0`](https://github.com/TawanaState/decibel/releases/tag/v0.1.0)
  - `app-release.apk`: `2,551,515 bytes` (~2.5 MB, R8 full mode + resource shrinking, SHA-256 `ce53f24c3571c108ba037f0e31b173349b1d8581579c37e9951079d86c71e5d6`)
  - `app-debug.apk`: `29,444,829 bytes` (~29 MB, SHA-256 `f2880abecd6a01a5e5e5221fd9599a4340e60e4e0f8560c14ffc8dd1582e3fa3`)
  - `SHA256SUMS.txt`: `162 bytes`
- **Known Follow-ups for `v0.2.0` (non-blocking):** Optional Shizuku `UserService` to automate `pm grant DUMP`, split `EqRtaCanvas` into static + dynamic `Canvas` layers (`M-9`), stop FGS when master is off and UI leaves foreground (`M-2`), and migrate `kotlinOptions` -> `compilerOptions` (`L-11`).

---

## Release `v0.2.0` — Modern Dock, +24 dB Clean-Punch Bass, Nashville Harmony Engine & Credits
**Status:** ✅ PUBLISHED — [`v0.2.0`](https://github.com/TawanaState/decibel/releases/tag/v0.2.0)
- **Worker 1 (`opus`, high, `core/dsp/`):** ✅ Completed `TiltConfig.cleanBassPunch`, `TiltEqMath` `+24 dB` ceiling + `95 Hz` 3rd-order punch shelf + `250 Hz` mud-carve + `850 Hz` growl, and pure-Kotlin `harmony/` (`HarmonyModels`, `BassPitchDetector` 33-note `B0..G3` Goertzel bank with 600 Hz LPF / 8× decimation, `ChromagramExtractor` in-place 4096-pt radix-2 FFT, `NashvilleFormatter` relative-major `6m` & minor-tonic `1m` + slash chords, `NashvilleHarmonyTracker` Temperley 24-key estimator + hysteresis + dwell filter). Local ARM64 run: **`BUILD SUCCESSFUL in 4s` — 82/82 tests passed** (`HarmonyAndNashvilleTest`: 12, `TiltAndIso226Test`: 15).
- **Worker 2 (`opus`, high, `app/.../ui/components/`):** ✅ Completed thicker floating hairline capsule dock (`MinimalBottomBar.kt`: `68.dp`, `28.dp` radius, `20.dp` glyphs, animated active pill) + compact `NashvilleHarmonyBar.kt` (aligned `progressionHistory` & `chord?.bassNoteName`).
- **Fix `caede4e`:** Switched `NashvilleHarmonyTracker(preferRelativeMajor = true)` to zero-arg constructor in `BassEarCaptureService` & `DecibelleAudioService`.
- **CI Run [`50775293023`](https://github.com/TawanaState/decibel/actions/runs/50775293023) (`caede4e`):** `success` in `2m40s` (`:core:dsp:test`, `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleRelease`).
- **Release Run [`50775873284`](https://github.com/TawanaState/decibel/actions/runs/50775873284) (`v0.2.0`):** `success` (`Build, Lint & Test in 1m34s` + `Publish GitHub Release in 12s`).
- **GitHub Release:** [`https://github.com/TawanaState/decibel/releases/tag/v0.2.0`](https://github.com/TawanaState/decibel/releases/tag/v0.2.0)
  - `app-release.apk`: `2,618,443 bytes` (~2.50 MiB, R8 full mode, SHA-256 `b4c2d0c0e257ca44eb12523f13fa61ca4549f815ae196a709c3f1b7b78b96ca3`)
  - `app-debug.apk`: `29,642,900 bytes` (~28.3 MiB, SHA-256 `67cb991cb94e467416d1714622dc654ee7106f3b79c9b4081be8954a6f9b2a61`)
  - `SHA256SUMS.txt`: `162 bytes`

---

## Release `v0.2.1` — Per-Device Stereo L/R Balance & Slimmer Capsule Dock
**Status:** ✅ PUBLISHED — [`v0.2.1`](https://github.com/TawanaState/decibel/releases/tag/v0.2.1)
- Added pure-Kotlin `ChannelBalanceMath.kt` + `ChannelBalanceMathTest.kt` (`±12 dB` attenuate-only stereo L/R balance so neither channel ever exceeds `preGainDb` / ear-safety cap).
- Added backward-compatible `DspProfile.channelBalanceDb: Float = 0f` (saved per output device) and `NaN`/range sanitization in `DecibelleStateHolder`.
- Wired true hardware per-channel input gain in `DynamicsEngineController` (`setInputGainByChannelIndex` on `Config.Builder`, `setInputGainbyChannel` on live `DynamicsProcessing` instance; centered during matched A/B bypass).
- Placed `STEREO BALANCE (PER DEVICE)` fader at the top of `DynamicsScreen` + clickable `BAL` telemetry chip on `ConsoleScreen`.
- Trimmed `MinimalBottomBar` floating capsule dock by ~10% (`68.dp -> 60.dp`, radii `24.dp/18.dp`, padding `6.dp/8.dp` outer and `7.dp/5.dp` inner, `19.dp` glyphs).
- Bumped `versionCode = 3`, `versionName = "0.2.1"`.
- Local ARM64 pure-JVM `:core:dsp:test`: **87/87 passed** (`BUILD SUCCESSFUL in 3s`).
- CI Run [`50779429742`](https://github.com/TawanaState/decibel/actions/runs/50779429742) (`70d8816`): `success` in `2m31s`.
- Release Run [`50779971302`](https://github.com/TawanaState/decibel/actions/runs/50779971302) (`v0.2.1`): `success` (`Build, Lint & Test in 53s` + `Publish GitHub Release in 8s`).
- **GitHub Release:** [`https://github.com/TawanaState/decibel/releases/tag/v0.2.1`](https://github.com/TawanaState/decibel/releases/tag/v0.2.1)
  - `app-release.apk`: `2,618,443 bytes` (~2.50 MiB, R8 full mode, SHA-256 `a802426ae047c681b43e0073b891c4927a80f465d2f73c52de7dc7c776dafad7`)
  - `app-debug.apk`: `29,659,284 bytes` (~28.3 MiB, SHA-256 `d1abd5a433f3dfb37408e793a8c50da81e23533dabe25e8672b82edabfe89fb0`)
  - `SHA256SUMS.txt`: `162 bytes`
- **Antigravity Executor (concurrent):** Completed `versionCode=2`/`versionName="0.2.0"`, `BassEarCaptureService.kt` (API 29+ `mediaProjection` FGS + `AudioPlaybackCaptureConfiguration` + `MediaProjection.Callback`), `AndroidManifest.xml`, `strings.xml`, `ProfileRepository.kt`, `DecibelleStateHolder.kt` (`harmonyEnabled`, `nashvilleRelativeMajor`, `harmonySnapshot`, `isBassEarRunning`, key lock/cycle), Tier 1 passive FFT hook in `VisualizerPipeline.kt` + `DecibelleAudioService.kt`, `ConsoleScreen.kt` (`-6..+24 dB` Bass fader + `NashvilleHarmonyBar`), `LabScreen.kt` (`Clean Bass Punch`, `Nashville Harmony` settings, **Tawananyasha Mukoriwo** credits & GitHub links), `DecibelleRoot.kt` (`MediaProjectionManager` launcher), `StateHolderTest.kt`, `docs/dsp-math.md`, `docs/architecture.md`, and `README.md`.
- **Claude Code Worker A (`opus`, high):** ✅ **Completed** `core/dsp/` — 12 pure-Kotlin DSP modules + 7 JUnit test suites. Local ARM64 run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64 ./gradlew -PjvmOnly=true :core:dsp:test` -> **`BUILD SUCCESSFUL in 5s` — 66/66 tests passed (0 failures, 0 errors, 0 skipped)**, zero `android.*` imports verified.
  - `AutoEqParserTest`: 8 · `BiquadCurveFitterTest`: 12 · `CalibrationSignalMathTest`: 9 · `DspSmokeTest`: 4 · `EarSafetyGuardTest`: 9 · `FftSpectrumProcessorTest`: 12 · `TiltAndIso226Test`: 12.
- **Claude Code Worker B (`opus`, high):** ✅ **Completed** `app/.../audio/` (9 files: `DumpSessionParser.kt`, `ShizukuDumpHelper.kt`, `DynamicsEngineController.kt`, `AudioSessionTracker.kt`, `DecibelleNotificationListener.kt`, `OutputRouteMonitor.kt`, `VisualizerPipeline.kt`, `CalibrationAudioPlayer.kt`, `DecibelleAudioService.kt`) + `DumpSessionParserTest.kt` (11 test cases). Zero legacy Effect APIs, zero `Shizuku.newProcess`, zero mutable `PendingIntent`s.
- **Claude Code Worker C (`opus`, high):** ✅ **Completed** `app/.../ui/components/` — `EqRtaCanvas.kt` (zero-alloc `Path` reuse, draw-phase-only `RtaFrame` read for 0 recompositions/sec, cached `TextMeasurer` labels, 128-point pre-sampled EQ curve, 44dp node drag target, floating node readout pill, LP/HP pinned at 0 dB, limiter LED), `TactileFader.kt` (calibrated ticks, 1.8% magnetic detent snap + haptic, danger zone tint, TalkBack semantics), `PrecisionHeader.kt`, `MinimalBottomBar.kt`, and `PrecisionGlyphs.kt` (zero `material-icons-extended` bloat).
- **Antigravity Executor (concurrent):** Completed `ProfileRepository.kt`, `DecibelleStateHolder.kt`, `DecibelleTileService.kt`, `DecibelleApp.kt`, `AndroidManifest.xml`, `ConsoleScreen.kt` (with smart log-gap `+NODE` placement), `DynamicsScreen.kt`, `ProfilesScreen.kt`, `LabScreen.kt`, `DecibelleRoot.kt`, `MainActivity.kt`, `values-night/themes.xml`, system-bar icon tinting in `Theme.kt`, `ProfileSerializationTest.kt`, `StateHolderTest.kt`, and `README.md`.
- Installed OpenJDK `21.0.13.1` (`arm64`) at `/usr/lib/jvm/java-21-openjdk-arm64`.
- Bootstrapped official Gradle `8.13` wrapper (`gradlew`, `gradle-wrapper.jar`, `gradle-wrapper.properties`) and deleted temporary bootstrap directory.
- Verified local pure-JVM ARM64 smoke test: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64 ./gradlew -PjvmOnly=true :core:dsp:test` -> `BUILD SUCCESSFUL in 26s`.
- Created root Gradle setup with conditional `jvmOnly=true` flag so ARM64 hosts run `:core:dsp:test` without requiring Android SDK.
- Designed minimalist **"Parametric Crest"** adaptive icon (`ic_launcher_background/foreground/monochrome.xml`, `ic_stat_decibelle.xml`, `ic_tile_decibelle.xml`, and master `docs/assets/decibelle-icon.svg`).
- Implemented dual signature theme system: **Retro-Sonic Linen** (`#FBF9F6` / `#3716AF`) and **Matte Studio Dark** (`#0E0F12` / `#8E7BFF`) + **System Auto**, with tabular monospace readouts (`tnum`).
- Added `.github/workflows/android-apk.yml` building debug + R8-minified release APKs with 7-day artifact retention and automated tag-based GitHub Releases (`v*`).
- Created full `/docs/` documentation suite (`architecture.md`, `dsp-math.md`, `low-end-optimization.md`, `brand-and-icon.md`, `shizuku-adb-guide.md`).
