# AGENTS.md

Android video compressor. Kotlin, Jetpack Compose, Media3 Transformer. Package `uk.jimtec.clipsqueeze`, minSdk 29, targetSdk 36, compileSdk 37.

## Commands

- Unit tests: `./gradlew :app:testDebugUnitTest`
- Build: `./gradlew :app:assembleDebug`
- Build steps and signing: see [BUILDING.md](BUILDING.md)

## Conventions

- Branches: work on `development`; `main` only gets tested changes.
- UI: the main action sits in one bottom slot, the controls used most are near the bottom, and nothing jumps around during a compression run. More options live in a bottom sheet.
- Colours: Material You dynamic colour, system font and themed icon. No fixed brand palette. Light and dark follow the system with a saved override.
- No internet permission. Don't add one.
- Keep README.md short (what it is, screenshots, download). Build and technical detail goes in BUILDING.md.

## Traps

- Don't use `ServiceCompat.startForeground`. It masks the service type with 0x40000FFF, so `mediaProcessing` (0x2000) becomes 0 and the app crashes on Android 16. Call the platform API directly.
- Media3's encoder fallback silently shrinks the video to fit encoder limits. Check `isSizeSupported` first and fall back to H.264 with a note to the user.
- MP4 overhead is a few percent of small files, and some H.264 encoders have a quality floor (same output at different bitrates). That's why the planner only uses 92% of the limit and drops resolution on later passes.
- Don't write exports to the cache folder. Android empties it when storage runs low, even while a video is being written.
- AV1 is hardware-only: its option only appears when a hardware AV1 encoder exists.

## Testing on an emulator

- Drive the UI with `adb shell uiautomator dump` and `adb shell input tap`.
- Share intents sent with `am start` fail with "has no access" because the shell can't grant media URIs. Test share-in by sharing from another app and choosing "Compress with ClipSqueeze".
- Emulators can't check HDR tone-mapping, hardware encoders, real speed or screen-off encoding. Those need a real phone.
