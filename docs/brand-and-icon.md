# Brand Identity & "Parametric Crest" Icon

## Visual Language: Precision Pocket Hardware

Decibelle looks and feels like a pocket industrial mastering instrument—inspired by calibrated analog test gear, tactile faders, and archival technical drafting sheets.

### Dual Signature Themes

| Token | Retro-Sonic Linen (Light) | Matte Studio Dark (Dark) |
| :--- | :--- | :--- |
| Canvas | `#FBF9F6` (Warm Linen) | `#0E0F12` (Matte Charcoal) |
| Surface | `#F3EFEA` | `#15171C` |
| Hairline Divider | `#E2DDD5` | `#282C35` |
| Primary Ink | `#171614` | `#F0F1F4` |
| Secondary Ink | `#635F59` | `#9CA3B0` |
| Primary Accent | `#3716AF` (Deep Violet-Blue) | `#8E7BFF` (Luminous Violet-Blue) |
| Peak / Limiter Alert | `#C2410C` | `#FF8A4C` |
| Safe / Ear-Guard OK | `#156947` | `#4ADE80` |

### Typography
- **UI Labels:** Clean geometric sans-serif (`FontFamily.SansSerif`) with restrained weights and subtle uppercase tracking on micro-headers.
- **Metrics (`dB`, `Hz`, `Q`, `ms`):** Tabular monospace (`FontFamily.Monospace`, `fontFeatureSettings = "tnum"`) so live readouts never shift horizontally.

### Strictly Avoided
- Glossy 3D knobs, drop shadows, blur effects, neon glow, purple/blue gradient soup, cramped multi-row toolbars, and decorative bloat.

## App Icon: Parametric Crest

![Decibelle Parametric Crest icon](assets/decibelle-icon.svg)

A single geometric mark built from three audio primitives:
1. **Calibrated `0 dB` datum hairline** — represents reference neutrality and measurement honesty.
2. **Symmetrical parametric bell curve** — evokes musical tone shaping and precision EQ control.
3. **Hollow apex crest node** — mirrors the exact draggable node handle inside the live EQ canvas.

### Asset Inventory

| Asset | Path | Purpose |
| :--- | :--- | :--- |
| Master SVG (Linen) | `docs/assets/decibelle-icon.svg` | README light theme, docs, crisp scaling at any size |
| Master SVG (Dark) | `docs/assets/decibelle-icon-dark.svg` | README dark theme (`<picture>`), dark presentations |
| Monochrome SVG Mark | `docs/assets/decibelle-mark-mono.svg` | Status bars, tiles, favicons, inline UI marks |
| Adaptive background | `app/src/main/res/drawable/ic_launcher_background.xml` | Warm Linen with subtle drafting micro-grid |
| Adaptive foreground | `app/src/main/res/drawable/ic_launcher_foreground.xml` | Deep Violet-Blue curve + crest node (66dp safe zone) |
| Monochrome themed | `app/src/main/res/drawable/ic_launcher_monochrome.xml` | Android 13+ Material You themed launcher icons |
| Notification icon | `app/src/main/res/drawable/ic_stat_decibelle.xml` | 24dp crisp white status-bar icon |
| Quick Settings tile | `app/src/main/res/drawable/ic_tile_decibelle.xml` | 24dp Quick Settings tile glyph |
