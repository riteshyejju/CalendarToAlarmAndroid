# Alarm Package (`com.example.calendartoalarm.alarm`)

## Purpose
Schedules exact alarms directly with Android's `AlarmManager.setAlarmClock` and handles ringing audio, vibration, lockscreen display, snooze, dismiss, and periodic background calendar sync.

## Files
* [`AlarmScheduler.kt`](AlarmScheduler.kt):
  * Registers upcoming alarms directly via `AlarmManager.setAlarmClock` (with `setAndAllowWhileIdle` fallback if exact alarms are disallowed).
  * Enforces the 30-day rolling OS horizon (`MAX_ACTIVE_OS_ALARMS = 100`) to avoid Android's 500-alarm per-UID limit.
  * Cancels both current trigger alarms and any legacy `ACTION_HANDOFF_TO_CLOCK` broadcasts from older versions.
* [`AlarmRingingState.kt`](AlarmRingingState.kt):
  * Holds an in-memory `StateFlow<ActiveRingingAlarm?>` shared between the ringing service, ringing screen, and main UI.
* [`AlarmRingingService.kt`](AlarmRingingService.kt):
  * Foreground service (`mediaPlayback`) playing looping audio on `USAGE_ALARM` with ringtone fallback, looping vibration, timed wake lock, auto-silence timeout (10m) with missed-alarm notifications, and Dismiss/Snooze actions.
* [`AlarmRingingActivity.kt`](AlarmRingingActivity.kt):
  * Full-screen lockscreen-capable Jetpack Compose alarm UI with prominent Dismiss and Snooze (5m / 10m) controls.
* [`AlarmReceiver.kt`](AlarmReceiver.kt):
  * Handles `ACTION_ALARM_TRIGGER`, `ACTION_DISMISS_ALARM`, and `ACTION_SNOOZE_ALARM` broadcasts, with a high-priority notification fallback if starting the foreground service throws.
* [`BootReceiver.kt`](BootReceiver.kt):
  * Reschedules active alarms on `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `TIME_SET`, `TIMEZONE_CHANGED`, and `SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`.
* [`CalendarSyncWorker.kt`](CalendarSyncWorker.kt):
  * Periodic `CoroutineWorker` running at 1-hour intervals via `WorkManager` to sync Google Calendar and reconcile alarms.
