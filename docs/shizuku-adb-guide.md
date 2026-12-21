# Power-User Session Discovery: Shizuku & ADB (`DUMP`)

Decibelle works **out of the box with zero ADB or Shizuku setup** for all players that broadcast standard Android audio effect session intents (`ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION`), as well as via the optional Notification Listener and Global Mix fallback.

Some media apps do not broadcast their session IDs. On non-rooted Android, granting `android.permission.DUMP` lets Decibelle inspect active audio session IDs cleanly via `dumpsys audio`.

## Option A — One-Time ADB Command (No Shizuku App Needed)

1. Enable **Developer options** and **USB debugging** on your Android device.
2. Connect your phone via USB and run:

```bash
# Release APK
adb shell pm grant dev.decibelle.app android.permission.DUMP

# Debug APK (side-by-side install)
adb shell pm grant dev.decibelle.app.debug android.permission.DUMP
```

3. Verify the grant:

```bash
adb shell dumpsys package dev.decibelle.app | grep DUMP
```

This grant persists across reboots until the app is uninstalled.

## Option B — Shizuku Status & Authorization (Optional)

1. Install and start **Shizuku** (using Wireless Debugging on Android 11+).
2. Open Decibelle → **Lab** tab → **Engine & Session Coverage**.
3. Tap **Auth Shizuku** and approve the prompt.
4. Decibelle uses strictly public Shizuku 13.x APIs (`pingBinder`, `isPreV11`, `checkSelfPermission`, `requestPermission`) and **never** invokes undocumented private `newProcess` APIs. Because of that, Shizuku authorization verifies availability/status honestly, while the one-time **ADB command above** is the direct, reliable way to grant `android.permission.DUMP`.

## Troubleshooting

- **Permission revoked after reinstall:** Re-run the `pm grant` command above.
- **OEM equalizer overriding Decibelle:** Disable Samsung Dolby Atmos / SoundAlive EQ (or other system EQ apps), then tap **Reclaim Engine** inside Lab.
- **Live RTA shows "Enable Live RTA":** Grant Microphone (`RECORD_AUDIO`) permission — Android requires it for `android.media.audiofx.Visualizer` even though Decibelle never records or transmits microphone audio. EQ/DSP works 100% without it.
