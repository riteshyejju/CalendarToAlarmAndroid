package com.example.calendartoalarm.alarm

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.calendartoalarm.R
import com.example.calendartoalarm.data.AlarmStore
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AlarmRingingService : Service() {

    private var mediaPlayer: MediaPlayer? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var currentActive: ActiveRingingAlarm? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoSilenceRunnable = Runnable {
        val active = currentActive
        if (active != null && !active.isTestAlarm) {
            AlarmStore(applicationContext).removeAlarmAndMarkSkipped(active.instanceKey)
            postMissedNotification(applicationContext, active)
        }
        AlarmRingingState.setActive(null)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)

        val next = intent?.let { parseActiveAlarm(it) }
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }

        if (next == null) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID_RINGING,
                buildMinimalNotification(),
                fgType
            )
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildRingingNotification(this, next)
        ServiceCompat.startForeground(this, NOTIFICATION_ID_RINGING, notification, fgType)

        val existing = currentActive
        if (existing != null && existing.alarmId == next.alarmId) {
            return START_NOT_STICKY
        }

        if (existing != null && existing.alarmId != next.alarmId && !existing.isTestAlarm) {
            AlarmStore(applicationContext).removeAlarmAndMarkSkipped(existing.instanceKey)
            postMissedNotification(applicationContext, existing)
        }

        currentActive = next
        AlarmRingingState.setActive(next)

        acquireWakeLock()
        startAudioAndVibration()
        mainHandler.removeCallbacks(autoSilenceRunnable)
        mainHandler.postDelayed(autoSilenceRunnable, AlarmTiming.AUTO_SILENCE_MILLIS)

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(autoSilenceRunnable)
        stopAudioAndVibration()
        releaseWakeLock()
        val finished = currentActive
        currentActive = null
        if (finished != null && AlarmRingingState.activeAlarm.value?.alarmId == finished.alarmId) {
            AlarmRingingState.setActive(null)
        }
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        releaseWakeLock()
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "CalendarToAlarm:AlarmRingingWakeLock"
        ).apply {
            setReferenceCounted(false)
            acquire(AlarmTiming.AUTO_SILENCE_MILLIS + 30_000L)
        }
    }

    private fun releaseWakeLock() {
        val wl = wakeLock
        wakeLock = null
        if (wl != null && wl.isHeld) {
            try {
                wl.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun startAudioAndVibration() {
        stopAudioAndVibration()

        val alarmAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val am = getSystemService(AudioManager::class.java)
        audioManager = am
        if (am != null) {
            val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(alarmAttrs)
                .build()
            audioFocusRequest = focusReq
            try {
                am.requestAudioFocus(focusReq)
            } catch (_: Exception) {
            }
        }

        val candidateUris = listOfNotNull(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        ).distinct()

        for (uri in candidateUris) {
            if (tryStartMediaPlayer(uri, alarmAttrs)) {
                break
            }
        }

        startVibration(alarmAttrs)
    }

    private fun tryStartMediaPlayer(uri: Uri, audioAttributes: AudioAttributes): Boolean {
        var player: MediaPlayer? = null
        return try {
            player = MediaPlayer().apply {
                setAudioAttributes(audioAttributes)
                setDataSource(this@AlarmRingingService, uri)
                isLooping = true
                prepare()
                start()
            }
            mediaPlayer = player
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to play alarm URI $uri", e)
            try {
                player?.release()
            } catch (_: Exception) {
            }
            false
        }
    }

    private fun startVibration(alarmAudioAttributes: AudioAttributes) {
        val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        } ?: return

        if (!vib.hasVibrator()) return
        vibrator = vib

        val effect = VibrationEffect.createWaveform(longArrayOf(0L, 600L, 400L, 600L, 800L), 0)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val vibAttrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_ALARM)
                    .build()
                vib.vibrate(effect, vibAttrs)
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(effect, alarmAudioAttributes)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start alarm vibration", e)
        }
    }

    private fun stopAudioAndVibration() {
        val player = mediaPlayer
        mediaPlayer = null
        if (player != null) {
            try {
                if (player.isPlaying) {
                    player.stop()
                }
                player.reset()
            } catch (_: Exception) {
            } finally {
                try {
                    player.release()
                } catch (_: Exception) {
                }
            }
        }

        val req = audioFocusRequest
        audioFocusRequest = null
        if (req != null) {
            try {
                audioManager?.abandonAudioFocusRequest(req)
            } catch (_: Exception) {
            }
        }

        val vib = vibrator
        vibrator = null
        try {
            vib?.cancel()
        } catch (_: Exception) {
        }
    }

    private fun buildMinimalNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ALARM_RINGING)
            .setSmallIcon(R.drawable.ic_notification_alarm)
            .setContentTitle("Calendar To Alarm")
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .build()
    }

    private fun parseActiveAlarm(intent: Intent): ActiveRingingAlarm? {
        if (!intent.hasExtra(EXTRA_ALARM_ID)) return null
        val alarmId = intent.getIntExtra(EXTRA_ALARM_ID, -1)
        val instanceKey = intent.getStringExtra(EXTRA_INSTANCE_KEY) ?: return null
        val eventTitle = intent.getStringExtra(EXTRA_EVENT_TITLE) ?: "Calendar Alarm"
        val calendarName = intent.getStringExtra(EXTRA_CALENDAR_DISPLAY_NAME) ?: ""
        val eventNotes = intent.getStringExtra(EXTRA_EVENT_NOTES) ?: ""
        val customDescription = intent.getStringExtra(EXTRA_CUSTOM_DESCRIPTION) ?: eventTitle
        val eventStartMillis = intent.getLongExtra(EXTRA_EVENT_START_MILLIS, 0L)
        val triggerAtMillis = intent.getLongExtra(EXTRA_TRIGGER_AT_MILLIS, System.currentTimeMillis())
        val isTestAlarm = intent.getBooleanExtra(EXTRA_IS_TEST_ALARM, false)
        return ActiveRingingAlarm(
            alarmId = alarmId,
            instanceKey = instanceKey,
            eventTitle = eventTitle,
            calendarDisplayName = calendarName,
            eventNotes = eventNotes,
            customDescription = customDescription,
            eventStartMillis = eventStartMillis,
            triggerAtMillis = triggerAtMillis,
            isTestAlarm = isTestAlarm
        )
    }

    companion object {
        private const val TAG = "AlarmRingingService"
        const val TEST_ALARM_ID = -999
        const val NOTIFICATION_ID_RINGING = 0x7FFF0001
        const val CHANNEL_ALARM_RINGING = "alarm_ringing_channel"
        const val CHANNEL_ALARM_MISSED = "alarm_missed_channel"

        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_INSTANCE_KEY = "extra_instance_key"
        const val EXTRA_EVENT_TITLE = "extra_event_title"
        const val EXTRA_CALENDAR_DISPLAY_NAME = "extra_calendar_display_name"
        const val EXTRA_EVENT_NOTES = "extra_event_notes"
        const val EXTRA_CUSTOM_DESCRIPTION = "extra_custom_description"
        const val EXTRA_EVENT_START_MILLIS = "extra_event_start_millis"
        const val EXTRA_TRIGGER_AT_MILLIS = "extra_trigger_at_millis"
        const val EXTRA_IS_TEST_ALARM = "extra_is_test_alarm"

        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val ringingChannel = NotificationChannel(
                CHANNEL_ALARM_RINGING,
                "Ringing Alarms",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Full-screen alert while a calendar alarm is ringing."
                setSound(null, null)
                enableVibration(false)
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val missedChannel = NotificationChannel(
                CHANNEL_ALARM_MISSED,
                "Missed Alarms",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifications shown after an alarm times out or is replaced."
            }
            nm.createNotificationChannel(ringingChannel)
            nm.createNotificationChannel(missedChannel)
        }

        fun buildRingingNotification(context: Context, active: ActiveRingingAlarm): Notification {
            ensureChannels(context)
            val nm = context.getSystemService(NotificationManager::class.java)
            val fullScreenPi = PendingIntent.getActivity(
                context,
                active.alarmId,
                AlarmRingingActivity.buildIntent(context, active),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val dismissIntent = Intent(context, AlarmReceiver::class.java).apply {
                action = AlarmReceiver.ACTION_DISMISS_ALARM
                putExtra(AlarmReceiver.EXTRA_ALARM_ID, active.alarmId)
                putExtra(AlarmReceiver.EXTRA_INSTANCE_KEY, active.instanceKey)
                putExtra(AlarmReceiver.EXTRA_IS_TEST_ALARM, active.isTestAlarm)
            }
            val dismissPi = PendingIntent.getBroadcast(
                context,
                active.alarmId xor 0x20000000,
                dismissIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val label = active.customDescription.ifBlank { active.eventTitle }
            val contentText = if (active.isTestAlarm) {
                "Test alarm ringing • Tap to open"
            } else {
                "Event at ${formatShortTime(active.eventStartMillis)} • Tap to open"
            }

            val builder = NotificationCompat.Builder(context, CHANNEL_ALARM_RINGING)
                .setSmallIcon(R.drawable.ic_notification_alarm)
                .setContentTitle(label)
                .setContentText(contentText)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .setSilent(true)
                .setContentIntent(fullScreenPi)
                .addAction(0, "Dismiss", dismissPi)

            if (!active.isTestAlarm) {
                val snoozeIntent = Intent(context, AlarmReceiver::class.java).apply {
                    action = AlarmReceiver.ACTION_SNOOZE_ALARM
                    putExtra(AlarmReceiver.EXTRA_ALARM_ID, active.alarmId)
                    putExtra(AlarmReceiver.EXTRA_SNOOZE_MINUTES, AlarmTiming.DEFAULT_SNOOZE_MINUTES)
                }
                val snoozePi = PendingIntent.getBroadcast(
                    context,
                    active.alarmId xor 0x40000000,
                    snoozeIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(0, "Snooze ${AlarmTiming.DEFAULT_SNOOZE_MINUTES}m", snoozePi)
            }

            val canFullScreen = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
                (nm != null && nm.canUseFullScreenIntent())
            if (canFullScreen) {
                builder.setFullScreenIntent(fullScreenPi, true)
            }

            return builder.build()
        }

        fun postMissedNotification(context: Context, active: ActiveRingingAlarm) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return
            }
            ensureChannels(context)
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val label = active.customDescription.ifBlank { active.eventTitle }
            val notification = NotificationCompat.Builder(context, CHANNEL_ALARM_MISSED)
                .setSmallIcon(R.drawable.ic_notification_alarm)
                .setContentTitle("Missed alarm: ${active.eventTitle}")
                .setContentText("$label (${formatShortTime(active.triggerAtMillis)})")
                .setAutoCancel(true)
                .build()
            nm.notify(active.alarmId, notification)
        }

        fun buildActiveFromScheduled(alarm: ScheduledAlarm): ActiveRingingAlarm {
            return ActiveRingingAlarm(
                alarmId = alarm.alarmId,
                instanceKey = alarm.instanceKey,
                eventTitle = alarm.eventTitle,
                calendarDisplayName = alarm.calendarDisplayName,
                eventNotes = alarm.eventNotes,
                customDescription = alarm.customDescription,
                eventStartMillis = alarm.eventStartMillis,
                triggerAtMillis = alarm.triggerAtMillis,
                isTestAlarm = false
            )
        }

        fun buildTestActiveAlarm(now: Long = System.currentTimeMillis()): ActiveRingingAlarm {
            val formatted = AlarmTiming.formatDefaultAlarmDescription("Test Calendar Alarm", now)
            return ActiveRingingAlarm(
                alarmId = TEST_ALARM_ID,
                instanceKey = "test_alarm",
                eventTitle = "Test Calendar Alarm",
                calendarDisplayName = "Test Ring",
                eventNotes = "Preview of how Calendar To Alarm rings when an event alarm triggers.",
                customDescription = formatted,
                eventStartMillis = now,
                triggerAtMillis = now,
                isTestAlarm = true
            )
        }

        private fun buildServiceIntent(context: Context, active: ActiveRingingAlarm): Intent {
            return Intent(context, AlarmRingingService::class.java).apply {
                putExtra(EXTRA_ALARM_ID, active.alarmId)
                putExtra(EXTRA_INSTANCE_KEY, active.instanceKey)
                putExtra(EXTRA_EVENT_TITLE, active.eventTitle)
                putExtra(EXTRA_CALENDAR_DISPLAY_NAME, active.calendarDisplayName)
                putExtra(EXTRA_EVENT_NOTES, active.eventNotes)
                putExtra(EXTRA_CUSTOM_DESCRIPTION, active.customDescription)
                putExtra(EXTRA_EVENT_START_MILLIS, active.eventStartMillis)
                putExtra(EXTRA_TRIGGER_AT_MILLIS, active.triggerAtMillis)
                putExtra(EXTRA_IS_TEST_ALARM, active.isTestAlarm)
            }
        }

        fun startRinging(context: Context, alarm: ScheduledAlarm) {
            val active = buildActiveFromScheduled(alarm)
            ContextCompat.startForegroundService(context, buildServiceIntent(context, active))
        }

        fun startTestRing(context: Context): ActiveRingingAlarm {
            val active = buildTestActiveAlarm()
            ContextCompat.startForegroundService(context, buildServiceIntent(context, active))
            return active
        }

        fun dismissAlarm(
            context: Context,
            alarmId: Int,
            instanceKey: String? = null,
            isTestAlarm: Boolean = false
        ) {
            if (!isTestAlarm) {
                val store = AlarmStore(context)
                val resolvedKey = instanceKey ?: store.findAlarmById(alarmId)?.instanceKey
                if (resolvedKey != null) {
                    store.removeAlarmAndMarkSkipped(resolvedKey)
                }
                AlarmScheduler(context).cancelOsAlarmOnly(alarmId)
            }
            stopRinging(context)
        }

        fun snoozeAlarm(
            context: Context,
            alarmId: Int,
            snoozeMinutes: Int = AlarmTiming.DEFAULT_SNOOZE_MINUTES
        ) {
            val store = AlarmStore(context)
            val existing = store.findAlarmById(alarmId)
            if (existing != null) {
                val snoozeAt = AlarmTiming.computeSnoozeTriggerMillis(
                    System.currentTimeMillis(),
                    snoozeMinutes
                )
                val updated = existing.copy(
                    triggerAtMillis = snoozeAt,
                    isReviewedByUser = true,
                    isSnoozed = true
                )
                store.saveOrUpdateAlarm(updated)
                AlarmScheduler(context).scheduleAlarm(updated)
            }
            stopRinging(context)
        }

        fun stopRinging(context: Context) {
            AlarmRingingState.setActive(null)
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID_RINGING)
            context.stopService(Intent(context, AlarmRingingService::class.java))
        }

        private fun formatShortTime(millis: Long): String {
            return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(millis))
        }
    }
}
