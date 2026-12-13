# SuperCut

An offline Android video cutter. Open a video, mark the parts you don't want, and export the
rest — fast lossless stream-copy or frame-accurate re-encode. No internet permission, no
analytics, no accounts.

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

- **Package:** `com.supercut.app` · **Version:** 1.3.0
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
- **Delete the original** after *Save as new file*, with a confirmation (and Android's own
  prompt for gallery videos).
- **Replace keeps the original's date**, so a replaced video stays in its place in the gallery.
- **File sizes.** The editor shows the open file's size, an estimate of the export size in
  Fast mode, and the size change after an export.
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
  - `PlayerController`: the `PlayerBridge` implementation; a single Media3 `ExoPlayer` owned by the ViewModel (survives screen recreation), with ~20/sec scrub throttling (`CLOSEST_SYNC` while dragging, `EXACT` on release).
  - `VideoUris` / `SafeFileName`: shared URI classification (file, MediaStore, Media/Files documents) and cleaning of untrusted display names.
- `timeline/`: Pure px↔µs `TimelineMath`.
- `export/`:
  - `FastCutEngine`: Stream-copy remuxing preserving Fast Mode invariants (forward sync-frame snap, exact segment end, audio aligned to snapped video start, natural decode order preserved).
  - `PreciseCutEngine`: Media3 `Transformer` frame-accurate re-encode.
  - `VideoExportManager`: App-cache temp file → independent `MediaExtractor` validation (readable video; audio kept, all tracks when replacing) → truncating, synced, size-checked destination write; when replacing, `Mp4Timestamps` carries the original's creation date into the export (cancellation deletes temp file without touching destination).
  - `ExportTarget` / `ExportDestinationResolver`: the Export dialog offers **Save as new file** (`<name>_edited.mp4` created in the source folder via the granted tree, MediaStore, or the filesystem; falls back to the system picker when the folder is not writable), **Replace existing file** (MP4 sources only; MediaStore files ask for system write consent), or **Choose name and location**. After a successful export the editor reopens the result so cutting can continue. After a save to a new file, a **Delete original** button (with confirmation, and the system delete prompt for MediaStore videos) can remove the source.
  - `DefaultExportCoordinator`: settles the destination (asking for write consent through the app-wide `ConsentGate`), runs the export under the foreground service, then publishes or cleans up.
  - `ExportForegroundService`: `mediaProcessing` foreground service with progress notification and cancel action.
- `session/`: Pure Kotlin `SessionCodec` and `SharedPreferences`-backed `SessionStore` for process-death restoration.
- `ui/`: Single `EditorViewModel` + immutable `EditorUiState` + Compose `EditorScreen` with `WindowInsets.safeDrawing`, 1.5×/2.0× font-scale wrapping, and Next/Previous directory navigation controls with unsaved-cuts confirmation.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md). Security issues: [SECURITY.md](SECURITY.md).

## License

[MIT](LICENSE). Built on AndroidX, Jetpack Compose and Media3 (Apache-2.0).
