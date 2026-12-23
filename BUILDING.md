# Building ClipSqueeze

## Requirements

- JDK 21
- Android SDK with platform 37 (the Compose BOM needs compileSdk 37)

## Commands

```sh
./gradlew :app:testDebugUnitTest   # unit tests
./gradlew :app:assembleDebug       # debug APK
./gradlew :app:assembleRelease     # release APK in app/build/outputs/apk/release/
```

## Signing

Release builds use the debug key unless a `keystore.properties` file exists in the project root with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Switching an installed copy from the debug key to a real key means uninstalling it first.

## How it works

Built with Kotlin, Jetpack Compose and [Media3 Transformer](https://developer.android.com/media/media3/transformer).

- `Planner.kt` works out the bitrate and resolution for a size limit or quality
- `Compressor.kt` runs the Media3 encode
- `CompressionService.kt` is the foreground service that keeps encoding in the background
- `CompressionQueue.kt` handles several videos in a row
- `ui/` holds the Compose screens

## Details worth knowing

- **Size limits:** if the first attempt goes over the limit, the app tries again and lowers the resolution if needed. It warns you if the file still doesn't fit. A video that already fits is left alone, unless you asked for a change such as no sound, a lower resolution or a lower frame rate. Results that wouldn't be smaller than the original aren't saved.
- **Formats:** H.264 (default), H.265, and AV1 when the phone has a hardware AV1 encoder. If the chosen encoder can't handle the video size, the app switches to H.264 and says so.
- **HDR** videos are tone-mapped to standard colour so they play everywhere.
- **File names:** the system photo picker hides real names, so those videos are named from their ID, like `Video-19-squeezed.mp4`.
- Speed and the smallest possible size depend on the phone's own encoders.
