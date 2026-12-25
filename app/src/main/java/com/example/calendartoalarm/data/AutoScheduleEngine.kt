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
        // Cancel pending handoffs and remove alarms for events deleted, declined, or rescheduled
        val windowEndMillis = now + TimeUnit.DAYS.toMillis(activeLookaheadDays)
        for (stored in store.getAlarms()) {
            if (!stored.pushedToSystemClock && stored.eventStartMillis <= windowEndMillis) {
                if (stored.instanceKey !in activeKeys) {
                    scheduler.cancelPendingHandoff(stored.alarmId)
                    store.removeAlarmById(stored.alarmId)
                }
            }
        }

        // Auto-create default alarms for newly discovered events across the entire horizon
        val newAlarms = mutableListOf<ScheduledAlarm>()
        for (event in upcomingEvents) {
            if (event.instanceKey in skippedKeys) continue
            if (event.instanceKey in existingByKey) continue

            val triggerAt = AlarmTiming.computeTriggerMillis(event.beginMillis, defaultMinutesBefore)
            if (triggerAt <= now) continue

            val defaultDesc = if (event.description.isNotBlank()) {
                "${event.title} - ${event.description}"
            } else {
                event.title
            }

            val autoAlarm = ScheduledAlarm(
                alarmId = AlarmTiming.stableAlarmId(event.instanceKey),
                instanceKey = event.instanceKey,
                eventTitle = event.title,
                calendarDisplayName = event.calendarDisplayName,
                eventNotes = event.description,
                customDescription = defaultDesc,
                eventStartMillis = event.beginMillis,
                minutesBefore = defaultMinutesBefore,
                triggerAtMillis = triggerAt,
                isReviewedByUser = false,
                pushedToSystemClock = false
            )
            newAlarms.add(autoAlarm)
        }

        if (newAlarms.isNotEmpty()) {
            store.saveOrUpdateAlarmsBatch(newAlarms)
        }

        // Section 9.2: Rolling 30-Day OS Registration Horizon
        // Ensure that up to the nearest 100 upcoming un-pushed alarms within 30 days
        // are actively registered in AlarmManager.
        val upcomingAlarmsWithinHorizon = store.getAlarms()
            .filter { !it.pushedToSystemClock && it.triggerAtMillis > now }
            .filter { AlarmTiming.isWithinActiveOsHorizon(AlarmTiming.computeHandoffMillis(it.triggerAtMillis), now) }
            .take(AlarmTiming.MAX_ACTIVE_OS_ALARMS)

        for (alarm in upcomingAlarmsWithinHorizon) {
            scheduler.scheduleOrHandoff(
                alarm = alarm,
                allowImmediateClockLaunch = false
            )
        }
    }

    companion object {
        const val DEFAULT_MINUTES_BEFORE = 20
    }
}
