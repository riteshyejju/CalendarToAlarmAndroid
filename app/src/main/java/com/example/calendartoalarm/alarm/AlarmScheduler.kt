package com.example.calendartoalarm.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.AlarmClock
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm
import java.util.Calendar

class AlarmScheduler(private val context: Context) {
    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun scheduleOrHandoff(alarm: ScheduledAlarm, allowImmediateClockLaunch: Boolean) {
        val now = System.currentTimeMillis()
        if (alarm.triggerAtMillis <= now || alarm.pushedToSystemClock) return

        val handoffAtMillis = AlarmTiming.computeHandoffMillis(alarm.triggerAtMillis)

        if (handoffAtMillis <= now && allowImmediateClockLaunch) {
            cancelPendingHandoff(alarm.alarmId)
            launchClockHandoff(alarm)
            return
        }

        // For unreviewed alarms < 2h away, defer handoff slightly so the user can review/skip first,
        // without exceeding triggerAtMillis.
        val effectiveWakeupMillis = if (handoffAtMillis <= now) {
            minOf(now + AlarmTiming.MIN_DELAY_FOR_UNREVIEWED_MILLIS, alarm.triggerAtMillis - 5_000L)
                .coerceAtLeast(now + 1_000L)
        } else {
            handoffAtMillis
        }

        // Section 9.2: 30-day rolling OS registration horizon.
        // Alarms beyond 30 days are safely persisted in AlarmStore and will be promoted into
        // AlarmManager by AutoScheduleEngine/CalendarSyncWorker as they enter the 30-day window.
        // This avoids Android's hard limit of 500 active alarms per UID.
        if (!AlarmTiming.isWithinActiveOsHorizon(effectiveWakeupMillis, now)) {
            return
        }

        val cal = Calendar.getInstance().apply { timeInMillis = alarm.triggerAtMillis }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)

        val handoffActivityIntent = Intent(context, ClockHandoffActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(ClockHandoffActivity.EXTRA_ALARM_ID, alarm.alarmId)
            putExtra(ClockHandoffActivity.EXTRA_TRIGGER_AT_MILLIS, alarm.triggerAtMillis)
            putExtra(ClockHandoffActivity.EXTRA_HOUR, hour)
            putExtra(ClockHandoffActivity.EXTRA_MINUTE, minute)
            putExtra(ClockHandoffActivity.EXTRA_MESSAGE, alarm.customDescription)
        }

        // Direct Activity PendingIntent is exempt from Android 10-14 background activity start restrictions
        val operationPi = PendingIntent.getActivity(
            context,
            alarm.alarmId,
            handoffActivityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        scheduleExactWakeupSafely(effectiveWakeupMillis, operationPi)
    }

    private fun scheduleExactWakeupSafely(triggerAtMillis: Long, operationPi: PendingIntent) {
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }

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
        val handoffIntent = Intent(context, ClockHandoffActivity::class.java)
        val operationPi = PendingIntent.getActivity(
            context,
            alarmId,
            handoffIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(operationPi)
    }

    fun cancelPendingHandoffs(alarmIds: Collection<Int>) {
        alarmIds.forEach { cancelPendingHandoff(it) }
    }

    fun launchClockHandoff(alarm: ScheduledAlarm) {
        val now = System.currentTimeMillis()
        if (alarm.triggerAtMillis <= now) return

        val calendar = Calendar.getInstance().apply {
            timeInMillis = alarm.triggerAtMillis
        }
        val hour = calendar.get(Calendar.HOUR_OF_DAY)
        val minute = calendar.get(Calendar.MINUTE)

        val handoffActivityIntent = Intent(context, ClockHandoffActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(ClockHandoffActivity.EXTRA_ALARM_ID, alarm.alarmId)
            putExtra(ClockHandoffActivity.EXTRA_TRIGGER_AT_MILLIS, alarm.triggerAtMillis)
            putExtra(ClockHandoffActivity.EXTRA_HOUR, hour)
            putExtra(ClockHandoffActivity.EXTRA_MINUTE, minute)
            putExtra(ClockHandoffActivity.EXTRA_MESSAGE, alarm.customDescription)
        }
        context.startActivity(handoffActivityIntent)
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
