package com.example.calendartoalarm.alarm

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.AlarmClock
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm

class AlarmScheduler(private val context: Context) {
    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun canScheduleExactAlarms(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
    }

    fun buildClockHandoffActivityIntent(alarmId: Int): Intent {
        return Intent(context, ClockHandoffActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(ClockHandoffActivity.EXTRA_ALARM_ID, alarmId)
        }
    }

    private fun buildHandoffBroadcastIntent(alarmId: Int): Intent {
        return Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_HANDOFF_TO_CLOCK
            putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarmId)
        }
    }

    fun scheduleOrHandoff(
        alarm: ScheduledAlarm,
        allowImmediateClockLaunch: Boolean,
        staggerOffsetMillis: Long = 0L
    ) {
        val now = System.currentTimeMillis()
        if (alarm.triggerAtMillis <= now || alarm.pushedToSystemClock) return

        val handoffAtMillis = AlarmTiming.computeHandoffMillis(alarm.triggerAtMillis)

        if (handoffAtMillis <= now && allowImmediateClockLaunch) {
            cancelPendingHandoff(alarm.alarmId)
            launchClockHandoff(alarm)
            return
        }

        // For unreviewed alarms < 2h away, defer handoff so the user can review/skip first,
        // without exceeding triggerAtMillis.
        val effectiveWakeupMillis = AlarmTiming.computeEffectiveWakeupMillis(
            triggerAtMillis = alarm.triggerAtMillis,
            now = now,
            staggerOffsetMillis = staggerOffsetMillis
        )

        // Section 9.2: 30-day rolling OS registration horizon.
        // Alarms beyond 30 days are safely persisted in AlarmStore and will be promoted into
        // AlarmManager by AutoScheduleEngine/CalendarSyncWorker as they enter the 30-day window.
        // This avoids Android's hard limit of 500 active alarms per UID.
        if (!AlarmTiming.isWithinActiveOsHorizon(effectiveWakeupMillis, now)) {
            return
        }

        // Use an explicit internal BroadcastReceiver so Android 10-14+ BAL rules can be handled
        // reliably with direct launch (when overlay permission is granted) or high-priority
        // notification + full-screen intent fallback.
        val operationPi = PendingIntent.getBroadcast(
            context,
            alarm.alarmId,
            buildHandoffBroadcastIntent(alarm.alarmId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        scheduleExactWakeupSafely(effectiveWakeupMillis, operationPi)
    }

    private fun scheduleExactWakeupSafely(triggerAtMillis: Long, operationPi: PendingIntent) {
        val canExact = canScheduleExactAlarms()

        try {
            if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    operationPi
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    operationPi
                )
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                operationPi
            )
        }
    }

    fun cancelPendingHandoff(alarmId: Int) {
        val operationPi = PendingIntent.getBroadcast(
            context,
            alarmId,
            buildHandoffBroadcastIntent(alarmId),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (operationPi != null) {
            alarmManager.cancel(operationPi)
            operationPi.cancel()
        }
        context.getSystemService(NotificationManager::class.java)?.cancel(alarmId)
    }

    fun cancelPendingHandoffs(alarmIds: Collection<Int>) {
        alarmIds.forEach { cancelPendingHandoff(it) }
    }

    fun launchClockHandoff(alarm: ScheduledAlarm) {
        val now = System.currentTimeMillis()
        if (!AlarmTiming.canBeHandedOffToSystemClock(alarm.triggerAtMillis, now)) return
        context.startActivity(buildClockHandoffActivityIntent(alarm.alarmId))
    }

    companion object {
        fun buildSystemClockIntent(hour: Int, minute: Int, message: String): Intent {
            return Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, message)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        }
    }
}
