package com.example.calendartoalarm.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.calendartoalarm.data.AlarmStore

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val store = AlarmStore(context)
        val scheduler = AlarmScheduler(context)
        val now = System.currentTimeMillis()

        when (intent.action) {
            ACTION_HANDOFF_TO_CLOCK -> {
                val alarmId = intent.getIntExtra(EXTRA_ALARM_ID, 0)
                val alarm = store.getAlarms().find { it.alarmId == alarmId } ?: return
                if (alarm.pushedToSystemClock) return

                if (alarm.triggerAtMillis <= now) {
                    store.removeAlarmById(alarmId)
                    return
                }

                scheduler.launchClockHandoff(alarm)
            }

            Intent.ACTION_BOOT_COMPLETED -> {
                store.pruneExpiredAlarms(now)
                store.getAlarms().forEach { alarm ->
                    if (!alarm.pushedToSystemClock && alarm.triggerAtMillis > now) {
                        scheduler.scheduleOrHandoff(
                            alarm = alarm,
                            allowImmediateClockLaunch = false
                        )
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_HANDOFF_TO_CLOCK = "com.example.calendartoalarm.ACTION_HANDOFF_TO_CLOCK"
        const val EXTRA_ALARM_ID = "extra_alarm_id"
    }
}
