# Calendar To Alarm (Android)

An Android application written in **Kotlin** and **Jetpack Compose** that reads upcoming events from the device's Google Calendar and schedules exact alarms directly inside the app via `AlarmManager.setAlarmClock` across **6-month (180-day) or 1-year (365-day)** horizons.

Developed using the **Elephant-Goldfish Model (EGM)** specification-driven development workflow.

---

## Architecture Overview

```text
Google Calendar (Cloud)
         │
         ▼  (ContentResolver.requestSync / CalendarContract.Instances 180d/365d)
  CalendarRepository
         │
         ▼  (Discovers upcoming events across full 6-month or 1-year window)
 AutoScheduleEngine ────► AlarmStore (Full-Horizon SharedPreferences JSON, synchronized)
         │                       │
         ▼                       ▼
   AlarmScheduler ◄───── MainActivity (1-by-1 Review Wizard, Series Batching & Test Ring)
         │
         ├─ [Trigger > 30 days away] ──► Stored in AlarmStore (Auto-activated at 30d)
         │
         └─ [Trigger <= 30 days away] ─► AlarmManager.setAlarmClock (Max 100 OS alarms)
                                                 │
                                                 ▼ (At exact triggerAtMillis)
                                           AlarmReceiver
                                                 │
                                                 ▼
                                       AlarmRingingService (Audio + Vibration + Wake Lock)
                                                 │
                                                 ▼
                                       AlarmRingingActivity (Dismiss / Snooze 5m or 10m)
```

## Key Mechanisms
1. **Configurable 6-Month / 1-Year Lookahead Window**:
   - Queries `CalendarContract.Instances` across 180 or 365 days, expanding recurring RRULE definitions automatically.
   - FilterChip selector in UI allows instant switching between 6 months and 1 year.
2. **Two-Tier Storage & Rolling 30-Day OS Registration Horizon**:
   - Stores all alarms up to 1 year in `AlarmStore` so the full year is browsable and configurable.
   - Caps active OS registrations in `AlarmManager` at 100 within a rolling 30-day window, preventing `AlarmManagerService` from hitting Android's hard 500-alarm per-UID limit.
3. **Series-Level Recurrence Batching**:
   - Detects recurring events with multiple occurrences in the review queue.
   - "Apply to all N occurrences" checkbox allows saving or skipping an entire meeting series with a single tap.
4. **Built-In Exact Alarm Ringer**:
   - Schedules alarms for any future date directly inside Calendar To Alarm via `AlarmManager.setAlarmClock` without relying on the external Clock app's 24-hour intent limit.
   - Rings with looping `USAGE_ALARM` audio, vibration, lockscreen full-screen Dismiss / Snooze (5m / 10m) UI, notification controls, and 10-minute auto-silence with missed-alarm alerts.
5. **Active Reconciliation**:
   - Alarms for events deleted, rescheduled, or declined in Google Calendar are automatically canceled and removed (while active snoozes are preserved until they ring).

---

## Project Structure

```text
CalendarToAlarmAndroid/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── gradle/wrapper/gradle-wrapper.properties
├── CODING_INSTRUCTIONS.md               # Technical Specification (Sections 1-9)
├── implementation_readiness_report.md  # EGM Goldfish Review Report
├── 2026-11-08_DRIFT_REPORT.md          # EGM Drift Verification Report
└── app/
    ├── build.gradle.kts
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   └── java/com/example/calendartoalarm/
        │       ├── model/              # Domain entities, horizons, & ID/timing arithmetic
        │       ├── data/               # Calendar provider (180d/365d), storage, and auto-engine
        │       ├── alarm/              # AlarmManager scheduler, activity, and receiver
        │       └── ui/                 # Jetpack Compose UI, lookahead chips & series review wizard
        └── test/
            └── java/com/example/calendartoalarm/
                └── AlarmLogicTest.kt   # Unit tests for ID hashing, horizons, series, and JSON
```

---

## Build & Test Instructions

Prerequisites: Android SDK (API 34, Build Tools 34.0.0, JDK 17).

```bash
# Verify build
./gradlew assembleDebug

# Run unit tests
./gradlew testDebugUnitTest
```
