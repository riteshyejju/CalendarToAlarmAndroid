package com.example.calendartoalarm

import android.content.SharedPreferences
import com.example.calendartoalarm.data.AlarmStore
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class AlarmLogicTest {

    @Test
    fun stableAlarmId_isAlwaysNonNegative() {
        val samples = listOf(
            "101_1700000000000",
            "999999_1700086400000",
            "polygenelubricants", // Known string whose Java hashCode() is Int.MIN_VALUE
            ""
        )
        for (sample in samples) {
            val id = AlarmTiming.stableAlarmId(sample)
            assertTrue("Expected non-negative ID for '$sample', got $id", id >= 0)
        }
    }

    @Test
    fun computeTriggerAndHandoffMillis_calculatesExactOffsets() {
        val eventStart = 1_700_000_000_000L
        val trigger20m = AlarmTiming.computeTriggerMillis(eventStart, 20)
        assertEquals(eventStart - 20 * 60_000L, trigger20m)

        val handoff = AlarmTiming.computeHandoffMillis(trigger20m)
        assertEquals(trigger20m - 2 * 3_600_000L, handoff)
    }

    @Test
    fun computeEffectiveWakeupMillis_handlesFutureImminentStaggerAndClamping() {
        val now = 1_700_000_000_000L

        // More than 2h ahead: fires exactly at trigger - 2h
        val futureTrigger = now + TimeUnit.HOURS.toMillis(5)
        assertEquals(
            futureTrigger - AlarmTiming.HANDOFF_LEAD_MILLIS,
            AlarmTiming.computeEffectiveWakeupMillis(futureTrigger, now)
        )

        // Imminent (< 2h ahead): waits grace period (+ optional stagger)
        val imminentTrigger = now + TimeUnit.MINUTES.toMillis(45)
        assertEquals(
            now + AlarmTiming.MIN_DELAY_FOR_UNREVIEWED_MILLIS,
            AlarmTiming.computeEffectiveWakeupMillis(imminentTrigger, now)
        )
        assertEquals(
            now + AlarmTiming.MIN_DELAY_FOR_UNREVIEWED_MILLIS + AlarmTiming.IMMINENT_STAGGER_MILLIS * 2,
            AlarmTiming.computeEffectiveWakeupMillis(
                imminentTrigger,
                now,
                staggerOffsetMillis = AlarmTiming.IMMINENT_STAGGER_MILLIS * 2
            )
        )

        // Very close to trigger: clamps to trigger - PRE_TRIGGER_MIN_BUFFER_MILLIS
        val verySoonTrigger = now + TimeUnit.SECONDS.toMillis(30)
        assertEquals(
            verySoonTrigger - AlarmTiming.PRE_TRIGGER_MIN_BUFFER_MILLIS,
            AlarmTiming.computeEffectiveWakeupMillis(verySoonTrigger, now)
        )

        // Almost immediate trigger: stays at least 1s in future without exceeding trigger - 1s
        val almostNowTrigger = now + 5_000L
        assertEquals(
            now + 1_000L,
            AlarmTiming.computeEffectiveWakeupMillis(almostNowTrigger, now)
        )
    }

    @Test
    fun formatDefaultAlarmDescription_usesTitleAndExactStartTime() {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            clear()
            set(2026, Calendar.DECEMBER, 25, 14, 30, 0)
        }
        val millis = cal.timeInMillis
        val formatted = AlarmTiming.formatDefaultAlarmDescription(
            eventTitle = "Sprint Planning",
            eventStartMillis = millis,
            locale = Locale.US,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertEquals("Sprint Planning - 2:30 PM", formatted)

        val trimmed = AlarmTiming.formatDefaultAlarmDescription(
            eventTitle = "  Re: Flight Check-In  ",
            eventStartMillis = millis,
            locale = Locale.US,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertEquals("Re: Flight Check-In - 2:30 PM", trimmed)

        val blankTitle = AlarmTiming.formatDefaultAlarmDescription(
            eventTitle = "   ",
            eventStartMillis = millis,
            locale = Locale.US,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertEquals("(Untitled Event) - 2:30 PM", blankTitle)

        val multilineTitle = AlarmTiming.formatDefaultAlarmDescription(
            eventTitle = "Q4   Sync\nwith\tAlex",
            eventStartMillis = millis,
            locale = Locale.US,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertEquals("Q4 Sync with Alex - 2:30 PM", multilineTitle)
    }

    @Test
    fun canBeHandedOffToSystemClock_enforces24HourWindow() {
        val now = 1_700_000_000_000L
        assertFalse(AlarmTiming.canBeHandedOffToSystemClock(now - 1_000L, now))
        assertFalse(AlarmTiming.canBeHandedOffToSystemClock(now, now))
        assertTrue(AlarmTiming.canBeHandedOffToSystemClock(now + TimeUnit.HOURS.toMillis(1), now))
        assertTrue(AlarmTiming.canBeHandedOffToSystemClock(now + TimeUnit.HOURS.toMillis(24), now))
        assertFalse(AlarmTiming.canBeHandedOffToSystemClock(now + TimeUnit.HOURS.toMillis(24) + 1_000L, now))
    }

    @Test
    fun parseBeginMillisFromKey_extractsTimestampOrReturnsNull() {
        assertEquals(1700000000000L, AlarmTiming.parseBeginMillisFromKey("42_1700000000000"))
        assertNull(AlarmTiming.parseBeginMillisFromKey("invalidkey"))
        assertNull(AlarmTiming.parseBeginMillisFromKey("42_notanumber"))
    }

    @Test
    fun parseEventIdFromKey_extractsPrefixOrReturnsNull() {
        assertEquals(42L, AlarmTiming.parseEventIdFromKey("42_1700000000000"))
        assertEquals(999999L, AlarmTiming.parseEventIdFromKey("999999_1700086400000"))
        assertNull(AlarmTiming.parseEventIdFromKey("invalidkey"))
        assertNull(AlarmTiming.parseEventIdFromKey("_1700000000000"))
    }

    @Test
    fun isWithinActiveOsHorizon_evaluatesAgainstRolling30Days() {
        val now = 1_700_000_000_000L
        val fifteenDaysAhead = now + TimeUnit.DAYS.toMillis(15)
        val thirtyDaysAhead = now + TimeUnit.DAYS.toMillis(30)
        val thirtyOneDaysAhead = now + TimeUnit.DAYS.toMillis(31)
        val sixMonthsAhead = now + TimeUnit.DAYS.toMillis(180)

        assertTrue(AlarmTiming.isWithinActiveOsHorizon(fifteenDaysAhead, now))
        assertTrue(AlarmTiming.isWithinActiveOsHorizon(thirtyDaysAhead, now))
        assertFalse(AlarmTiming.isWithinActiveOsHorizon(thirtyOneDaysAhead, now))
        assertFalse(AlarmTiming.isWithinActiveOsHorizon(sixMonthsAhead, now))
    }

    @Test
    fun lookaheadConstants_matchSpecification() {
        assertEquals(365L, AlarmTiming.DEFAULT_LOOKAHEAD_DAYS)
        assertEquals(180L, AlarmTiming.SIX_MONTHS_LOOKAHEAD_DAYS)
        assertEquals(100, AlarmTiming.MAX_ACTIVE_OS_ALARMS)
    }

    @Test
    fun jsonSerialization_roundTripsCorrectly() {
        val json = JSONObject().apply {
            put("alarmId", 12345)
            put("instanceKey", "42_1700000000000")
            put("eventTitle", "Team Standup")
            put("calendarDisplayName", "Work")
            put("eventNotes", "Discuss roadmap")
            put("customDescription", "Team Standup - Discuss roadmap")
            put("eventStartMillis", 1700000000000L)
            put("minutesBefore", 20)
            put("triggerAtMillis", 1699998800000L)
            put("isReviewedByUser", true)
            put("pushedToSystemClock", false)
        }

        val array = JSONArray().apply { put(json) }
        val serialized = array.toString()

        val parsedArray = JSONArray(serialized)
        assertEquals(1, parsedArray.length())
        val parsed = parsedArray.getJSONObject(0)
        assertEquals(12345, parsed.getInt("alarmId"))
        assertEquals("42_1700000000000", parsed.getString("instanceKey"))
        assertEquals("Team Standup", parsed.getString("eventTitle"))
        assertTrue(parsed.getBoolean("isReviewedByUser"))
    }

    @Test
    fun alarmStore_crudSortingLookupAndLookaheadWork() {
        val prefs = InMemorySharedPreferences()
        val store = AlarmStore(prefs)

        assertEquals(AlarmTiming.DEFAULT_LOOKAHEAD_DAYS, store.getLookaheadDays())
        store.setLookaheadDays(AlarmTiming.SIX_MONTHS_LOOKAHEAD_DAYS)
        assertEquals(AlarmTiming.SIX_MONTHS_LOOKAHEAD_DAYS, store.getLookaheadDays())

        val later = sampleAlarm(eventId = 1L, startMillis = 2_000_000L, title = "Later")
        val earlier = sampleAlarm(eventId = 2L, startMillis = 1_000_000L, title = "Earlier")
        store.saveOrUpdateAlarm(later)
        store.saveOrUpdateAlarm(earlier)

        val all = store.getAlarms()
        assertEquals(listOf("Earlier", "Later"), all.map { it.eventTitle })

        val updatedEarlier = earlier.copy(minutesBefore = 30, isReviewedByUser = true)
        store.saveOrUpdateAlarmsBatch(listOf(updatedEarlier))
        assertEquals(30, store.findAlarmById(earlier.alarmId)?.minutesBefore)
        assertTrue(store.findAlarmById(earlier.alarmId)?.isReviewedByUser == true)

        store.markPushedToSystemClock(later.alarmId)
        assertTrue(store.findAlarmById(later.alarmId)?.pushedToSystemClock == true)
        assertNull(store.findAlarmById(999_999))
    }

    @Test
    fun alarmStore_removeByKeysPreservesReviewedAndPushedSeriesOccurrences() {
        val prefs = InMemorySharedPreferences()
        val store = AlarmStore(prefs)

        val reviewed = sampleAlarm(eventId = 7L, startMillis = 10_000_000L, isReviewed = true)
        val unreviewed1 = sampleAlarm(eventId = 7L, startMillis = 20_000_000L, isReviewed = false)
        val unreviewed2 = sampleAlarm(eventId = 7L, startMillis = 30_000_000L, isReviewed = false)
        val pushed = sampleAlarm(eventId = 7L, startMillis = 40_000_000L, pushed = true)

        store.saveOrUpdateAlarmsBatch(listOf(reviewed, unreviewed1, unreviewed2, pushed))

        val removed = store.removeAlarmsByKeysAndMarkSkipped(
            setOf(unreviewed1.instanceKey, unreviewed2.instanceKey, pushed.instanceKey)
        )
        assertEquals(2, removed.size)
        assertTrue(store.getSkippedKeys().containsAll(setOf(unreviewed1.instanceKey, unreviewed2.instanceKey)))

        val remainingKeys = store.getAlarms().map { it.instanceKey }.toSet()
        assertEquals(setOf(reviewed.instanceKey, pushed.instanceKey), remainingKeys)
    }

    @Test
    fun alarmStore_removeByEventIdPreservesPushedAlarms() {
        val prefs = InMemorySharedPreferences()
        val store = AlarmStore(prefs)

        val pushed = sampleAlarm(eventId = 55L, startMillis = 10_000_000L, pushed = true)
        val pending = sampleAlarm(eventId = 55L, startMillis = 20_000_000L, pushed = false)
        val other = sampleAlarm(eventId = 99L, startMillis = 30_000_000L, pushed = false)
        store.saveOrUpdateAlarmsBatch(listOf(pushed, pending, other))

        val removed = store.removeAlarmsByEventIdAndMarkSkipped(55L)
        assertEquals(listOf(pending.instanceKey), removed.map { it.instanceKey })
        assertEquals(setOf(pushed.instanceKey, other.instanceKey), store.getAlarms().map { it.instanceKey }.toSet())
    }

    @Test
    fun alarmStore_pruneExpiredAlarmsAndSkippedKeys() {
        val prefs = InMemorySharedPreferences()
        val store = AlarmStore(prefs)
        val now = 100_000_000L

        val pastAlarm = sampleAlarm(eventId = 1L, startMillis = now - 5_000L)
        val futureAlarm = sampleAlarm(eventId = 2L, startMillis = now + 5_000L)
        store.saveOrUpdateAlarmsBatch(listOf(pastAlarm, futureAlarm))
        store.markInstanceSkipped("3_${now - 1_000L}")
        store.markInstanceSkipped("4_${now + 10_000L}")

        store.pruneExpiredAlarms(now)

        assertEquals(listOf(futureAlarm.instanceKey), store.getAlarms().map { it.instanceKey })
        assertEquals(setOf("4_${now + 10_000L}"), store.getSkippedKeys())
    }

    @Test
    fun alarmStore_handlesCorruptedJsonGracefully() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("scheduled_alarms", "{not-valid-json").apply()
        val store = AlarmStore(prefs)

        val result = store.getAlarms()
        assertNotNull(result)
        assertTrue(result.isEmpty())
    }

    @Test
    fun alarmStore_migratesLegacyFullBodyDescriptionsOnce() {
        val prefs = InMemorySharedPreferences()
        val eventStart = 1_798_209_000_000L
        val expectedDesc = AlarmTiming.formatDefaultAlarmDescription("Team Sync", eventStart)
        val fullBody = "Long meeting invite body\nwith Zoom link and agenda"
        val legacyCombined = "Team Sync - $fullBody"

        val legacyArray = JSONArray().apply {
            // 1. Unreviewed legacy alarm with full body -> should migrate
            put(
                legacyAlarmJson(
                    alarmId = 1,
                    instanceKey = "1_$eventStart",
                    title = "Team Sync",
                    notes = fullBody,
                    customDescription = legacyCombined,
                    eventStartMillis = eventStart,
                    triggerAtMillis = eventStart - 1_200_000L,
                    isReviewed = false,
                    pushed = false
                )
            )
            // 2. Reviewed alarm whose description still equals exact legacy combined body -> should migrate
            put(
                legacyAlarmJson(
                    alarmId = 2,
                    instanceKey = "2_${eventStart + 1_000L}",
                    title = "Team Sync",
                    notes = fullBody,
                    customDescription = legacyCombined,
                    eventStartMillis = eventStart,
                    triggerAtMillis = eventStart - 1_199_000L,
                    isReviewed = true,
                    pushed = false
                )
            )
            // 3. Reviewed alarm with custom user label -> must be preserved
            put(
                legacyAlarmJson(
                    alarmId = 3,
                    instanceKey = "3_${eventStart + 2_000L}",
                    title = "Team Sync",
                    notes = fullBody,
                    customDescription = "Custom wake up",
                    eventStartMillis = eventStart,
                    triggerAtMillis = eventStart - 1_198_000L,
                    isReviewed = true,
                    pushed = false
                )
            )
            // 4. Already-pushed Clock alarm -> must be preserved
            put(
                legacyAlarmJson(
                    alarmId = 4,
                    instanceKey = "4_${eventStart + 3_000L}",
                    title = "Team Sync",
                    notes = fullBody,
                    customDescription = legacyCombined,
                    eventStartMillis = eventStart,
                    triggerAtMillis = eventStart - 1_197_000L,
                    isReviewed = false,
                    pushed = true
                )
            )
        }

        prefs.edit().putString("scheduled_alarms", legacyArray.toString()).apply()
        val store = AlarmStore(prefs)
        val migratedById = store.getAlarms().associateBy { it.alarmId }

        assertEquals(expectedDesc, migratedById[1]?.customDescription)
        assertEquals(expectedDesc, migratedById[2]?.customDescription)
        assertEquals("Custom wake up", migratedById[3]?.customDescription)
        assertEquals(legacyCombined, migratedById[4]?.customDescription)
        assertEquals(2, prefs.getInt("desc_format_version", 0))

        // Subsequent reads after migration must not overwrite future edits
        val customUnreviewed = migratedById.getValue(1).copy(customDescription = "Edited later")
        store.saveOrUpdateAlarm(customUnreviewed)
        assertEquals("Edited later", store.findAlarmById(1)?.customDescription)
    }

    private fun legacyAlarmJson(
        alarmId: Int,
        instanceKey: String,
        title: String,
        notes: String,
        customDescription: String,
        eventStartMillis: Long,
        triggerAtMillis: Long,
        isReviewed: Boolean,
        pushed: Boolean
    ): JSONObject = JSONObject().apply {
        put("alarmId", alarmId)
        put("instanceKey", instanceKey)
        put("eventTitle", title)
        put("calendarDisplayName", "Work")
        put("eventNotes", notes)
        put("customDescription", customDescription)
        put("eventStartMillis", eventStartMillis)
        put("minutesBefore", 20)
        put("triggerAtMillis", triggerAtMillis)
        put("isReviewedByUser", isReviewed)
        put("pushedToSystemClock", pushed)
    }

    private fun sampleAlarm(
        eventId: Long,
        startMillis: Long,
        title: String = "Event $eventId",
        minutesBefore: Int = 20,
        isReviewed: Boolean = false,
        pushed: Boolean = false
    ): ScheduledAlarm {
        val key = "${eventId}_${startMillis}"
        return ScheduledAlarm(
            alarmId = AlarmTiming.stableAlarmId(key),
            instanceKey = key,
            eventTitle = title,
            calendarDisplayName = "Work",
            eventNotes = "",
            customDescription = title,
            eventStartMillis = startMillis,
            minutesBefore = minutesBefore,
            triggerAtMillis = AlarmTiming.computeTriggerMillis(startMillis, minutesBefore),
            isReviewedByUser = isReviewed,
            pushedToSystemClock = pushed
        )
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            val value = data[key] as? Set<String> ?: return defValues
            return value.toMutableSet()
        }
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = EditorImpl()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private inner class EditorImpl : SharedPreferences.Editor {
            private val updates = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) updates[key] = values?.toSet()
            }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) updates[key] = null }
            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                updates.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
                updates.clear()
                clearAll = false
            }
        }
    }
}
