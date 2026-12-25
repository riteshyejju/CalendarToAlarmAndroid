package com.example.calendartoalarm.alarm

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm
import com.example.calendartoalarm.ui.MainActivity

class AlarmScheduler(private val context: Context) {
    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun canScheduleExactAlarms(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
    }

    fun buildAlarmTriggerBroadcastIntent(alarmId: Int): Intent {
        return Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_ALARM_TRIGGER
            putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarmId)
        }
    }

    /**
     * Registers the alarm directly with AlarmManager.setAlarmClock (or setAndAllowWhileIdle
     * fallback if exact alarms are disallowed) within the rolling 30-day OS horizon.
     * Returns true if registered with the OS, or false if expired or queued beyond 30 days.
     */
    fun scheduleAlarm(
        alarm: ScheduledAlarm,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        if (alarm.triggerAtMillis <= now) {
            cancelOsAlarmOnly(alarm.alarmId)
            return false
        }

        if (!AlarmTiming.isWithinActiveOsHorizon(alarm.triggerAtMillis, now)) {
            cancelAlarm(alarm.alarmId)
            return false
        }

        val operationPi = PendingIntent.getBroadcast(
            context,
            alarm.alarmId,
            buildAlarmTriggerBroadcastIntent(alarm.alarmId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val showIntent = PendingIntent.getActivity(
            context,
            alarm.alarmId,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        if (canScheduleExactAlarms()) {
            try {
                val alarmClockInfo = AlarmManager.AlarmClockInfo(alarm.triggerAtMillis, showIntent)
                alarmManager.setAlarmClock(alarmClockInfo, operationPi)
            } catch (_: SecurityException) {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    alarm.triggerAtMillis,
                    operationPi
                )
            }
        } else {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                alarm.triggerAtMillis,
                operationPi
            )
        }
        return true
    }

    /**
     * Ensures only the nearest MAX_ACTIVE_OS_ALARMS alarms within the rolling 30-day horizon
     * are registered in AlarmManager, cancelling any extra OS registrations.
     */
    fun rescheduleUpcomingAlarms(
        alarms: List<ScheduledAlarm>,
        now: Long = System.currentTimeMillis()
    ) {
        val sorted = alarms.sortedBy { it.triggerAtMillis }
        val activeAlarms = sorted
            .filter {
                it.triggerAtMillis > now &&
                    AlarmTiming.isWithinActiveOsHorizon(it.triggerAtMillis, now)
            }
            .take(AlarmTiming.MAX_ACTIVE_OS_ALARMS)
        val activeIds = activeAlarms.mapTo(mutableSetOf()) { it.alarmId }

        for (alarm in activeAlarms) {
            scheduleAlarm(alarm, now)
        }

        for (alarm in sorted) {
            if (alarm.alarmId !in activeIds) {
                cancelOsAlarmOnly(alarm.alarmId)
            }
        }
    }

    /**
     * Cancels any AlarmManager PendingIntent (including legacy v1.0.2 handoff broadcasts)
     * and any notification associated with alarmId, without touching an active ringing alarm.
     */
    fun cancelOsAlarmOnly(alarmId: Int) {
        val triggerPi = PendingIntent.getBroadcast(
            context,
            alarmId,
            buildAlarmTriggerBroadcastIntent(alarmId),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (triggerPi != null) {
            alarmManager.cancel(triggerPi)
            triggerPi.cancel()
        }

        val legacyHandoffIntent = Intent(context, AlarmReceiver::class.java).apply {
            action = LEGACY_ACTION_HANDOFF_TO_CLOCK
            putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarmId)
        }
        val legacyPi = PendingIntent.getBroadcast(
            context,
            alarmId,
            legacyHandoffIntent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (legacyPi != null) {
            alarmManager.cancel(legacyPi)
            legacyPi.cancel()
        }

        context.getSystemService(NotificationManager::class.java)?.cancel(alarmId)
    }

    fun cancelAlarm(alarmId: Int) {
        cancelOsAlarmOnly(alarmId)
        if (AlarmRingingState.activeAlarm.value?.alarmId == alarmId) {
            AlarmRingingService.stopRinging(context)
        }
    }

    fun cancelAlarms(alarmIds: Collection<Int>) {
        alarmIds.forEach { cancelAlarm(it) }
    }

    companion object {
        private const val LEGACY_ACTION_HANDOFF_TO_CLOCK =
            "com.example.calendartoalarm.ACTION_HANDOFF_TO_CLOCK"
    }
}
