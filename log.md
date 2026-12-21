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
**Status:** Pushed — awaiting GitHub Actions CI
- Installed OpenJDK `21.0.13.1` (`arm64`) at `/usr/lib/jvm/java-21-openjdk-arm64`.
- Bootstrapped official Gradle `8.13` wrapper (`gradlew`, `gradle-wrapper.jar`, `gradle-wrapper.properties`) and deleted temporary bootstrap directory.
- Verified local pure-JVM ARM64 smoke test: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64 ./gradlew -PjvmOnly=true :core:dsp:test` -> `BUILD SUCCESSFUL in 26s`.
- Created root Gradle setup with conditional `jvmOnly=true` flag so ARM64 hosts run `:core:dsp:test` without requiring Android SDK.
- Designed minimalist **"Parametric Crest"** adaptive icon (`ic_launcher_background/foreground/monochrome.xml`, `ic_stat_decibelle.xml`, `ic_tile_decibelle.xml`, and master `docs/assets/decibelle-icon.svg`).
- Implemented dual signature theme system: **Retro-Sonic Linen** (`#FBF9F6` / `#3716AF`) and **Matte Studio Dark** (`#0E0F12` / `#8E7BFF`) + **System Auto**, with tabular monospace readouts (`tnum`).
- Added `.github/workflows/android-apk.yml` building debug + R8-minified release APKs with 7-day artifact retention and automated tag-based GitHub Releases (`v*`).
- Created full `/docs/` documentation suite (`architecture.md`, `dsp-math.md`, `low-end-optimization.md`, `brand-and-icon.md`, `shizuku-adb-guide.md`).
