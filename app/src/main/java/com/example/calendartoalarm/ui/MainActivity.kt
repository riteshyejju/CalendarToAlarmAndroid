package com.example.calendartoalarm.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.calendartoalarm.alarm.ActiveRingingAlarm
import com.example.calendartoalarm.alarm.AlarmRingingActivity
import com.example.calendartoalarm.alarm.AlarmRingingService
import com.example.calendartoalarm.alarm.AlarmRingingState
import com.example.calendartoalarm.alarm.AlarmScheduler
import com.example.calendartoalarm.alarm.CalendarSyncWorker
import com.example.calendartoalarm.data.AlarmStore
import com.example.calendartoalarm.data.AutoScheduleEngine
import com.example.calendartoalarm.data.CalendarRepository
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    var reviewTotalCount by remember { mutableIntStateOf(0) }
    var reviewProcessedCount by remember { mutableIntStateOf(0) }
    var isEditingSingleAlarm by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var hasCheckedOnce by remember { mutableStateOf(false) }

    val activeRingingAlarm by AlarmRingingState.activeAlarm.collectAsState()
    LaunchedEffect(activeRingingAlarm) {
        scheduledAlarms = alarmStore.getAlarms()
    }

    var canExactAlarms by remember { mutableStateOf(alarmScheduler.canScheduleExactAlarms()) }
    var hasNotificationPerm by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var canFullScreenIntent by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
                context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
        )
    }

    val currentReviewAlarm = reviewQueue.firstOrNull()

    var minutesBeforeValue by remember(currentReviewAlarm?.instanceKey) {
        val initial = (currentReviewAlarm?.minutesBefore ?: 20).toString()
        mutableStateOf(TextFieldValue(text = initial, selection = TextRange(initial.length)))
    }
    var alarmDescriptionValue by remember(currentReviewAlarm?.instanceKey) {
        val initial = currentReviewAlarm?.customDescription ?: ""
        mutableStateOf(TextFieldValue(text = initial, selection = TextRange(initial.length)))
    }

    // Section 9.3: Series-level recurrence identification across remaining unreviewed items only
    val currentEventId = remember(currentReviewAlarm?.instanceKey) {
        currentReviewAlarm?.let { AlarmTiming.parseEventIdFromKey(it.instanceKey) }
    }
    val sameSeriesUpcoming = remember(currentReviewAlarm?.instanceKey, reviewQueue, isEditingSingleAlarm) {
        if (!isEditingSingleAlarm && currentEventId != null) {
            reviewQueue.filter { AlarmTiming.parseEventIdFromKey(it.instanceKey) == currentEventId }
        } else {
            emptyList()
        }
    }
    var applyToSeries by remember(currentReviewAlarm?.instanceKey) { mutableStateOf(false) }

    fun refreshPermissionStates() {
        canExactAlarms = alarmScheduler.canScheduleExactAlarms()
        hasNotificationPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        canFullScreenIntent = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
    }

    fun refreshAndLoadReviewQueue(
        loadUnreviewedIntoWizard: Boolean,
        lookaheadDaysOverride: Long = selectedLookaheadDays
    ) {
        if (isSyncing) return
        scope.launch {
            isSyncing = true
            try {
                val allAlarms = withContext(Dispatchers.IO) {
                    repository.requestImmediateSync()
                    delay(1200L)
                    autoEngine.syncAndAutoScheduleDefaults(lookaheadDays = lookaheadDaysOverride)
                    alarmStore.getAlarms()
                }
                scheduledAlarms = allAlarms
                if (loadUnreviewedIntoWizard) {
                    val unreviewed = allAlarms.filter { !it.isReviewedByUser }
                    reviewQueue = unreviewed
                    reviewTotalCount = unreviewed.size
                    reviewProcessedCount = 0
                    isEditingSingleAlarm = false
                    hasCheckedOnce = true
                }
            } finally {
                isSyncing = false
            }
        }
    }

    // Refresh UI on returning to foreground (e.g. from ringing screen or Settings)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshPermissionStates()
                val alarms = alarmStore.getAlarms()
                scheduledAlarms = alarms
                if (isEditingSingleAlarm) {
                    val currentKey = reviewQueue.firstOrNull()?.instanceKey
                    val refreshed = alarms.find { it.instanceKey == currentKey }
                    if (refreshed != null) {
                        reviewQueue = listOf(refreshed)
                    } else {
                        reviewQueue = emptyList()
                        isEditingSingleAlarm = false
                    }
                } else {
                    val unreviewedByKey = alarms
                        .filter { !it.isReviewedByUser }
                        .associateBy { it.instanceKey }
                    reviewQueue = reviewQueue.mapNotNull { unreviewedByKey[it.instanceKey] }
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
        refreshPermissionStates()
        val calendarGranted = grants[Manifest.permission.READ_CALENDAR] == true
        if (calendarGranted) {
            refreshAndLoadReviewQueue(loadUnreviewedIntoWizard = true)
        } else {
            Toast.makeText(context, "Calendar permission is required", Toast.LENGTH_LONG).show()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        refreshPermissionStates()
    }

    fun removeFromReviewQueue(keysToRemove: Set<String>, advanceProgress: Boolean) {
        val previousSize = reviewQueue.size
        reviewQueue = reviewQueue.filterNot { it.instanceKey in keysToRemove }
        val removedCount = previousSize - reviewQueue.size
        if (advanceProgress && removedCount > 0) {
            reviewProcessedCount += removedCount
        }
        if (isEditingSingleAlarm && reviewQueue.isEmpty()) {
            isEditingSingleAlarm = false
        }
    }

    Scaffold { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 16.dp,
                bottom = innerPadding.calculateBottomPadding() + 16.dp
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Calendar To Alarm",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedButton(
                        onClick = {
                            val active = AlarmRingingService.startTestRing(context)
                            context.startActivity(AlarmRingingActivity.buildIntent(context, active))
                        }
                    ) {
                        Text("Test Ring")
                    }
                }
                Text(
                    text = "Events receive a 20m default alarm scheduled directly in this app for any future date.",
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
                            if (selectedLookaheadDays != AlarmTiming.DEFAULT_LOOKAHEAD_DAYS) {
                                selectedLookaheadDays = AlarmTiming.DEFAULT_LOOKAHEAD_DAYS
                                alarmStore.setLookaheadDays(AlarmTiming.DEFAULT_LOOKAHEAD_DAYS)
                                val hasPerm = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.READ_CALENDAR
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasPerm) {
                                    refreshAndLoadReviewQueue(
                                        loadUnreviewedIntoWizard = false,
                                        lookaheadDaysOverride = AlarmTiming.DEFAULT_LOOKAHEAD_DAYS
                                    )
                                }
                            }
                        },
                        label = { Text("1 Year (365d)") }
                    )
                    FilterChip(
                        selected = selectedLookaheadDays == AlarmTiming.SIX_MONTHS_LOOKAHEAD_DAYS,
                        onClick = {
                            if (selectedLookaheadDays != AlarmTiming.SIX_MONTHS_LOOKAHEAD_DAYS) {
                                selectedLookaheadDays = AlarmTiming.SIX_MONTHS_LOOKAHEAD_DAYS
                                alarmStore.setLookaheadDays(AlarmTiming.SIX_MONTHS_LOOKAHEAD_DAYS)
                                val hasPerm = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.READ_CALENDAR
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasPerm) {
                                    refreshAndLoadReviewQueue(
                                        loadUnreviewedIntoWizard = false,
                                        lookaheadDaysOverride = AlarmTiming.SIX_MONTHS_LOOKAHEAD_DAYS
                                    )
                                }
                            }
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

            if (activeRingingAlarm != null) {
                val ringing = activeRingingAlarm!!
                item {
                    ActiveRingingBanner(
                        alarm = ringing,
                        onOpen = {
                            context.startActivity(AlarmRingingActivity.buildIntent(context, ringing))
                        },
                        onSnooze = {
                            AlarmRingingService.snoozeAlarm(
                                context = context,
                                alarmId = ringing.alarmId,
                                snoozeMinutes = AlarmTiming.DEFAULT_SNOOZE_MINUTES
                            )
                            scheduledAlarms = alarmStore.getAlarms()
                        },
                        onDismiss = {
                            AlarmRingingService.dismissAlarm(
                                context = context,
                                alarmId = ringing.alarmId,
                                instanceKey = ringing.instanceKey,
                                isTestAlarm = ringing.isTestAlarm
                            )
                            scheduledAlarms = alarmStore.getAlarms()
                        }
                    )
                }
            }

            if (!canExactAlarms || !hasNotificationPerm || !canFullScreenIntent) {
                item {
                    AlarmPermissionsBanner(
                        canExactAlarms = canExactAlarms,
                        hasNotificationPerm = hasNotificationPerm,
                        canFullScreenIntent = canFullScreenIntent,
                        onRequestExactAlarms = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                try {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                } catch (_: Exception) {
                                    Toast.makeText(
                                        context,
                                        "Enable exact alarms in system app settings.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        },
                        onRequestNotifications = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onRequestFullScreenIntent = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                try {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                } catch (_: Exception) {
                                    Toast.makeText(
                                        context,
                                        "Allow full-screen notifications in system app settings.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    )
                }
            }

            item {
                if (currentReviewAlarm != null) {
                    val safeTotal = maxOf(reviewTotalCount, 1)
                    val safePosition = (reviewProcessedCount + 1).coerceAtMost(safeTotal)
                    AlarmReviewCard(
                        alarm = currentReviewAlarm,
                        position = safePosition,
                        total = safeTotal,
                        minutesBeforeValue = minutesBeforeValue,
                        onMinutesChange = { newValue ->
                            if (newValue.text.all { it.isDigit() }) {
                                minutesBeforeValue = newValue
                            }
                        },
                        alarmDescriptionValue = alarmDescriptionValue,
                        onDescriptionChange = { alarmDescriptionValue = it },
                        seriesOccurrencesCount = sameSeriesUpcoming.size,
                        applyToSeries = applyToSeries,
                        onApplyToSeriesChange = { applyToSeries = it },
                        onSaveAlarm = {
                            val minutes = if (minutesBeforeValue.text.isBlank()) {
                                20
                            } else {
                                val parsed = minutesBeforeValue.text.toIntOrNull()
                                if (parsed == null || parsed !in 0..AlarmTiming.MAX_MINUTES_BEFORE) {
                                    Toast.makeText(
                                        context,
                                        "Enter a number between 0 and ${AlarmTiming.MAX_MINUTES_BEFORE} minutes.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    return@AlarmReviewCard
                                }
                                parsed
                            }
                            val currentDefaultDesc = AlarmTiming.formatDefaultAlarmDescription(
                                currentReviewAlarm.eventTitle,
                                currentReviewAlarm.eventStartMillis
                            )
                            val typedDesc = alarmDescriptionValue.text.trim()
                            val desc = typedDesc.ifBlank { currentDefaultDesc }
                            val now = System.currentTimeMillis()

                            if (applyToSeries && sameSeriesUpcoming.size > 1) {
                                // Section 9.3: Batch save remaining unreviewed occurrences of recurring series
                                val usePerOccurrenceDefault = typedDesc.isBlank() || typedDesc == currentDefaultDesc
                                val updatedBatch = sameSeriesUpcoming.mapNotNull { match ->
                                    val newTrigger = AlarmTiming.computeTriggerMillis(match.eventStartMillis, minutes)
                                    if (newTrigger > now) {
                                        val occurrenceDesc = if (usePerOccurrenceDefault) {
                                            AlarmTiming.formatDefaultAlarmDescription(
                                                match.eventTitle,
                                                match.eventStartMillis
                                            )
                                        } else {
                                            typedDesc
                                        }
                                        match.copy(
                                            minutesBefore = minutes,
                                            customDescription = occurrenceDesc,
                                            triggerAtMillis = newTrigger,
                                            isReviewedByUser = true,
                                            isSnoozed = false
                                        )
                                    } else {
                                        null
                                    }
                                }

                                if (updatedBatch.isEmpty()) {
                                    Toast.makeText(context, "All series alarms are in the past.", Toast.LENGTH_SHORT).show()
                                    return@AlarmReviewCard
                                }

                                alarmStore.saveOrUpdateAlarmsBatch(updatedBatch)
                                alarmScheduler.rescheduleUpcomingAlarms(alarmStore.getAlarms(), now)
                                scheduledAlarms = alarmStore.getAlarms()

                                val seriesKeys = sameSeriesUpcoming.map { it.instanceKey }.toSet()
                                removeFromReviewQueue(seriesKeys, advanceProgress = true)
                                Toast.makeText(
                                    context,
                                    "Saved ${updatedBatch.size} alarms (${minutes}m before)",
                                    Toast.LENGTH_SHORT
                                ).show()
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
                                    isReviewedByUser = true,
                                    isSnoozed = false
                                )
                                alarmStore.saveOrUpdateAlarm(updated)
                                val scheduledInOs = alarmScheduler.scheduleAlarm(updated, now)
                                scheduledAlarms = alarmStore.getAlarms()
                                removeFromReviewQueue(setOf(currentReviewAlarm.instanceKey), advanceProgress = true)

                                val saveMessage = if (scheduledInOs) {
                                    "Alarm set for ${formatDateTime(updated.triggerAtMillis)}"
                                } else {
                                    "Saved • Auto-activates 30 days before ${formatDateTime(updated.triggerAtMillis)}"
                                }
                                Toast.makeText(
                                    context,
                                    saveMessage,
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        },
                        onSkipOrRemove = {
                            if (applyToSeries && sameSeriesUpcoming.size > 1) {
                                // Section 9.3: Batch skip only remaining unreviewed occurrences of recurring series
                                val seriesKeys = sameSeriesUpcoming.map { it.instanceKey }.toSet()
                                val removed = alarmStore.removeAlarmsByKeysAndMarkSkipped(seriesKeys)
                                alarmScheduler.cancelAlarms(removed.map { it.alarmId })
                                scheduledAlarms = alarmStore.getAlarms()
                                removeFromReviewQueue(seriesKeys, advanceProgress = true)
                                Toast.makeText(
                                    context,
                                    "Skipped ${removed.size} occurrences of recurring event",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                alarmScheduler.cancelAlarm(currentReviewAlarm.alarmId)
                                alarmStore.removeAlarmAndMarkSkipped(currentReviewAlarm.instanceKey)
                                scheduledAlarms = alarmStore.getAlarms()
                                removeFromReviewQueue(setOf(currentReviewAlarm.instanceKey), advanceProgress = true)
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
                            reviewTotalCount = 1
                            reviewProcessedCount = 0
                            isEditingSingleAlarm = true
                        },
                        onCancel = {
                            alarmScheduler.cancelAlarm(alarm.alarmId)
                            alarmStore.removeAlarmAndMarkSkipped(alarm.instanceKey)
                            scheduledAlarms = alarmStore.getAlarms()
                            removeFromReviewQueue(setOf(alarm.instanceKey), advanceProgress = false)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveRingingBanner(
    alarm: ActiveRingingAlarm,
    onOpen: () -> Unit,
    onSnooze: () -> Unit,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (alarm.isTestAlarm) "Test Alarm Ringing" else "Alarm Ringing",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                text = alarm.customDescription.ifBlank { alarm.eventTitle },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                OutlinedButton(onClick = onOpen) {
                    Text("Open")
                }
                if (!alarm.isTestAlarm) {
                    OutlinedButton(onClick = onSnooze) {
                        Text("Snooze ${AlarmTiming.DEFAULT_SNOOZE_MINUTES}m")
                    }
                }
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Dismiss")
                }
            }
        }
    }
}

@Composable
private fun AlarmPermissionsBanner(
    canExactAlarms: Boolean,
    hasNotificationPerm: Boolean,
    canFullScreenIntent: Boolean,
    onRequestExactAlarms: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestFullScreenIntent: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Alarm Permissions",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            if (!canExactAlarms) {
                Text(
                    text = "Allow exact alarms so your scheduled calendar alarms ring on time.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = onRequestExactAlarms) {
                    Text("Allow Exact Alarms")
                }
            }
            if (!hasNotificationPerm) {
                Text(
                    text = "Allow notifications so you see Dismiss & Snooze controls when an alarm rings.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = onRequestNotifications) {
                    Text("Allow Notifications")
                }
            }
            if (!canFullScreenIntent) {
                Text(
                    text = "Allow full-screen alarm alerts so ringing alarms appear over your lock screen.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = onRequestFullScreenIntent) {
                    Text("Allow Full-Screen Alerts")
                }
            }
        }
    }
}

@Composable
private fun AlarmReviewCard(
    alarm: ScheduledAlarm,
    position: Int,
    total: Int,
    minutesBeforeValue: TextFieldValue,
    onMinutesChange: (TextFieldValue) -> Unit,
    alarmDescriptionValue: TextFieldValue,
    onDescriptionChange: (TextFieldValue) -> Unit,
    seriesOccurrencesCount: Int,
    applyToSeries: Boolean,
    onApplyToSeriesChange: (Boolean) -> Unit,
    onSaveAlarm: () -> Unit,
    onSkipOrRemove: () -> Unit
) {
    val descFocusRequester = remember { FocusRequester() }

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
                var notesExpanded by remember(alarm.instanceKey) { mutableStateOf(false) }
                Text(
                    text = "Calendar Notes: ${alarm.eventNotes}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (notesExpanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { notesExpanded = !notesExpanded }
                )
            }

            OutlinedTextField(
                value = minutesBeforeValue,
                onValueChange = onMinutesChange,
                label = { Text("Alarm minutes before event") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                trailingIcon = if (minutesBeforeValue.text.isNotEmpty()) {
                    {
                        TextButton(onClick = { onMinutesChange(TextFieldValue("")) }) {
                            Text("Clear")
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth()
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = alarmDescriptionValue,
                    onValueChange = onDescriptionChange,
                    label = { Text("Alarm label") },
                    trailingIcon = if (alarmDescriptionValue.text.isNotEmpty()) {
                        {
                            TextButton(onClick = { onDescriptionChange(TextFieldValue("")) }) {
                                Text("Clear")
                            }
                        }
                    } else {
                        null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(descFocusRequester)
                )
                if (alarmDescriptionValue.text.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = {
                                descFocusRequester.requestFocus()
                                onDescriptionChange(
                                    alarmDescriptionValue.copy(
                                        selection = TextRange(0, alarmDescriptionValue.text.length)
                                    )
                                )
                            }
                        ) {
                            Text("Select all")
                        }
                    }
                }
            }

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
        alarm.isSnoozed -> "Snoozed"
        alarm.isReviewedByUser -> "Saved (${alarm.minutesBefore}m before)"
        else -> "Auto-Default (${alarm.minutesBefore}m before)"
    }
    val horizonText = if (AlarmTiming.isWithinActiveOsHorizon(alarm.triggerAtMillis, System.currentTimeMillis())) {
        "Active • Rings directly in this app"
    } else {
        "Queued • Auto-activates 30 days before alarm"
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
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
            Text(
                text = horizonText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (alarm.customDescription.isNotBlank()) {
                Text(
                    text = alarm.customDescription,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onEdit) {
                    Text("Edit")
                }
                TextButton(onClick = onCancel) {
                    Text("Cancel")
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
