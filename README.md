# SuperCut

An offline Android video cutter. Open a video, mark the parts you don't want, and export the
rest — fast lossless stream-copy or frame-accurate re-encode. No internet permission, no
analytics, no accounts.

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

- **Package:** `com.supercut.app` · **Version:** 1.1.1
- **Requires:** Android 10+ (`minSdk 29`, `targetSdk 35`); tuned for Samsung Galaxy
  flagships on One UI 7+ / Android 15+.
- **Time model:** microseconds everywhere, half-open intervals `[startUs, endUs)`.

## Features

- **Multiple cuts per video.** Tap **Cut start**, move the playhead, tap **Cut end**. Each cut
  shows as a chip — tap it to jump there, tap ✕ to remove it. Undo/redo is supported.
- **Preview the result.** Playback skips over cut ranges.
- **Two export modes.**
  - *Fast* — stream copy (no re-encode); the start of each kept segment snaps forward to the
    nearest keyframe.
  - *Precise* — frame-accurate re-encode with Media3 Transformer.
- **Export choices.** Save as `<name>_edited.mp4` next to the original, replace the original
  (MP4/M4V), or pick a name and location. The editor then reopens the exported file so you
  can keep cutting.
- **Previous / Next video** in the same folder, with a prompt if you have unsaved cuts.
- **Exports survive backgrounding** via a `mediaProcessing` foreground service with progress
  and cancel.
- **Session restore** after the app is killed.

See [CHANGELOG.md](CHANGELOG.md) for release history and [PRIVACY.md](PRIVACY.md) for exactly
what the app reads and writes.

## Building

Requirements: JDK 17 (the JBR bundled with Android Studio works) and the Android SDK with
platform 35. Create `local.properties` with `sdk.dir=/path/to/Android/Sdk` if Android Studio
hasn't already.

```sh
./gradlew test               # JVM unit tests
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # app/build/outputs/apk/release/app-release.apk
```

On Windows use `gradlew.bat`.

### Signing release builds

Release signing is read from environment variables, or from a gitignored
`keystore.properties` in the project root (copy [keystore.properties.example](keystore.properties.example)):

| Env variable | `keystore.properties` key | Default |
|---|---|---|
| `SUPERCUT_STORE_FILE` | `storeFile` | `keystore/supercut.jks` |
| `SUPERCUT_STORE_PASSWORD` | `storePassword` | — |
| `SUPERCUT_KEY_ALIAS` | `keyAlias` | `supercut` |
| `SUPERCUT_KEY_PASSWORD` | `keyPassword` | — |

Create your own key with:

```sh
keytool -genkeypair -v -keystore keystore/supercut.jks -alias supercut   -keyalg RSA -keysize 4096 -validity 10000
```

If no keystore or credentials are found, the release build is signed with the **debug key**
(a Gradle warning says so) so the APK still installs — don't distribute that APK.
`keystore/verify_keystore.sh` prints the key's certificate details.

### Installing

```sh
adb install -r app/build/outputs/apk/release/app-release.apk
```

An APK signed with one key can't update an install signed with a different key; uninstall
first if you switch keys.

## Architecture

- `edl/`: Pure Kotlin microsecond interval math (`TimeRangeUs`), normalized `EdlState`, and immutable undo/redo (`EdlHistory`).
- `media/`:
  - `VideoMetadataReader`: Defensive `MediaExtractor` + `MediaMetadataRetriever` metadata extraction.
  - `DirectoryPlaylist` & `VideoDirectoryScanner`: Directory sibling discovery and Next/Previous navigation across `DocumentsContract` tree URIs, `MediaStore.Video.Media` buckets, and `file://` directories with natural filename sorting and graceful fallback on restricted grants (Knox / Secure Folder).
  - `PlayerController`: Single Media3 `ExoPlayer` wrapper with ~20/sec scrub throttling (`CLOSEST_SYNC` while dragging, `EXACT` on release).
- `timeline/`: Pure px↔µs `TimelineMath` and byte-bounded `ThumbnailLoader`.
- `export/`:
  - `FastCutEngine`: Stream-copy remuxing preserving Fast Mode invariants (forward sync-frame snap, exact segment end, audio aligned to snapped video start, natural decode order preserved).
  - `PreciseCutEngine`: Media3 `Transformer` frame-accurate re-encode.
  - `VideoExportManager`: App-cache temp file → independent `MediaExtractor` validation → SAF destination write (cancellation deletes temp file without touching destination).
  - `ExportTarget` / `ExportDestinationResolver`: the Export dialog offers **Save as new file** (`<name>_edited.mp4` created in the source folder via the granted tree, MediaStore, or the filesystem; falls back to the system picker when the folder is not writable), **Replace existing file** (MP4 sources only; MediaStore files ask for system write consent), or **Choose name and location**. After a successful export the editor reopens the result so cutting can continue.
  - `ExportForegroundService`: `mediaProcessing` foreground service with progress notification and cancel action.
- `session/`: Pure Kotlin `SessionCodec` and `SharedPreferences`-backed `SessionStore` for process-death restoration.
- `ui/`: Single `EditorViewModel` + immutable `EditorUiState` + Compose `EditorScreen` with `WindowInsets.safeDrawing`, 1.5×/2.0× font-scale wrapping, and Next/Previous directory navigation controls with unsaved-cuts confirmation.
## Verification

- **JVM Unit Tests (`./gradlew test`):** Passed (**28 / 28** tests across `EdlStateTest` [6], `ExportNamingTest` [3], `DirectoryPlaylistTest` [3], `SessionCodecTest` [2], `TimelineMathTest` [3], and `EditorViewModelTest` [11]; 0 failed, 0 skipped).
- **Instrumented Test Compilation (`./gradlew compileDebugAndroidTestKotlin`):** Passed (`TestVideoFactory`, `BFrameRemuxTest`, `VideoDirectoryScannerTest`, `EditorScreenTest`).
- **Release Build (`./gradlew assembleRelease`):** Passed with R8 minification (`isMinifyEnabled = true`, `isShrinkResources = true`) and `lintVitalRelease`; when release keystore credentials are not provided (`SUPERCUT_*` environment variables or `keystore.properties`), the APK is signed with the **debug key** so it stays installable — not for distribution.
- **Not yet verified (requires physical device / emulator):**
  - `./gradlew connectedDebugAndroidTest` (`adb devices` returned no attached device/emulator).
  - Physical Samsung Galaxy S23/S24/S25+ (One UI 7+ / Android 15+) verification of vendor hardware codecs (`c2.exynos.*` / `c2.qti.*`), `mediaProcessing` foreground service behavior under One UI background limits, 120Hz LTPO scrubbing recomposition counts, and `adb logcat -b main -b system | grep -iE "MediaMuxer|MPEG4Writer|CCodec|c2\."`.
  - Release APK signing verification via `apksigner verify --print-certs -v app/build/outputs/apk/release/app-release.apk`.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md). Security issues: [SECURITY.md](SECURITY.md).

## License

[MIT](LICENSE). Built on AndroidX, Jetpack Compose and Media3 (Apache-2.0).
