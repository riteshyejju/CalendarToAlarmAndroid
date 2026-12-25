# UI Package (`com.example.calendartoalarm.ui`)

## Purpose
Jetpack Compose user interface for reviewing, configuring, testing, and managing calendar-triggered alarms across 6-month or 1-year horizons.

## Files
* [`MainActivity.kt`](MainActivity.kt):
  * `MainActivity`: Main entry point enqueuing periodic background sync and setting up Compose content.
  * `CalendarToAlarmScreen`: Primary screen state managing synchronization, lookahead horizon selector (6 Months vs. 1 Year), **Test Ring** trigger, active ringing banner, permission prompts (Exact Alarms, Notifications, Full-Screen Alerts), unreviewed alarm wizard queue, and scheduled alarm list.
  * `AlarmReviewCard`: 1-by-1 step wizard with series-level action checkbox ("Apply to all N occurrences of this recurring event"), numeric lead time adjustments, editable alarm label with Select all / Clear controls, expandable Calendar Notes, saving, or skipping events.
  * `ScheduledAlarmRow`: Alarm item displaying 4-digit year formatted timestamps, status badges (`Snoozed`, `Saved`, `Auto-Default`), active/queued OS state, Edit button, and direct Cancel action.
