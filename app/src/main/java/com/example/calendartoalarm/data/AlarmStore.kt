package com.example.calendartoalarm.data

import android.content.Context
import android.content.SharedPreferences
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm
import org.json.JSONArray
import org.json.JSONObject

class AlarmStore internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    fun getLookaheadDays(): Long = synchronized(LOCK) {
        prefs.getLong(KEY_LOOKAHEAD_DAYS, AlarmTiming.DEFAULT_LOOKAHEAD_DAYS)
    }

    fun setLookaheadDays(days: Long) = synchronized(LOCK) {
        prefs.edit().putLong(KEY_LOOKAHEAD_DAYS, days).apply()
    }

    fun getSkippedKeys(): Set<String> = synchronized(LOCK) {
        prefs.getStringSet(KEY_SKIPPED, emptySet())?.toSet() ?: emptySet()
    }

    fun markInstanceSkipped(instanceKey: String) = synchronized(LOCK) {
        val updated = (prefs.getStringSet(KEY_SKIPPED, emptySet()) ?: emptySet()).toMutableSet()
        updated.add(instanceKey)
        prefs.edit().putStringSet(KEY_SKIPPED, updated).apply()
    }

    fun saveOrUpdateAlarm(alarm: ScheduledAlarm) = synchronized(LOCK) {
        val current = readAlarmsInternal().filterNot { it.instanceKey == alarm.instanceKey }.toMutableList()
        current.add(alarm)
        writeAlarmsInternal(current)
    }

    fun saveOrUpdateAlarmsBatch(alarms: List<ScheduledAlarm>) = synchronized(LOCK) {
        val byKey = alarms.associateBy { it.instanceKey }
        val current = readAlarmsInternal().filterNot { it.instanceKey in byKey }.toMutableList()
        current.addAll(alarms)
        writeAlarmsInternal(current)
    }

    fun removeAlarmAndMarkSkipped(instanceKey: String) = synchronized(LOCK) {
        val updatedSkipped = (prefs.getStringSet(KEY_SKIPPED, emptySet()) ?: emptySet()).toMutableSet()
        updatedSkipped.add(instanceKey)
        val remainingAlarms = readAlarmsInternal().filterNot { it.instanceKey == instanceKey }
        writeAlarmsInternal(remainingAlarms)
        prefs.edit().putStringSet(KEY_SKIPPED, updatedSkipped).apply()
    }

    /**
     * Batch-skips only the specified un-pushed alarm instanceKeys.
     * Leaves already-reviewed occurrences not in instanceKeys and already-pushed Clock alarms intact.
     */
    fun removeAlarmsByKeysAndMarkSkipped(instanceKeys: Set<String>): List<ScheduledAlarm> = synchronized(LOCK) {
        val all = readAlarmsInternal()
        val (matching, remaining) = all.partition { it.instanceKey in instanceKeys && !it.pushedToSystemClock }
        val updatedSkipped = (prefs.getStringSet(KEY_SKIPPED, emptySet()) ?: emptySet()).toMutableSet()
        updatedSkipped.addAll(instanceKeys)
        matching.forEach { updatedSkipped.add(it.instanceKey) }
        writeAlarmsInternal(remaining)
        prefs.edit().putStringSet(KEY_SKIPPED, updatedSkipped).apply()
        matching
    }

    /**
     * Batch-skips all un-pushed scheduled alarms sharing the same eventId prefix ("${eventId}_*").
     * Leaves alarms already pushed to the system Clock app untouched.
     * Returns the removed alarms so any pending OS handoffs can be cancelled.
     */
    fun removeAlarmsByEventIdAndMarkSkipped(eventId: Long): List<ScheduledAlarm> = synchronized(LOCK) {
        val prefix = "${eventId}_"
        val all = readAlarmsInternal()
        val (matching, remaining) = all.partition { it.instanceKey.startsWith(prefix) && !it.pushedToSystemClock }
        val updatedSkipped = (prefs.getStringSet(KEY_SKIPPED, emptySet()) ?: emptySet()).toMutableSet()
        matching.forEach { updatedSkipped.add(it.instanceKey) }
        writeAlarmsInternal(remaining)
        prefs.edit().putStringSet(KEY_SKIPPED, updatedSkipped).apply()
        matching
    }

    fun removeAlarmById(alarmId: Int) = synchronized(LOCK) {
        val remaining = readAlarmsInternal().filterNot { it.alarmId == alarmId }
        writeAlarmsInternal(remaining)
    }

    fun findAlarmById(alarmId: Int): ScheduledAlarm? = synchronized(LOCK) {
        readAlarmsInternal().find { it.alarmId == alarmId }
    }

    fun markPushedToSystemClock(alarmId: Int) = synchronized(LOCK) {
        val updated = readAlarmsInternal().map {
            if (it.alarmId == alarmId) it.copy(pushedToSystemClock = true) else it
        }
        writeAlarmsInternal(updated)
    }

    /**
     * Removes stored alarms whose eventStartMillis is in the past and prunes skipped_keys
     * whose encoded beginMillis is in the past.
     */
    fun pruneExpiredAlarms(currentTimeMillis: Long) = synchronized(LOCK) {
        val activeAlarms = readAlarmsInternal().filter { it.eventStartMillis > currentTimeMillis }
        writeAlarmsInternal(activeAlarms)

        val currentSkipped = prefs.getStringSet(KEY_SKIPPED, emptySet()) ?: emptySet()
        val activeSkipped = currentSkipped.filterTo(mutableSetOf()) { key ->
            val beginMillis = AlarmTiming.parseBeginMillisFromKey(key)
            beginMillis == null || beginMillis > currentTimeMillis
        }
        if (activeSkipped.size != currentSkipped.size) {
            prefs.edit().putStringSet(KEY_SKIPPED, activeSkipped).apply()
        }
    }

    fun getAlarms(): List<ScheduledAlarm> = synchronized(LOCK) {
        readAlarmsInternal()
    }

    private fun readAlarmsInternal(): List<ScheduledAlarm> {
        migrateLegacyDescriptionsIfNeeded()
        return parseAlarmsInternal()
    }

    private fun migrateLegacyDescriptionsIfNeeded() {
        if (prefs.getInt(KEY_DESC_FORMAT_VERSION, 1) >= CURRENT_DESC_FORMAT_VERSION) {
            return
        }
        val parsed = parseAlarmsInternal()
        var changed = false
        val migrated = parsed.map { alarm ->
            if (alarm.pushedToSystemClock) {
                alarm
            } else {
                val legacyFullBody = if (alarm.eventNotes.isNotBlank()) {
                    "${alarm.eventTitle} - ${alarm.eventNotes}".trim()
                } else {
                    null
                }
                val isLegacyMatch = legacyFullBody != null && alarm.customDescription.trim() == legacyFullBody
                if (!alarm.isReviewedByUser || isLegacyMatch) {
                    val newDesc = AlarmTiming.formatDefaultAlarmDescription(
                        alarm.eventTitle,
                        alarm.eventStartMillis
                    )
                    if (newDesc != alarm.customDescription) {
                        changed = true
                        alarm.copy(customDescription = newDesc)
                    } else {
                        alarm
                    }
                } else {
                    alarm
                }
            }
        }
        if (changed) {
            writeAlarmsInternal(migrated)
        }
        prefs.edit().putInt(KEY_DESC_FORMAT_VERSION, CURRENT_DESC_FORMAT_VERSION).apply()
    }

    private fun parseAlarmsInternal(): List<ScheduledAlarm> {
        val raw = prefs.getString(KEY_ALARMS, "[]") ?: "[]"
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val list = mutableListOf<ScheduledAlarm>()
        for (i in 0 until arr.length()) {
            try {
                val obj = arr.getJSONObject(i)
                list.add(
                    ScheduledAlarm(
                        alarmId = obj.getInt("alarmId"),
                        instanceKey = obj.getString("instanceKey"),
                        eventTitle = obj.getString("eventTitle"),
                        calendarDisplayName = obj.optString("calendarDisplayName", ""),
                        eventNotes = obj.optString("eventNotes", ""),
                        customDescription = obj.getString("customDescription"),
                        eventStartMillis = obj.getLong("eventStartMillis"),
                        minutesBefore = obj.getInt("minutesBefore"),
                        triggerAtMillis = obj.getLong("triggerAtMillis"),
                        isReviewedByUser = obj.optBoolean("isReviewedByUser", false),
                        pushedToSystemClock = obj.optBoolean("pushedToSystemClock", false)
                    )
                )
            } catch (_: Exception) {
                // Skip malformed record rather than crashing the store read
            }
        }
        return list.sortedBy { it.triggerAtMillis }
    }

    private fun writeAlarmsInternal(alarms: List<ScheduledAlarm>) {
        val arr = JSONArray()
        alarms.forEach { alarm ->
            arr.put(
                JSONObject().apply {
                    put("alarmId", alarm.alarmId)
                    put("instanceKey", alarm.instanceKey)
                    put("eventTitle", alarm.eventTitle)
                    put("calendarDisplayName", alarm.calendarDisplayName)
                    put("eventNotes", alarm.eventNotes)
                    put("customDescription", alarm.customDescription)
                    put("eventStartMillis", alarm.eventStartMillis)
                    put("minutesBefore", alarm.minutesBefore)
                    put("triggerAtMillis", alarm.triggerAtMillis)
                    put("isReviewedByUser", alarm.isReviewedByUser)
                    put("pushedToSystemClock", alarm.pushedToSystemClock)
                }
            )
        }
        prefs.edit().putString(KEY_ALARMS, arr.toString()).apply()
    }

    companion object {
        private val LOCK = Any()
        private const val PREFS_NAME = "calendar_to_alarm_prefs"
        private const val KEY_SKIPPED = "skipped_keys"
        private const val KEY_ALARMS = "scheduled_alarms"
        private const val KEY_LOOKAHEAD_DAYS = "lookahead_days"
        private const val KEY_DESC_FORMAT_VERSION = "desc_format_version"
        private const val CURRENT_DESC_FORMAT_VERSION = 2
    }
}
