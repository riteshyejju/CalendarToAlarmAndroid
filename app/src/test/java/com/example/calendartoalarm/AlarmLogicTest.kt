package com.example.calendartoalarm

import com.example.calendartoalarm.model.AlarmTiming
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
}
