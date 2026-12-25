package com.example.calendartoalarm.alarm

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.example.calendartoalarm.data.AlarmStore
import com.example.calendartoalarm.model.AlarmTiming
import java.util.Calendar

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

        val alarmId = intent.getIntExtra(EXTRA_ALARM_ID, -1)
        val nm = getSystemService(NotificationManager::class.java)
        val store = AlarmStore(this)
        val existingAlarm = store.findAlarmById(alarmId)

        // If alarm was canceled/skipped or already pushed to the Clock app, do not dispatch
        if (existingAlarm == null || existingAlarm.pushedToSystemClock) {
            nm?.cancel(alarmId)
            finish()
            return
        }

        val now = System.currentTimeMillis()
        if (existingAlarm.triggerAtMillis <= now) {
            // Target alarm timestamp already elapsed; remove so it is not set for tomorrow
            store.removeAlarmById(alarmId)
            nm?.cancel(alarmId)
            finish()
            return
        }

        if (!AlarmTiming.canBeHandedOffToSystemClock(existingAlarm.triggerAtMillis, now)) {
            AlarmScheduler(this).scheduleOrHandoff(
                alarm = existingAlarm,
                allowImmediateClockLaunch = false
            )
            nm?.cancel(alarmId)
            finish()
            return
        }

        // Compute hour/minute at handoff time in the current local timezone to avoid DST/timezone drift
        val cal = Calendar.getInstance().apply { timeInMillis = existingAlarm.triggerAtMillis }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val message = existingAlarm.customDescription.ifBlank {
            AlarmTiming.formatDefaultAlarmDescription(
                existingAlarm.eventTitle,
                existingAlarm.eventStartMillis
            )
        }

        try {
            val clockIntent = AlarmScheduler.buildSystemClockIntent(hour, minute, message)
            startActivity(clockIntent)
            store.markPushedToSystemClock(alarmId)
            nm?.cancel(alarmId)
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "Failed to hand off alarm $alarmId to system Clock app", e)
            Toast.makeText(
                applicationContext,
                "Could not open Clock app to set alarm.",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to hand off alarm $alarmId to system Clock app", e)
            Toast.makeText(
                applicationContext,
                "Could not open Clock app to set alarm.",
                Toast.LENGTH_LONG
            ).show()
        }

        finish()
    }

    companion object {
        private const val TAG = "ClockHandoffActivity"
        const val EXTRA_ALARM_ID = "extra_alarm_id"
    }
}
