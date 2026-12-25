package com.example.calendartoalarm.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.calendartoalarm.alarm.AlarmScheduler
import com.example.calendartoalarm.alarm.CalendarSyncWorker
import com.example.calendartoalarm.data.AlarmStore
import com.example.calendartoalarm.data.AutoScheduleEngine
import com.example.calendartoalarm.data.CalendarRepository
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CalendarSyncWorker.enqueuePeriodicWork(this)

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    CalendarToAlarmScreen()
                }
            }
        }
    }
}

@Composable
fun CalendarToAlarmScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember { CalendarRepository(context) }
    val alarmStore = remember { AlarmStore(context) }
    val alarmScheduler = remember { AlarmScheduler(context) }
    val autoEngine = remember { AutoScheduleEngine(context) }

    var selectedLookaheadDays by remember { mutableLongStateOf(alarmStore.getLookaheadDays()) }
    var scheduledAlarms by remember { mutableStateOf(alarmStore.getAlarms()) }
    var reviewQueue by remember { mutableStateOf<List<ScheduledAlarm>>(emptyList()) }
    var currentIndex by remember { mutableIntStateOf(0) }
    var isSyncing by remember { mutableStateOf(false) }
    var hasCheckedOnce by remember { mutableStateOf(false) }
    var postHandoffCancelTarget by remember { mutableStateOf<ScheduledAlarm?>(null) }

    val currentReviewAlarm = reviewQueue.getOrNull(currentIndex)

    var minutesBeforeText by remember(currentReviewAlarm?.instanceKey) {
        mutableStateOf((currentReviewAlarm?.minutesBefore ?: 20).toString())
    }
    var alarmDescriptionText by remember(currentReviewAlarm?.instanceKey) {
        mutableStateOf(currentReviewAlarm?.customDescription ?: "")
    }

    // Section 9.3: Series-level recurrence identification
    val currentEventId = remember(currentReviewAlarm?.instanceKey) {
        currentReviewAlarm?.let { AlarmTiming.parseEventIdFromKey(it.instanceKey) }
    }
    val sameSeriesUpcoming = remember(currentReviewAlarm?.instanceKey, reviewQueue) {
        if (currentEventId != null) {
            reviewQueue.filter { AlarmTiming.parseEventIdFromKey(it.instanceKey) == currentEventId }
        } else emptyList()
    }
    var applyToSeries by remember(currentReviewAlarm?.instanceKey) { mutableStateOf(false) }

    fun refreshAndLoadReviewQueue(loadUnreviewedIntoWizard: Boolean) {
        scope.launch {
            isSyncing = true
            repository.requestImmediateSync()
            delay(1200L)
            autoEngine.syncAndAutoScheduleDefaults(lookaheadDays = selectedLookaheadDays)
            val allAlarms = alarmStore.getAlarms()
            scheduledAlarms = allAlarms
            if (loadUnreviewedIntoWizard) {
                reviewQueue = allAlarms.filter { !it.isReviewedByUser }
                currentIndex = 0
                hasCheckedOnce = true
            }
            isSyncing = false
        }
    }

    // Refresh UI on returning to foreground (e.g. from Clock app or handoff)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val alarms = alarmStore.getAlarms()
                scheduledAlarms = alarms
                if (hasCheckedOnce) {
                    reviewQueue = alarms.filter { !it.isReviewedByUser }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Startup scan if READ_CALENDAR permission is already granted
    LaunchedEffect(Unit) {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            refreshAndLoadReviewQueue(loadUnreviewedIntoWizard = false)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val calendarGranted = grants[Manifest.permission.READ_CALENDAR] == true
        if (calendarGranted) {
            refreshAndLoadReviewQueue(loadUnreviewedIntoWizard = true)
        } else {
            Toast.makeText(context, "Calendar permission is required", Toast.LENGTH_LONG).show()
        }
    }

    if (postHandoffCancelTarget != null) {
        val target = postHandoffCancelTarget!!
        AlertDialog(
            onDismissRequest = { postHandoffCancelTarget = null },
            title = { Text("Alarm Already in Clock App") },
            text = {
                Text(
                    "This alarm (${target.eventTitle}) was already handed off to the Android Clock app. " +
                        "Android does not allow third-party apps to delete system Clock alarms automatically. " +
                        "Open the Clock app to turn it off, or remove it from this list."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        alarmStore.removeAlarmAndMarkSkipped(target.instanceKey)
                        scheduledAlarms = alarmStore.getAlarms()
                        postHandoffCancelTarget = null
                        try {
                            context.startActivity(
                                Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                            )
                        } catch (_: Exception) {
                        }
                    }
                ) {
                    Text("Open Clock App & Remove")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        alarmStore.removeAlarmAndMarkSkipped(target.instanceKey)
                        scheduledAlarms = alarmStore.getAlarms()
                        postHandoffCancelTarget = null
                    }
                ) {
                    Text("Remove From List Only")
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text(
                text = "Calendar To Alarm",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "New calendar events receive a 20m default alarm. Review 1-by-1 or edit below.",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(modifier = Modifier.height(8.dp))

            // Section 9.4: User-Selectable Lookahead Horizon (6 Months vs. 1 Year)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Lookahead:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FilterChip(
                    selected = selectedLookaheadDays == AlarmTiming.DEFAULT_LOOKAHEAD_DAYS,
                    onClick = {
                        selectedLookaheadDays = AlarmTiming.DEFAULT_LOOKAHEAD_DAYS
                        alarmStore.setLookaheadDays(AlarmTiming.DEFAULT_LOOKAHEAD_DAYS)
                    },
                    label = { Text("1 Year (365d)") }
                )
                FilterChip(
                    selected = selectedLookaheadDays == AlarmTiming.SIX_MONTHS_LOOKAHEAD_DAYS,
                    onClick = {
                        selectedLookaheadDays = AlarmTiming.SIX_MONTHS_LOOKAHEAD_DAYS
                        alarmStore.setLookaheadDays(AlarmTiming.SIX_MONTHS_LOOKAHEAD_DAYS)
                    },
                    label = { Text("6 Months (180d)") }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            val horizonLabel = if (selectedLookaheadDays == AlarmTiming.DEFAULT_LOOKAHEAD_DAYS) "1 Year" else "6 Months"
            Button(
                onClick = {
                    val hasPerm = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.READ_CALENDAR
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasPerm) {
                        refreshAndLoadReviewQueue(loadUnreviewedIntoWizard = true)
                    } else {
                        val perms = mutableListOf(Manifest.permission.READ_CALENDAR)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            perms.add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        permissionLauncher.launch(perms.toTypedArray())
                    }
                },
                enabled = !isSyncing,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isSyncing) "Syncing Google Calendar..." else "Check Next $horizonLabel Schedule")
            }
        }

        item {
            if (currentReviewAlarm != null) {
                AlarmReviewCard(
                    alarm = currentReviewAlarm,
                    position = currentIndex + 1,
                    total = reviewQueue.size,
                    minutesBeforeText = minutesBeforeText,
                    onMinutesChange = { input ->
                        if (input.all { it.isDigit() }) {
                            minutesBeforeText = input
                        }
                    },
                    alarmDescriptionText = alarmDescriptionText,
                    onDescriptionChange = { alarmDescriptionText = it },
                    seriesOccurrencesCount = sameSeriesUpcoming.size,
                    applyToSeries = applyToSeries,
                    onApplyToSeriesChange = { applyToSeries = it },
                    onSaveAlarm = {
                        val minutes = minutesBeforeText.toIntOrNull() ?: 20
                        val desc = alarmDescriptionText.trim().ifBlank { currentReviewAlarm.eventTitle }
                        val now = System.currentTimeMillis()

                        if (applyToSeries && sameSeriesUpcoming.size > 1) {
                            // Section 9.3: Batch save all occurrences of recurring series
                            val updatedBatch = sameSeriesUpcoming.mapNotNull { match ->
                                val newTrigger = AlarmTiming.computeTriggerMillis(match.eventStartMillis, minutes)
                                if (newTrigger > now) {
                                    match.copy(
                                        minutesBefore = minutes,
                                        customDescription = desc,
                                        triggerAtMillis = newTrigger,
                                        isReviewedByUser = true
                                    )
                                } else null
                            }

                            if (updatedBatch.isEmpty()) {
                                Toast.makeText(context, "All series alarms are in the past.", Toast.LENGTH_SHORT).show()
                                return@AlarmReviewCard
                            }

                            alarmStore.saveOrUpdateAlarmsBatch(updatedBatch)
                            for (item in updatedBatch) {
                                alarmScheduler.scheduleOrHandoff(item, allowImmediateClockLaunch = false)
                            }
                            scheduledAlarms = alarmStore.getAlarms()

                            // Remove all processed series keys from the remaining review queue
                            val seriesKeys = sameSeriesUpcoming.map { it.instanceKey }.toSet()
                            reviewQueue = reviewQueue.filterNot { it.instanceKey in seriesKeys }
                            Toast.makeText(context, "Saved ${updatedBatch.size} occurrences (${minutes}m before)", Toast.LENGTH_SHORT).show()
                        } else {
                            val newTrigger = AlarmTiming.computeTriggerMillis(
                                currentReviewAlarm.eventStartMillis,
                                minutes
                            )

                            if (newTrigger <= now) {
                                Toast.makeText(
                                    context,
                                    "Alarm time is in the past. Use fewer minutes before.",
                                    Toast.LENGTH_LONG
                                ).show()
                                return@AlarmReviewCard
                            }

                            val updated = currentReviewAlarm.copy(
                                minutesBefore = minutes,
                                customDescription = desc,
                                triggerAtMillis = newTrigger,
                                isReviewedByUser = true
                            )
                            alarmStore.saveOrUpdateAlarm(updated)
                            alarmScheduler.scheduleOrHandoff(
                                alarm = updated,
                                allowImmediateClockLaunch = true
                            )
                            scheduledAlarms = alarmStore.getAlarms()

                            Toast.makeText(
                                context,
                                "Saved alarm (${minutes}m before)",
                                Toast.LENGTH_SHORT
                            ).show()
                            currentIndex++
                        }
                    },
                    onSkipOrRemove = {
                        if (applyToSeries && currentEventId != null && sameSeriesUpcoming.size > 1) {
                            // Section 9.3: Batch skip all occurrences of recurring series
                            val removed = alarmStore.removeAlarmsByEventIdAndMarkSkipped(currentEventId)
                            alarmScheduler.cancelPendingHandoffs(removed.map { it.alarmId })
                            scheduledAlarms = alarmStore.getAlarms()

                            val seriesKeys = sameSeriesUpcoming.map { it.instanceKey }.toSet()
                            reviewQueue = reviewQueue.filterNot { it.instanceKey in seriesKeys }
                            Toast.makeText(context, "Skipped ${removed.size} occurrences of recurring event", Toast.LENGTH_SHORT).show()
                        } else {
                            alarmScheduler.cancelPendingHandoff(currentReviewAlarm.alarmId)
                            alarmStore.removeAlarmAndMarkSkipped(currentReviewAlarm.instanceKey)
                            scheduledAlarms = alarmStore.getAlarms()
                            currentIndex++
                        }
                    }
                )
            } else if (hasCheckedOnce) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "All upcoming events for the selected lookahead horizon have been reviewed.",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        item {
            HorizontalDivider()
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Scheduled Alarms (${scheduledAlarms.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (scheduledAlarms.isEmpty()) {
            item {
                Text(
                    text = "No upcoming alarms scheduled.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        } else {
            items(scheduledAlarms, key = { it.instanceKey }) { alarm ->
                ScheduledAlarmRow(
                    alarm = alarm,
                    onEdit = {
                        reviewQueue = listOf(alarm)
                        currentIndex = 0
                    },
                    onCancel = {
                        if (alarm.pushedToSystemClock) {
                            postHandoffCancelTarget = alarm
                        } else {
                            alarmScheduler.cancelPendingHandoff(alarm.alarmId)
                            alarmStore.removeAlarmAndMarkSkipped(alarm.instanceKey)
                            scheduledAlarms = alarmStore.getAlarms()
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun AlarmReviewCard(
    alarm: ScheduledAlarm,
    position: Int,
    total: Int,
    minutesBeforeText: String,
    onMinutesChange: (String) -> Unit,
    alarmDescriptionText: String,
    onDescriptionChange: (String) -> Unit,
    seriesOccurrencesCount: Int,
    applyToSeries: Boolean,
    onApplyToSeriesChange: (Boolean) -> Unit,
    onSaveAlarm: () -> Unit,
    onSkipOrRemove: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Review $position of $total • ${alarm.calendarDisplayName}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = alarm.eventTitle,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Event Starts: ${formatDateTime(alarm.eventStartMillis)}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            if (alarm.eventNotes.isNotBlank()) {
                Text(
                    text = "Calendar Notes: ${alarm.eventNotes}",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            OutlinedTextField(
                value = minutesBeforeText,
                onValueChange = onMinutesChange,
                label = { Text("Alarm minutes before event") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = alarmDescriptionText,
                onValueChange = onDescriptionChange,
                label = { Text("Alarm description / Clock label") },
                modifier = Modifier.fillMaxWidth()
            )

            // Section 9.3: Series recurrence action checkbox
            if (seriesOccurrencesCount > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = applyToSeries,
                        onCheckedChange = onApplyToSeriesChange
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Apply to all $seriesOccurrencesCount upcoming occurrences of this recurring event",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onSkipOrRemove,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (applyToSeries && seriesOccurrencesCount > 1) "Skip All ($seriesOccurrencesCount)" else "Skip / Remove")
                }
                Button(
                    onClick = onSaveAlarm,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (applyToSeries && seriesOccurrencesCount > 1) "Save All ($seriesOccurrencesCount)" else "Save Alarm")
                }
            }
        }
    }
}

@Composable
private fun ScheduledAlarmRow(
    alarm: ScheduledAlarm,
    onEdit: () -> Unit,
    onCancel: () -> Unit
) {
    val statusBadge = when {
        alarm.pushedToSystemClock -> "Sent to Clock App"
        alarm.isReviewedByUser -> "Reviewed (${alarm.minutesBefore}m before)"
        else -> "Auto-Default (${alarm.minutesBefore}m before)"
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = alarm.eventTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Alarm: ${formatDateTime(alarm.triggerAtMillis)} • $statusBadge",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                if (alarm.customDescription.isNotBlank()) {
                    Text(
                        text = alarm.customDescription,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            Row {
                if (!alarm.pushedToSystemClock) {
                    TextButton(onClick = onEdit) {
                        Text("Edit")
                    }
                }
                TextButton(onClick = onCancel) {
                    Text(if (alarm.pushedToSystemClock) "Manage / Remove" else "Cancel")
                }
            }
        }
    }
}

private fun formatDateTime(millis: Long): String {
    // Section 9.1: 4-digit year included so multi-month/year dates are unambiguous
    val sdf = SimpleDateFormat("EEE, MMM d, yyyy • h:mm a", Locale.getDefault())
    return sdf.format(Date(millis))
}
