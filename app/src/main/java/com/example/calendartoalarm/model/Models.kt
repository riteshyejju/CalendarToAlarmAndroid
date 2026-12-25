package com.example.calendartoalarm.model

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
    const val MIN_DELAY_FOR_UNREVIEWED_MILLIS: Long = 60_000L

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
     * Checks whether an alarm handoff timestamp falls within the rolling 30-day OS registration horizon.
     */
    fun isWithinActiveOsHorizon(handoffAtMillis: Long, now: Long): Boolean {
        return handoffAtMillis <= now + ALARM_MANAGER_HORIZON_MILLIS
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
