# UI Package (`com.example.calendartoalarm.ui`)

## Purpose
Jetpack Compose user interface for reviewing, configuring, and managing calendar-triggered alarms across 6-month or 1-year horizons.

## Files
* [`MainActivity.kt`](MainActivity.kt):
  * `MainActivity`: Main entry point enqueuing periodic background sync and setting up Compose content.
  * `CalendarToAlarmScreen`: Primary screen state managing synchronization, lookahead horizon selector (6 Months vs. 1 Year), unreviewed alarm wizard queue, active scheduled alarm listing, and permission requests.
  * `AlarmReviewCard`: 1-by-1 step wizard with series-level action checkbox ("Apply to all N occurrences of this recurring event"), numeric lead time adjustments, custom alarm labeling, saving, or skipping events.
  * `ScheduledAlarmRow`: Alarm item displaying 4-digit year formatted timestamps, status badges, in-place edit buttons, and cancel/manage actions with Clock app shortcut dialog.
