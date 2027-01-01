# Data Package (`com.example.calendartoalarm.data`)

## Purpose
Manages calendar event ingestion from Android's system `CalendarProvider` across 6-month or 1-year lookahead horizons, thread-safe JSON persistence with series-level batch actions, and background reconciliation.

## Files
* [`CalendarRepository.kt`](CalendarRepository.kt):
  * Requests immediate manual/expedited synchronization via `ContentResolver.requestSync`.
  * Queries `CalendarContract.Instances` over configurable lookahead horizons (180 or 365 days), filtering out all-day events, canceled events, and declined invitations (with SQL null-safety).
* [`AlarmStore.kt`](AlarmStore.kt):
  * Thread-safe JSON storage for `ScheduledAlarm` records, user-skipped `instanceKey` entries, and `lookahead_days` preference.
  * Synchronized across all read-modify-write operations on a process-wide lock.
  * Supports batch persistence (`saveOrUpdateAlarmsBatch`), series-level skipping (`removeAlarmsByKeysAndMarkSkipped` / `removeAlarmsByEventIdAndMarkSkipped`), and one-time schema migrations (`v2` short alarm labels, `v3` skipping legacy Clock-handoff entries).
  * Prunes expired past alarms (while preserving active snoozes) and past skipped keys via `pruneExpiredAlarms`.
* [`AutoScheduleEngine.kt`](AutoScheduleEngine.kt):
  * Background engine that scans upcoming calendar events across the full horizon and registers default 20-minute lead alarms.
  * Performs active reconciliation: cancels OS alarms and purges stored alarms for events deleted, declined, hidden, or rescheduled in Google Calendar (while preserving active snoozes).
  * Manages the rolling 30-day OS registration horizon, registering up to 100 upcoming alarms via `AlarmScheduler.rescheduleUpcomingAlarms`.
