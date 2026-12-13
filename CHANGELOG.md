# Changelog

## 1.3.0 — 2026-12-13

- **File size in the editor.** Under the timecode the editor shows the open file's size.
  With cuts in Fast mode it also shows roughly how big the export will be (the kept share
  of the file; Precise mode re-encodes, so no estimate is shown there).
- **Size change after export.** When the saved or replaced video opens, a line shows its
  size next to the original's, and how much smaller or larger it is (for example
  "Export: 50.0 MB → 40.0 MB, 10.0 MB smaller (-20%)"). For "Replace existing file" the
  original's size is taken before it is overwritten. The line goes away when another
  video is opened.
- Sizes use the same decimal units as the Files and Gallery apps, and are read from the
  open file itself, so a just-replaced file shows its new size straight away.

## 1.2.1 — 2026-12-12

- **"Replace existing file" keeps the original's date.** The exporters stamped the export
  time into the MP4, so a replaced video jumped to today in the gallery. The original's
  creation time is now copied into the export's movie, track and media headers (fixed-size
  fields only; nothing else in the file changes), the gallery's "date taken" is set back,
  and plain files get their old modified time. If the date can't be read, the video is
  still replaced, just with today's date as before.

## 1.2.0 — 2026-12-12

New
- **Delete original after "Save as new file".** Once the edited copy is saved and open in
  the editor, a **Delete original** button appears under "Saved as …", with a **Keep** button
  next to it. It asks for confirmation first, and for gallery videos Android shows its own
  "Allow SuperCut to delete?" prompt as well. The offer is only shown when the saved file is
  clearly a different file from the original (different name), and it goes away when you
  open another video. After deleting, Next / Previous no longer lists the original.

Safer "Replace existing file"
- **The original is never replaced by an export that lost its sound.** Before anything is
  overwritten, the result is checked against the original: if the original has audio, the
  result must have readable audio, and when replacing it must keep every audio track.
- **Fast (Copy) now keeps all audio tracks**, not only the first one (second language,
  commentary).
- **A Fast export that fails while finishing the file is reported as an error.** The error
  from writing the MP4 index used to be ignored.
- **The overwritten file is cut to exactly the new length, flushed to disk and its size
  checked.** On storage that doesn't support truncating writes, the end of a longer original
  could be left behind after the new video and damage the file.

## 1.1.2 — 2026-11-15

Fixes
- **Precise export works again.** It registered two cancel handlers on one coroutine, which
  the coroutines library rejects, so every Precise export failed as soon as it started.
- **Video keeps playing after a theme, language or window-size change.** The player and the
  export pipeline now belong to the ViewModel instead of the Activity, so a recreated screen
  no longer talks to a released player (and the old screen is no longer leaked).
- **Your session is restored after Android kills the app in the background.** Previously it
  was only restored on a fresh launch. A recreated screen also no longer re-opens the
  launching video and throws away your cuts.
- A cancel from the notification can no longer carry over and cancel the next export.
- **Opening a video SuperCut can't read no longer crashes the app.** The reader missed the
  `IOException` that Android throws for unreadable or damaged files; it now shows
  "Can't read this video…" instead.
- Fast-mode export now converts sample flags properly; an encrypted-sample flag was being
  passed to the muxer as "codec config".

Security
- Videos shared from other apps are only accepted as `content://` URIs; `file://` paths are
  refused.
- File names from other apps are cleaned before use (no `/`, `\`, control characters, `.`
  or `..`), so "Save as new file" can't be steered outside the source folder.
- Files in SuperCut's own private storage are never replaced or written next to.
- Temp exports left behind by a killed export are deleted on the next start.

Internal
- Export flow moved from `MainActivity` into `DefaultExportCoordinator`; the system write
  prompt goes through an app-wide `ConsentGate`.
- `PlayerController` implements `PlayerBridge` directly.
- Shared URI helpers (`VideoUris`, `SafeFileName`) replace three copies of the same code.
- Fast-mode video and audio copy loops share one function; ViewModel undo/redo and export
  endings share helpers; "can't cancel" is an explicit `ExportPhase`, not a 0.9 threshold.
- `EditorScreen` split into section composables; unused `ThumbnailLoader` removed.
- R8 now shrinks the app and Media3 (blanket `-keep` rules removed).
- 41 unit tests (was 28).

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
- Release builds are signed with the SuperCut release key.
