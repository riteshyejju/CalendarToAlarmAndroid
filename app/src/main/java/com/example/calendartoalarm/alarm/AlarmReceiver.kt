package com.example.calendartoalarm.alarm

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.calendartoalarm.R
import com.example.calendartoalarm.data.AlarmStore
import com.example.calendartoalarm.model.ScheduledAlarm
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_HANDOFF_TO_CLOCK) return

        val alarmId = intent.getIntExtra(EXTRA_ALARM_ID, -1)
        val store = AlarmStore(context)
        val alarm = store.findAlarmById(alarmId) ?: return
        if (alarm.pushedToSystemClock) return

        val now = System.currentTimeMillis()
        if (alarm.triggerAtMillis <= now) {
            store.removeAlarmById(alarmId)
            return
        }

        val scheduler = AlarmScheduler(context)
        val canLaunchDirectly = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            Settings.canDrawOverlays(context)

        if (canLaunchDirectly) {
            try {
                scheduler.launchClockHandoff(alarm)
                return
            } catch (_: Exception) {
                // Fall back to notification with full-screen intent below
            }
        }

        postHandoffNotification(context, scheduler, alarm)
    }

    private fun postHandoffNotification(
        context: Context,
        scheduler: AlarmScheduler,
        alarm: ScheduledAlarm
    ) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        ensureNotificationChannel(nm)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasNotifPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasNotifPerm) return
        }

        val handoffPi = PendingIntent.getActivity(
            context,
            alarm.alarmId,
            scheduler.buildClockHandoffActivityIntent(alarm.alarmId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val formattedTime = SimpleDateFormat("h:mm a", Locale.getDefault())
            .format(Date(alarm.triggerAtMillis))

        val builder = NotificationCompat.Builder(context, CHANNEL_CLOCK_HANDOFF)
            .setSmallIcon(R.drawable.ic_notification_alarm)
            .setContentTitle("Set Clock Alarm: ${alarm.eventTitle}")
            .setContentText("Alarm for $formattedTime — tap to add to Clock app")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(handoffPi)
            .addAction(0, "Set in Clock App", handoffPi)

        val canFullScreen = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            nm.canUseFullScreenIntent()
        if (canFullScreen) {
            builder.setFullScreenIntent(handoffPi, true)
        }

        nm.notify(alarm.alarmId, builder.build())
    }

    private fun ensureNotificationChannel(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_CLOCK_HANDOFF,
                "Alarm Handoff",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Prompts to transfer upcoming calendar alarms into the system Clock app."
            }
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        const val ACTION_HANDOFF_TO_CLOCK = "com.example.calendartoalarm.ACTION_HANDOFF_TO_CLOCK"
        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val CHANNEL_CLOCK_HANDOFF = "clock_handoff_channel"
    }
}
