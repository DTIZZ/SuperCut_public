# Changelog

## 1.1.1 — 2026-11-13

- Cutting controls renamed to **Cut start** and **Cut end** so the two-step flow is clear.
- Hint line under the controls says what to do next and how many cuts have been made.
- Each cut is listed as a chip: tap to jump to it, tap ✕ to remove just that cut.

## 1.1.0 — 2026-11-13

- Export dialog with three choices:
  - **Save as new file** — writes `<name>_edited.mp4` in the same folder (falls back to the
    system picker when the folder can't be written directly).
  - **Replace existing file** — overwrites the open file (MP4/M4V sources only; gallery files
    show Android's own permission prompt first).
  - **Choose name and location…** — system picker, prefilled with the `_edited` name.
- After an export the editor reopens the saved file, so further cuts and exports can be made
  without leaving the editor.
- Playback skips over cut ranges, previewing the result.
- Cancel is disabled during the final write; if replacing the original fails partway, the
  finished export is rescued to `Movies/SuperCut/`.

## 1.0.0 — 2026-11-13

- Renamed from QuickCut to SuperCut (application ID `com.supercut.app`).
- Release builds are signed with the SuperCut key, falling back to the debug key when the
  keystore is unavailable, so the APK is always installable.

## Known issues

- Not yet tested on a physical device.
- `lintDebug` reports three errors that predate 1.0.0 (two in `FastCutEngine.kt`, one in the
  manifest); they do not affect the release build.
