# Model Package (`com.example.calendartoalarm.model`)

## Purpose
Contains the core domain models and pure timing utility functions for the Calendar-to-Alarm application.

## Files
* [`Models.kt`](Models.kt):
  * `CalendarEventInstance`: Immutable representation of an instance query row from `CalendarContract.Instances`. Computes `instanceKey` (`${eventId}_${beginMillis}`).
  * `ScheduledAlarm`: Persisted alarm entity tracking event metadata, trigger timestamps, lead times, user review state (`isReviewedByUser`), and Clock app handoff status (`pushedToSystemClock`).
  * `AlarmTiming`: Utility constants and functions:
    * Lookahead horizons: `DEFAULT_LOOKAHEAD_DAYS` (365d) and `SIX_MONTHS_LOOKAHEAD_DAYS` (180d).
    * Rolling OS registration horizon: `ALARM_MANAGER_HORIZON_MILLIS` (30 days) and `MAX_ACTIVE_OS_ALARMS` (100) to protect against Android's 500-alarm UID limit.
    * Timing math: `computeTriggerMillis`, `computeHandoffMillis`, `isWithinActiveOsHorizon`.
    * Deterministic non-negative request code hashing (`stableAlarmId`).
    * Key parsers: `parseBeginMillisFromKey` and `parseEventIdFromKey`.
