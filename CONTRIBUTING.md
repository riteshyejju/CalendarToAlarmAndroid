# Contributing to Calendar To Alarm (Android)

Thank you for your interest in contributing! This guide covers local setup, code conventions, testing, and submitting pull requests.

## Prerequisites

- **JDK 17**
- **Android SDK** with:
  - Compile / Target SDK: **API 34** (Android 14)
  - Minimum SDK: **API 26** (Android 8.0)
  - Build Tools: **34.0.0**
- Android Studio (optional) or command-line Gradle via the included `./gradlew` wrapper

## Local Setup

1. Fork the repository and clone your fork:
   ```bash
   git clone https://github.com/<your-username>/CalendarToAlarmAndroid.git
   cd CalendarToAlarmAndroid
   ```
2. Ensure `ANDROID_HOME` (or `local.properties` with `sdk.dir=...`) points to your Android SDK.
3. Verify the build and tests locally:
   ```bash
   ./gradlew assembleDebug testDebugUnitTest lintDebug
   ```

## Architecture & Code Organization

The app is organized into four packages under `app/src/main/java/com/example/calendartoalarm/`:

- `model/` — Pure domain models (`CalendarEventInstance`, `ScheduledAlarm`) and timing/formatting utilities (`AlarmTiming`). Keep this package free of Android UI/Context dependencies so it stays easily unit-testable on the JVM.
- `data/` — `CalendarRepository` (Android `CalendarContract.Instances`), `AlarmStore` (synchronized JSON storage + migrations), and `AutoScheduleEngine` (discovery, active reconciliation, rolling 30-day OS scheduling).
- `alarm/` — `AlarmScheduler` (`AlarmManager.setAlarmClock`), `AlarmRingingService` (foreground `mediaPlayback` service), `AlarmRingingActivity` (lockscreen full-screen Compose UI), `AlarmRingingState`, `AlarmReceiver`, `BootReceiver`, and `CalendarSyncWorker`.
- `ui/` — Jetpack Compose screens and components in `MainActivity.kt`.

## Coding Guidelines

- **Alarm reliability & OS limits:**
  - Respect the rolling 30-day horizon and `MAX_ACTIVE_OS_ALARMS` cap (100) so `AlarmManager` never approaches Android's 500-alarm per-UID limit.
  - Keep `AlarmStore` migrations backwards-compatible so existing installs upgrade without crashing or double-ringing.
  - Ensure every code path of `AlarmRingingService.onStartCommand` calls `ServiceCompat.startForeground(...)` immediately.
  - Keep `CHANNEL_ALARM_RINGING` silent (`setSound(null, null)`, `enableVibration(false)`) so audio and vibration are controlled solely via `USAGE_ALARM` in `AlarmRingingService`.
  - Always acquire wake locks with an explicit timeout.
- **Formatting & API level:**
  - Follow standard Kotlin and Jetpack Compose conventions.
  - Avoid redundant `Build.VERSION.SDK_INT >= Build.VERSION_CODES.O` guards (`minSdk` is 26).
- **No binaries in source branches:**
  - Do not commit `.apk`, `.aab`, or local keystore files to source branches or pull requests.

## Testing Checklist

Before opening a pull request, run:

```bash
./gradlew testDebugUnitTest lintDebug assembleRelease
```

- All JVM unit tests in `app/src/test/java/com/example/calendartoalarm/AlarmLogicTest.kt` must pass.
- `lintDebug` should have **0 errors**.
- For changes affecting ringing, permissions, or calendar sync, test on a physical Android device or emulator:
  - Tap **Test Ring** to verify audio, vibration, and Dismiss.
  - Verify scheduling, editing, cancelling, and snoozing (5m / 10m) an upcoming calendar event.
  - Verify Android 13+ notification permission and Android 14+ full-screen alert behavior.

## Submitting a Pull Request

1. Create a feature or fix branch from `main`:
   ```bash
   git checkout -b fix/short-description
   ```
2. Keep commits focused with clear, imperative commit messages.
3. Add or update unit tests in `AlarmLogicTest.kt` and update any affected `README.md` files.
4. Push your branch and open a pull request against `main`, describing:
   - What changed and why
   - How you tested it (Gradle checks and any device testing)
   - Screenshots or logs for UI or ringing changes

## Reporting Bugs & Feature Requests

Please open a GitHub issue with:
- Android version and device model
- App version (`versionName` / `versionCode`)
- Steps to reproduce, expected behavior, and actual behavior

## License

By contributing to this repository, you agree that your contributions will be licensed under the [MIT License](LICENSE).
