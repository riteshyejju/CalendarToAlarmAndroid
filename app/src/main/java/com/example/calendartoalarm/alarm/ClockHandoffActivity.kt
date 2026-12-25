package com.example.calendartoalarm.alarm

import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import com.example.calendartoalarm.data.AlarmStore

class ClockHandoffActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        val alarmId = intent.getIntExtra(EXTRA_ALARM_ID, 0)
        val triggerAtMillis = intent.getLongExtra(EXTRA_TRIGGER_AT_MILLIS, 0L)
        val hour = intent.getIntExtra(EXTRA_HOUR, 0)
        val minute = intent.getIntExtra(EXTRA_MINUTE, 0)
        val message = intent.getStringExtra(EXTRA_MESSAGE) ?: "Calendar Event"

        val store = AlarmStore(this)
        val existingAlarm = store.getAlarms().find { it.alarmId == alarmId }

        // If alarm was canceled/skipped or already pushed to the Clock app, do not dispatch
        if (existingAlarm == null || existingAlarm.pushedToSystemClock) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.cancel(alarmId)
            finish()
            return
        }

        val now = System.currentTimeMillis()

        if (triggerAtMillis > now) {
            try {
                val clockIntent = AlarmScheduler.buildSystemClockIntent(hour, minute, message)
                startActivity(clockIntent)
                store.markPushedToSystemClock(alarmId)
            } catch (_: Exception) {
            }
        } else {
            // Target alarm timestamp already elapsed; remove so it is not set for tomorrow
            store.removeAlarmById(alarmId)
        }

        val nm = getSystemService(NotificationManager::class.java)
        nm.cancel(alarmId)

        finish()
    }

    companion object {
        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_TRIGGER_AT_MILLIS = "extra_trigger_at_millis"
        const val EXTRA_HOUR = "extra_hour"
        const val EXTRA_MINUTE = "extra_minute"
        const val EXTRA_MESSAGE = "extra_message"
    }
}
