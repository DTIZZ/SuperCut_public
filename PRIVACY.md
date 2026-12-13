# Privacy

SuperCut works entirely on your device.

- **No network access.** The app does not request the `INTERNET` permission, and the
  `ACCESS_NETWORK_STATE` permission that Media3 would add is removed in the manifest.
- **No analytics, ads, crash reporting or accounts.**
- **What it reads:** only the videos you open, plus the other videos in the same folder
  (for Previous/Next navigation) via the folder grant, `MediaStore` (`READ_MEDIA_VIDEO`),
  or the file path you opened. Videos shared from other apps are only accepted as
  `content://` links.
- **What it writes:** the exported video, to the location you choose in the Export dialog.
  Temporary export files live in the app's cache and are deleted when an export finishes
  or is cancelled. When you replace a file, its original creation date is copied into the
  export (and, for gallery videos, the gallery's "date taken").
- **What it deletes:** only the original video, and only when you tap **Delete original**
  after *Save as new file* and confirm.
- **What it stores:** the current editing session (open file and cut list) in private
  `SharedPreferences`, so work survives the app being killed. Backups are disabled
  (`android:allowBackup="false"`).
