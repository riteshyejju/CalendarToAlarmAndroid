# Model Package (`com.example.calendartoalarm.model`)

## Purpose
Contains the core domain models and pure timing utility functions for the Calendar-to-Alarm application.

## Files
* [`Models.kt`](Models.kt):
  * `CalendarEventInstance`: Immutable representation of an instance query row from `CalendarContract.Instances`. Computes `instanceKey` (`${eventId}_${beginMillis}`).
  * `ScheduledAlarm`: Persisted alarm entity tracking event metadata, trigger timestamps, lead times, user review state (`isReviewedByUser`), and active snooze state (`isSnoozed`).
  * `AlarmTiming`: Utility constants and functions:
    * Lookahead horizons: `DEFAULT_LOOKAHEAD_DAYS` (365d) and `SIX_MONTHS_LOOKAHEAD_DAYS` (180d).
    * Rolling OS registration horizon: `ALARM_MANAGER_HORIZON_MILLIS` (30 days) and `MAX_ACTIVE_OS_ALARMS` (100) to protect against Android's 500-alarm UID limit.
    * Timing math: `computeTriggerMillis`, `computeSnoozeTriggerMillis`, `isExpired`, `isWithinActiveOsHorizon`.
    * Ringing defaults: `SHORT_SNOOZE_MINUTES` (5m), `DEFAULT_SNOOZE_MINUTES` (10m), `AUTO_SILENCE_MILLIS` (10m), `STALE_TRIGGER_MAX_AGE_MILLIS` (6h).
    * Deterministic non-negative request code hashing (`stableAlarmId`).
    * Default label formatting (`formatDefaultAlarmDescription`).
    * Key parsers: `parseBeginMillisFromKey` and `parseEventIdFromKey`.
