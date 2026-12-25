package com.example.calendartoalarm.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class CalendarEventInstance(
    val eventId: Long,
    val title: String,
    val description: String,
    val beginMillis: Long,
    val endMillis: Long,
    val calendarDisplayName: String
) {
    val instanceKey: String
        get() = "${eventId}_${beginMillis}"
}

data class ScheduledAlarm(
    val alarmId: Int,                // Non-negative bitmasked hash of instanceKey
    val instanceKey: String,         // "${eventId}_${beginMillis}"
    val eventTitle: String,
    val calendarDisplayName: String,
    val eventNotes: String,
    val customDescription: String,   // Label passed to AlarmClock.EXTRA_MESSAGE
    val eventStartMillis: Long,
    val minutesBefore: Int,          // Lead time in minutes (default 20)
    val triggerAtMillis: Long,       // eventStartMillis - minutesBefore * 60_000L
    val isReviewedByUser: Boolean,   // False for auto-generated default alarms
    val pushedToSystemClock: Boolean // True once ACTION_SET_ALARM has been dispatched
)

object AlarmTiming {
    const val DEFAULT_LOOKAHEAD_DAYS: Long = 365L     // 1 Year
    const val SIX_MONTHS_LOOKAHEAD_DAYS: Long = 180L  // 6 Months

    val HANDOFF_LEAD_MILLIS: Long = TimeUnit.HOURS.toMillis(2)
    const val MIN_DELAY_FOR_UNREVIEWED_MILLIS: Long = 2 * 60_000L
    const val IMMINENT_STAGGER_MILLIS: Long = 8_000L
    const val PRE_TRIGGER_MIN_BUFFER_MILLIS: Long = 10_000L
    const val MAX_MINUTES_BEFORE: Int = 10_080 // 7 days
    val MAX_CLOCK_HANDOFF_WINDOW_MILLIS: Long = TimeUnit.HOURS.toMillis(24)

    // Rolling OS registration horizon to prevent exceeding Android's 500-alarm UID limit
    val ALARM_MANAGER_HORIZON_MILLIS: Long = TimeUnit.DAYS.toMillis(30)
    const val MAX_ACTIVE_OS_ALARMS: Int = 100

    /**
     * Produces a deterministic non-negative 31-bit integer ID from instanceKey.
     * Avoids Math.abs(Int.MIN_VALUE) negative overflow.
     */
    fun stableAlarmId(instanceKey: String): Int {
        return instanceKey.hashCode() and 0x7FFFFFFF
    }

    fun computeTriggerMillis(eventStartMillis: Long, minutesBefore: Int): Long {
        return eventStartMillis - (minutesBefore * 60_000L)
    }

    fun computeHandoffMillis(triggerAtMillis: Long): Long {
        return triggerAtMillis - HANDOFF_LEAD_MILLIS
    }

    /**
     * Computes the AlarmManager wakeup time for handing an alarm off to the system Clock app.
     * For imminent alarms (< 2h away), waits at least MIN_DELAY_FOR_UNREVIEWED_MILLIS (+ optional
     * stagger) so review flows are not interrupted, while clamping before triggerAtMillis.
     */
    fun computeEffectiveWakeupMillis(
        triggerAtMillis: Long,
        now: Long,
        staggerOffsetMillis: Long = 0L
    ): Long {
        val handoffAtMillis = computeHandoffMillis(triggerAtMillis)
        if (handoffAtMillis > now) {
            return handoffAtMillis
        }
        val desired = now + MIN_DELAY_FOR_UNREVIEWED_MILLIS + staggerOffsetMillis.coerceAtLeast(0L)
        val latestAllowed = (triggerAtMillis - PRE_TRIGGER_MIN_BUFFER_MILLIS).coerceAtLeast(now + 1_000L)
        return minOf(desired, latestAllowed).coerceAtMost((triggerAtMillis - 1_000L).coerceAtLeast(now + 1_000L))
    }

    /**
     * Checks whether triggerAtMillis is strictly in the future and within the 24-hour window
     * supported by AlarmClock.ACTION_SET_ALARM (which accepts only hour and minute).
     */
    fun canBeHandedOffToSystemClock(triggerAtMillis: Long, now: Long): Boolean {
        return triggerAtMillis > now && (triggerAtMillis - now) <= MAX_CLOCK_HANDOFF_WINDOW_MILLIS
    }

    /**
     * Checks whether an alarm handoff timestamp falls within the rolling 30-day OS registration horizon.
     */
    fun isWithinActiveOsHorizon(handoffAtMillis: Long, now: Long): Boolean {
        return handoffAtMillis <= now + ALARM_MANAGER_HORIZON_MILLIS
    }

    /**
     * Formats the default alarm description using only the event title (or email subject)
     * and the exact start time of the event (e.g. "Team Standup - 9:30 AM").
     */
    fun formatDefaultAlarmDescription(
        eventTitle: String,
        eventStartMillis: Long,
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val cleanTitle = eventTitle.replace(Regex("\\s+"), " ").trim().ifBlank { "(Untitled Event)" }
        val sdf = SimpleDateFormat("h:mm a", locale).apply {
            this.timeZone = timeZone
        }
        val exactTime = sdf.format(Date(eventStartMillis))
        return "$cleanTitle - $exactTime"
    }

    /**
     * Extracts the beginMillis suffix from an instanceKey formatted as "${eventId}_${beginMillis}".
     */
    fun parseBeginMillisFromKey(instanceKey: String): Long? {
        val underscoreIndex = instanceKey.lastIndexOf('_')
        if (underscoreIndex < 0 || underscoreIndex == instanceKey.length - 1) return null
        return instanceKey.substring(underscoreIndex + 1).toLongOrNull()
    }

    /**
     * Extracts the eventId prefix from an instanceKey formatted as "${eventId}_${beginMillis}".
     */
    fun parseEventIdFromKey(instanceKey: String): Long? {
        val underscoreIndex = instanceKey.indexOf('_')
        if (underscoreIndex <= 0) return null
        return instanceKey.substring(0, underscoreIndex).toLongOrNull()
    }
}
