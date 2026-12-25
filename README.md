# Calendar To Alarm (Android)

An Android application written in **Kotlin** and **Jetpack Compose** that reads upcoming events from the device's Google Calendar and schedules corresponding alarms in the native Android Clock application across **6-month (180-day) or 1-year (365-day)** horizons.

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
   AlarmScheduler ◄───── MainActivity (1-by-1 Review Wizard & Series-Level Recurrence Batching)
         │
         ├─ [Handoff > 30 days away] ───────► Stored in AlarmStore (Promoted into OS as horizon nears)
         │
         ├─ [Handoff <= 30 days away] ──────► AlarmManager.setExactAndAllowWhileIdle (Max 100 OS alarms)
         │                                           │
         │                                           ▼ (At triggerAtMillis - 2 hours)
         └─ [Handoff <= 2h & user review] ──► ClockHandoffActivity
                                                     │
                                                     ▼
                                      AlarmClock.ACTION_SET_ALARM
                                      (Native Android Clock App)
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
4. **Deferred Native Clock Handoff**:
   - Events > 2 hours away are held in `AlarmManager` so lead times and descriptions remain fully editable.
   - At 2 hours before the alarm, the alarm is handed off to Android's built-in Clock app via `AlarmClock.ACTION_SET_ALARM`.
5. **Active Reconciliation**:
   - Alarms for events deleted, rescheduled, or declined in Google Calendar are automatically canceled and removed.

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
