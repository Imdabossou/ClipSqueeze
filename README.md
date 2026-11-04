# <img src="docs/icon.png" width="36" align="top" alt=""> ClipSqueeze

Compress videos on your Android phone so they're small enough to send. Set a size limit or pick a quality and see how small the result will be.

Everything happens on your phone. There's no account, no ads and no upload, and the app doesn't have the internet permission. Your originals are never changed.

<p>
  <img src="docs/screenshots/setup-light.png" width="216" alt="Choosing a 10 MB limit for two videos in the light theme">
  <img src="docs/screenshots/setup-dark.png" width="216" alt="The same screen in the dark theme">
  <img src="docs/screenshots/progress-dark.png" width="216" alt="Compression progress on a film-strip bar">
  <img src="docs/screenshots/result-dark.png" width="216" alt="Finished videos with before and after sizes">
</p>

## What it does

- **Fit a size:** 10, 25, 50, 100 or 250 MB, or any limit you type. If the first attempt goes over, it tries again, lowering the resolution if needed. It warns you if the file still doesn't fit.
- **Pick a quality:** Smaller, Balanced or Sharper.
- **Several videos at once:** choose up to 50, or share them from another app with **Compress with ClipSqueeze**.
- **Keeps working in the background:** leave the app and follow progress in a notification.
- **More options:** resolution, frame rate, removing the sound, and the format: H.264, H.265, or AV1 on phones with a hardware AV1 encoder.
- **No pointless files:** if the result wouldn't be smaller than the original, it isn't saved.
- **Easy to use one-handed:** the main button and the controls you use most sit at the bottom of the screen, and they stay put.
- **Matches your phone:** uses your wallpaper colours and system font on Android 12 and newer, and supports themed icons. Light and dark follow your system, or choose one yourself.

Compressed videos are saved to `Movies/ClipSqueeze`.

## Good to know

- HDR videos are converted to standard colour so they play everywhere.
- Compression uses your phone's own video encoders, so speed and the smallest possible size vary by phone.
- The system photo picker hides real file names, so videos chosen that way are named from their ID, like `Video-19-squeezed.mp4`.

## Install

Requires Android 10 or newer. ClipSqueeze isn't on any app store yet, so build it yourself with the steps below.

## Build

You need JDK 21 and the Android SDK with platform 37.

```sh
./gradlew :app:testDebugUnitTest   # unit tests
./gradlew :app:assembleRelease     # app/build/outputs/apk/release/
```

Release builds use the debug key unless you add a `keystore.properties` file with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`.

Built with Kotlin, Jetpack Compose and [Media3 Transformer](https://developer.android.com/media/media3/transformer).

## Licence

ClipSqueeze is free software under the [GNU GPL v3 or later](LICENSE). You can use, change and share it, and anything you distribute based on it must stay open source too.
