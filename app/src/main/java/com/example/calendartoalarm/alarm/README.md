# Alarm Package (`com.example.calendartoalarm.alarm`)

## Purpose
Coordinates exact timing and deferred execution between Android's `AlarmManager` and the built-in system Clock application (`AlarmClock.ACTION_SET_ALARM`), alongside WorkManager background sync and rolling horizon enforcement.

## Files
* [`AlarmScheduler.kt`](AlarmScheduler.kt):
  * Schedules exact wakeups via `AlarmManager.setExactAndAllowWhileIdle` at `triggerAtMillis - 2 hours`.
  * Enforces the 30-day rolling OS horizon (`isWithinActiveOsHorizon`) to prevent hitting Android's 500-alarm per-UID limit.
  * Builds direct `PendingIntent.getActivity` targeting `ClockHandoffActivity` to bypass Android 10–14 background activity start restrictions.
  * Provides `cancelPendingHandoffs` for batch cancellations.
* [`ClockHandoffActivity.kt`](ClockHandoffActivity.kt):
  * Translucent activity that verifies the alarm is active and not already pushed before dispatching `AlarmClock.ACTION_SET_ALARM`.
  * Handles lockscreen display permissions (`setShowWhenLocked`, `setTurnScreenOn`) and cancels notification upon completion.
* [`AlarmReceiver.kt`](AlarmReceiver.kt):
  * Handles `ACTION_BOOT_COMPLETED` to reschedule active `AlarmManager` handoffs after device reboots.
  * Supports broadcast handoff fallback (`ACTION_HANDOFF_TO_CLOCK`).
* [`CalendarSyncWorker.kt`](CalendarSyncWorker.kt):
  * Periodic `CoroutineWorker` running at 1-hour intervals via `WorkManager`.
  * Triggers immediate calendar sync and auto-schedules defaults across the user's selected lookahead horizon.
