# Contributing

Issues and pull requests are welcome.

## Getting set up

1. Install Android Studio (or JDK 17 + the Android SDK with API 35).
2. Clone the repo and open it, or build from the command line (see [README](README.md#building)).
3. Run the unit tests before sending changes:

   ```sh
   ./gradlew test
   ```

   Instrumented tests need a device or emulator:

   ```sh
   ./gradlew connectedDebugAndroidTest
   ```

## Ground rules

- **Stay offline.** Don't add the `INTERNET` permission, analytics, or any network dependency.
- **Microseconds everywhere.** Times are `Long` microseconds with half-open ranges
  `[startUs, endUs)` — see `edl/TimeRangeUs.kt`.
- Keep pure logic (EDL math, timeline math, session codec) free of Android types so it stays
  JVM-testable, and add tests for it.
- Add a line to `CHANGELOG.md` for user-visible changes.
- Never commit keystores, `keystore.properties`, or `local.properties` (they are gitignored).

By contributing you agree that your contributions are licensed under the [MIT License](LICENSE).
