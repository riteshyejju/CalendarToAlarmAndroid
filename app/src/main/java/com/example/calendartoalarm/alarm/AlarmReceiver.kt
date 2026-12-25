package com.example.calendartoalarm.alarm

import android.Manifest
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.calendartoalarm.data.AlarmStore
import com.example.calendartoalarm.model.AlarmTiming

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val alarmId = intent.getIntExtra(EXTRA_ALARM_ID, -1)
        when (intent.action) {
            ACTION_ALARM_TRIGGER -> handleAlarmTrigger(context, alarmId)
            ACTION_DISMISS_ALARM -> {
                val instanceKey = intent.getStringExtra(EXTRA_INSTANCE_KEY)
                val isTestAlarm = intent.getBooleanExtra(EXTRA_IS_TEST_ALARM, false)
                AlarmRingingService.dismissAlarm(context, alarmId, instanceKey, isTestAlarm)
            }
            ACTION_SNOOZE_ALARM -> {
                val snoozeMinutes = intent.getIntExtra(
                    EXTRA_SNOOZE_MINUTES,
                    AlarmTiming.DEFAULT_SNOOZE_MINUTES
                )
                AlarmRingingService.snoozeAlarm(context, alarmId, snoozeMinutes)
            }
        }
    }

    private fun handleAlarmTrigger(context: Context, alarmId: Int) {
        val store = AlarmStore(context)
        val alarm = store.findAlarmById(alarmId) ?: return
        val now = System.currentTimeMillis()
        if (now - alarm.triggerAtMillis > AlarmTiming.STALE_TRIGGER_MAX_AGE_MILLIS) {
            store.removeAlarmById(alarmId)
            return
        }

        try {
            AlarmRingingService.startRinging(context, alarm)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start AlarmRingingService for alarm $alarmId; posting fallback notification", e)
            val active = AlarmRingingService.buildActiveFromScheduled(alarm)
            AlarmRingingState.setActive(active)
            postFallbackNotification(context, active)
        }
    }

    private fun postFallbackNotification(context: Context, active: ActiveRingingAlarm) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val notification = AlarmRingingService.buildRingingNotification(context, active)
        nm.notify(AlarmRingingService.NOTIFICATION_ID_RINGING, notification)
    }

    companion object {
        private const val TAG = "AlarmReceiver"
        const val ACTION_ALARM_TRIGGER = "com.example.calendartoalarm.ACTION_ALARM_TRIGGER"
        const val ACTION_DISMISS_ALARM = "com.example.calendartoalarm.ACTION_DISMISS_ALARM"
        const val ACTION_SNOOZE_ALARM = "com.example.calendartoalarm.ACTION_SNOOZE_ALARM"

        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_INSTANCE_KEY = "extra_instance_key"
        const val EXTRA_IS_TEST_ALARM = "extra_is_test_alarm"
        const val EXTRA_SNOOZE_MINUTES = "extra_snooze_minutes"
    }
}
