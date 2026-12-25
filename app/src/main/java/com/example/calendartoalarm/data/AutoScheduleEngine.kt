package com.example.calendartoalarm.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.calendartoalarm.alarm.AlarmScheduler
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm
import java.util.concurrent.TimeUnit

class AutoScheduleEngine(private val context: Context) {

    fun syncAndAutoScheduleDefaults(
        lookaheadDays: Long? = null,
        defaultMinutesBefore: Int = DEFAULT_MINUTES_BEFORE
    ) {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return

        val repo = CalendarRepository(context)
        val store = AlarmStore(context)
        val scheduler = AlarmScheduler(context)

        val activeLookaheadDays = lookaheadDays ?: store.getLookaheadDays()

        val now = System.currentTimeMillis()
        store.pruneExpiredAlarms(now)

        val skippedKeys = store.getSkippedKeys()
        val existingByKey = store.getAlarms().associateBy { it.instanceKey }

        // Section 9.1: Expand lookahead query to 6 months (180 days) or 1 year (365 days)
        val upcomingEvents = repo.getUpcomingEvents(activeLookaheadDays)
        val activeKeys = upcomingEvents.map { it.instanceKey }.toSet()

        // Active Reconciliation across the full lookahead window:
        // Cancel pending handoffs and remove alarms for events deleted, declined, hidden, or rescheduled.
        // Also clear unreviewed auto-defaults beyond windowEndMillis when lookahead is narrowed (e.g. 1y -> 6m).
        val windowEndMillis = now + TimeUnit.DAYS.toMillis(activeLookaheadDays)
        for (stored in store.getAlarms()) {
            if (stored.pushedToSystemClock) continue
            val removedInWindow = stored.eventStartMillis <= windowEndMillis && stored.instanceKey !in activeKeys
            val unreviewedOutsideWindow = !stored.isReviewedByUser && stored.eventStartMillis > windowEndMillis
            if (removedInWindow || unreviewedOutsideWindow) {
                scheduler.cancelPendingHandoff(stored.alarmId)
                store.removeAlarmById(stored.alarmId)
            }
        }

        // Auto-create default alarms for newly discovered events across the entire horizon,
        // and refresh unreviewed un-pushed alarms if title, calendar, notes, or default label changed.
        val seenInPass = mutableSetOf<String>()
        val alarmsToSave = mutableListOf<ScheduledAlarm>()
        for (event in upcomingEvents) {
            if (event.instanceKey in skippedKeys) continue
            if (!seenInPass.add(event.instanceKey)) continue

            val expectedDefaultDesc = AlarmTiming.formatDefaultAlarmDescription(event.title, event.beginMillis)
            val existing = existingByKey[event.instanceKey]
            if (existing != null) {
                if (!existing.isReviewedByUser && !existing.pushedToSystemClock) {
                    if (
                        existing.eventTitle != event.title ||
                        existing.calendarDisplayName != event.calendarDisplayName ||
                        existing.eventNotes != event.description ||
                        existing.customDescription != expectedDefaultDesc
                    ) {
                        alarmsToSave.add(
                            existing.copy(
                                eventTitle = event.title,
                                calendarDisplayName = event.calendarDisplayName,
                                eventNotes = event.description,
                                customDescription = expectedDefaultDesc
                            )
                        )
                    }
                }
                continue
            }

            val triggerAt = AlarmTiming.computeTriggerMillis(event.beginMillis, defaultMinutesBefore)
            if (triggerAt <= now) continue

            val autoAlarm = ScheduledAlarm(
                alarmId = AlarmTiming.stableAlarmId(event.instanceKey),
                instanceKey = event.instanceKey,
                eventTitle = event.title,
                calendarDisplayName = event.calendarDisplayName,
                eventNotes = event.description,
                customDescription = expectedDefaultDesc,
                eventStartMillis = event.beginMillis,
                minutesBefore = defaultMinutesBefore,
                triggerAtMillis = triggerAt,
                isReviewedByUser = false,
                pushedToSystemClock = false
            )
            alarmsToSave.add(autoAlarm)
        }

        if (alarmsToSave.isNotEmpty()) {
            store.saveOrUpdateAlarmsBatch(alarmsToSave)
        }

        // Section 9.2: Rolling 30-Day OS Registration Horizon
        // Ensure that up to the nearest 100 upcoming un-pushed alarms within 30 days
        // are actively registered in AlarmManager.
        val upcomingAlarmsWithinHorizon = store.getAlarms()
            .filter { !it.pushedToSystemClock && it.triggerAtMillis > now }
            .filter { AlarmTiming.isWithinActiveOsHorizon(AlarmTiming.computeHandoffMillis(it.triggerAtMillis), now) }
            .take(AlarmTiming.MAX_ACTIVE_OS_ALARMS)

        var imminentIndex = 0
        for (alarm in upcomingAlarmsWithinHorizon) {
            val isImminent = AlarmTiming.computeHandoffMillis(alarm.triggerAtMillis) <= now
            val staggerOffset = if (isImminent) {
                imminentIndex++ * AlarmTiming.IMMINENT_STAGGER_MILLIS
            } else {
                0L
            }
            scheduler.scheduleOrHandoff(
                alarm = alarm,
                allowImmediateClockLaunch = false,
                staggerOffsetMillis = staggerOffset
            )
        }
    }

    companion object {
        const val DEFAULT_MINUTES_BEFORE = 20
    }
}
