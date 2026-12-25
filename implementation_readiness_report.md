# Implementation Readiness Report (Round 2 Re-Audit)

**Target Document:** `CODING_INSTRUCTIONS.md` (Lines 1–1464)  
**Standard:** `implementation-readiness-standard.md`  
**Status:** Round 2 Complete  

---

## Reviewer Status

| Reviewer Lens | Status |
|---|---|
| `egm-implementation-readiness` (Pragmatic Tech Lead) | completed |
| `egm-codebase-details` (Codebase Technical Auditor) | not run (timed out after retry) |
| `egm-style` (Technical Copy Editor) | completed (previous round) |

---

## Resolution Verification of Prior Findings

All previous **Blockers** have been verified as resolved in `CODING_INSTRUCTIONS.md`:
* ✅ **Root Build Scripts**: Defined in full (`settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`).
* ✅ **Phasing & Checkpoints**: Structured into a 4-phase table with explicit scope, files, and exit criteria.
* ✅ **Test Suite**: Added unit test dependencies and `AlarmLogicTest.kt`.
* ✅ **False Lockscreen Alarm**: Replaced `setAlarmClock` with `setExactAndAllowWhileIdle` for internal 2-hour handoff wakeups.
* ✅ **Expiration Pruning**: Implemented `pruneExpiredAlarms` in `AlarmStore` and `AutoScheduleEngine`.
* ✅ **SQL NULL Handling**: Handled nullability in `CalendarRepository` selection strings.
* ✅ **Storage Concurrency**: Applied synchronized locking in `AlarmStore`.
* ✅ **Integer Hash Overflow**: Bitmasked `alarmId` with `0x7FFFFFFF`.

---

## Prioritized Findings (Round 2)

### 🔴 Blockers
None.

---

### 🟡 Major Findings

#### 1. Background Activity Start (BAL) Restriction Drops Clock Handoff When Device Is Unlocked
* **Affected Scope:** `alarm/AlarmScheduler.kt` (Lines 569–580), `alarm/AlarmReceiver.kt` (Lines 744–797), `alarm/ClockHandoffActivity.kt` (Lines 665–717)
* **Discrepancy:** `AlarmScheduler` registers `PendingIntent.getBroadcast` for internal handoff wakeups. When fired, `AlarmReceiver` attempts to start `ClockHandoffActivity` via `context.startActivity()` and posts a notification with `setFullScreenIntent`. On Android 10+ (API 29–34), when the device screen is **on and unlocked**, Android blocks background activity starts from BroadcastReceivers (`BAL_BLOCK`). Furthermore, when unlocked, `setFullScreenIntent` does not launch the activity; it only displays a heads-up notification banner. If the user does not tap this banner, `ClockHandoffActivity` never executes, `AlarmClock.ACTION_SET_ALARM` is never fired, and the alarm is silently dropped.
* **Remediation:** Schedule the exact handoff wakeup using `PendingIntent.getActivity` targeting `ClockHandoffActivity` directly rather than routing through `PendingIntent.getBroadcast` / `AlarmReceiver`. Android explicitly exempts `PendingIntent.getActivity` triggered by `AlarmManager` from background activity start restrictions across all Android versions.

#### 2. Orphaned Alarms When Calendar Events Are Deleted, Declined, or Rescheduled
* **Affected Scope:** `data/AutoScheduleEngine.kt` (Lines 848–889)
* **Discrepancy:** `AutoScheduleEngine.syncAndAutoScheduleDefaults()` currently iterates only over newly discovered events returned by `CalendarRepository.getUpcomingEventsNext7Days()`. If an upcoming calendar event within the 7-day window is cancelled, declined, rescheduled, or deleted in Google Calendar, its existing alarm remains in `AlarmStore` and its pending `AlarmManager` handoff is never cancelled. Alarms will ring for deleted calendar events, or duplicate alarms will ring for rescheduled events.
* **Remediation:** Add active reconciliation in `AutoScheduleEngine`: query active `instanceKey`s from `upcomingEvents`. Identify any stored alarm where `eventStartMillis <= now + 7 days`, `!alarm.pushedToSystemClock`, and `alarm.instanceKey !in activeInstanceKeys`. For each orphaned alarm, call `scheduler.cancelPendingHandoff(alarm.alarmId)` and `store.removeAlarmById(alarm.alarmId)`.

#### 3. Stale UI State in `MainActivity` Following Immediate Clock Handoff
* **Affected Scope:** `ui/MainActivity.kt` (Lines 1021–1063, 1200–1205)
* **Discrepancy:** When a user saves an alarm in the review card that is within 2 hours of trigger time, `alarmScheduler.scheduleOrHandoff` launches `ClockHandoffActivity` asynchronously and immediately calls `scheduledAlarms = alarmStore.getAlarms()`. Because `startActivity` is asynchronous, `ClockHandoffActivity` has not yet called `store.markPushedToSystemClock(alarmId)`. When focus returns to `MainActivity`, `MainActivity` has no `onResume` hook to refresh its state. The row continues to display "Reviewed (20m before)" instead of "Sent to Clock App".
* **Remediation:** Add an `onResume` lifecycle observer in `MainActivity` that refreshes `scheduledAlarms = alarmStore.getAlarms()` and `reviewQueue = alarmStore.getAlarms().filter { !it.isReviewedByUser }` whenever the activity regains foreground focus.

#### 4. Missing Existence and Cancellation Guard in `ClockHandoffActivity`
* **Affected Scope:** `alarm/ClockHandoffActivity.kt` (Lines 683–703)
* **Discrepancy:** `ClockHandoffActivity.onCreate` reads parameters directly from intent extras and invokes `AlarmClock.ACTION_SET_ALARM` without verifying whether the alarm still exists in `AlarmStore` or has already been pushed (`pushedToSystemClock == true`). If a user cancels or skips an alarm while a handoff intent is pending, or if an intent is delivered multiple times, `ClockHandoffActivity` will still register the cancelled alarm into the Android Clock app.
* **Remediation:** In `ClockHandoffActivity.onCreate`, look up the alarm via `store.getAlarms().find { it.alarmId == alarmId }`. If the alarm is `null` (cancelled/skipped) or already marked `pushedToSystemClock`, call `finish()` and return without dispatching `AlarmClock.ACTION_SET_ALARM`.

---

### 🔵 Nits

#### 5. Missing Gradle Wrapper Specification
* **Affected Scope:** Section 2 & 4
* **Guidance:** Document generation of Gradle wrapper with Gradle 8.7 (`gradle wrapper --gradle-version 8.7`) for AGP 8.4.2 compatibility.

#### 6. API 26 Lockscreen Window Flags in `ClockHandoffActivity`
* **Affected Scope:** `alarm/ClockHandoffActivity.kt` (Lines 678–681)
* **Guidance:** Add fallback for API 26: `@Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)`.

#### 7. Test Coverage for `AlarmStore` JSON Persistence
* **Affected Scope:** `test/java/com/example/calendartoalarm/AlarmLogicTest.kt`
* **Guidance:** Add unit tests verifying `AlarmStore` serialization, deserialization, and pruning logic using `org.json`.
