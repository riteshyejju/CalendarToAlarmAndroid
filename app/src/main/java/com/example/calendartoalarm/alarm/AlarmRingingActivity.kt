package com.example.calendartoalarm.alarm

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.calendartoalarm.model.AlarmTiming
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AlarmRingingActivity : ComponentActivity() {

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
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_ALARM

        val fallbackAlarm = parseFallbackAlarm(intent)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val activeAlarm by AlarmRingingState.activeAlarm.collectAsState()
                var sawActiveState by remember { mutableStateOf(activeAlarm != null) }

                LaunchedEffect(activeAlarm) {
                    if (activeAlarm != null) {
                        sawActiveState = true
                    } else if (sawActiveState || fallbackAlarm == null) {
                        finish()
                    }
                }

                val displayed = activeAlarm ?: fallbackAlarm

                BackHandler(enabled = true) {
                    // Require an explicit Dismiss or Snooze action
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    if (displayed != null) {
                        AlarmRingingScreen(
                            alarm = displayed,
                            onDismiss = {
                                AlarmRingingService.dismissAlarm(
                                    context = this@AlarmRingingActivity,
                                    alarmId = displayed.alarmId,
                                    instanceKey = displayed.instanceKey,
                                    isTestAlarm = displayed.isTestAlarm
                                )
                                finish()
                            },
                            onSnooze = { minutes ->
                                AlarmRingingService.snoozeAlarm(
                                    context = this@AlarmRingingActivity,
                                    alarmId = displayed.alarmId,
                                    snoozeMinutes = minutes
                                )
                                Toast.makeText(
                                    this@AlarmRingingActivity,
                                    "Snoozed for $minutes minutes",
                                    Toast.LENGTH_SHORT
                                ).show()
                                finish()
                            }
                        )
                    }
                }
            }
        }
    }

    private fun parseFallbackAlarm(intent: Intent?): ActiveRingingAlarm? {
        if (intent == null || !intent.hasExtra(AlarmRingingService.EXTRA_ALARM_ID)) return null
        val instanceKey = intent.getStringExtra(AlarmRingingService.EXTRA_INSTANCE_KEY) ?: return null
        val eventTitle = intent.getStringExtra(AlarmRingingService.EXTRA_EVENT_TITLE) ?: "Calendar Alarm"
        return ActiveRingingAlarm(
            alarmId = intent.getIntExtra(AlarmRingingService.EXTRA_ALARM_ID, -1),
            instanceKey = instanceKey,
            eventTitle = eventTitle,
            calendarDisplayName = intent.getStringExtra(AlarmRingingService.EXTRA_CALENDAR_DISPLAY_NAME) ?: "",
            eventNotes = intent.getStringExtra(AlarmRingingService.EXTRA_EVENT_NOTES) ?: "",
            customDescription = intent.getStringExtra(AlarmRingingService.EXTRA_CUSTOM_DESCRIPTION) ?: eventTitle,
            eventStartMillis = intent.getLongExtra(AlarmRingingService.EXTRA_EVENT_START_MILLIS, 0L),
            triggerAtMillis = intent.getLongExtra(
                AlarmRingingService.EXTRA_TRIGGER_AT_MILLIS,
                System.currentTimeMillis()
            ),
            isTestAlarm = intent.getBooleanExtra(AlarmRingingService.EXTRA_IS_TEST_ALARM, false)
        )
    }

    companion object {
        fun buildIntent(context: Context, alarm: ActiveRingingAlarm): Intent {
            return Intent(context, AlarmRingingActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(AlarmRingingService.EXTRA_ALARM_ID, alarm.alarmId)
                putExtra(AlarmRingingService.EXTRA_INSTANCE_KEY, alarm.instanceKey)
                putExtra(AlarmRingingService.EXTRA_EVENT_TITLE, alarm.eventTitle)
                putExtra(AlarmRingingService.EXTRA_CALENDAR_DISPLAY_NAME, alarm.calendarDisplayName)
                putExtra(AlarmRingingService.EXTRA_EVENT_NOTES, alarm.eventNotes)
                putExtra(AlarmRingingService.EXTRA_CUSTOM_DESCRIPTION, alarm.customDescription)
                putExtra(AlarmRingingService.EXTRA_EVENT_START_MILLIS, alarm.eventStartMillis)
                putExtra(AlarmRingingService.EXTRA_TRIGGER_AT_MILLIS, alarm.triggerAtMillis)
                putExtra(AlarmRingingService.EXTRA_IS_TEST_ALARM, alarm.isTestAlarm)
            }
        }
    }
}

@Composable
private fun AlarmRingingScreen(
    alarm: ActiveRingingAlarm,
    onDismiss: () -> Unit,
    onSnooze: (Int) -> Unit
) {
    val timeFormatter = remember { SimpleDateFormat("h:mm a", Locale.getDefault()) }
    val dateFormatter = remember { SimpleDateFormat("EEEE, MMM d, yyyy", Locale.getDefault()) }
    val badgeText = if (alarm.isTestAlarm) {
        "TEST ALARM"
    } else {
        alarm.calendarDisplayName.ifBlank { "CALENDAR ALARM" }.uppercase(Locale.getDefault())
    }
    val labelText = alarm.customDescription.ifBlank { alarm.eventTitle }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 24.dp)
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = timeFormatter.format(Date(alarm.triggerAtMillis)),
                style = MaterialTheme.typography.displayLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = dateFormatter.format(Date(alarm.triggerAtMillis)),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = labelText,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            if (!alarm.isTestAlarm && alarm.eventStartMillis > 0L) {
                Text(
                    text = "Event starts at ${timeFormatter.format(Date(alarm.eventStartMillis))}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            if (alarm.eventNotes.isNotBlank()) {
                Text(
                    text = alarm.eventNotes,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
            ) {
                Text(
                    text = "Dismiss",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }

            if (!alarm.isTestAlarm) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = { onSnooze(AlarmTiming.SHORT_SNOOZE_MINUTES) },
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                    ) {
                        Text("Snooze ${AlarmTiming.SHORT_SNOOZE_MINUTES}m")
                    }
                    FilledTonalButton(
                        onClick = { onSnooze(AlarmTiming.DEFAULT_SNOOZE_MINUTES) },
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                    ) {
                        Text("Snooze ${AlarmTiming.DEFAULT_SNOOZE_MINUTES}m")
                    }
                }
            }
        }
    }
}
