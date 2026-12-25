# Calendar-to-Alarm Android Application — Engineering Specification

## 1. System Overview & Architecture

This specification defines a standalone Android application written in **Kotlin** and **Jetpack Compose** (Min SDK 26, Target/Compile SDK 34). The application reads upcoming events from the device's synced Google Calendar provider and schedules corresponding alarms in the native Android Clock application.

### Core Functional Requirements
1. **Calendar Ingestion (`CalendarContract.Instances`) & Immediate Sync (Up to 1 Year Lookahead)**:
   - Queries events within a **365-day (1-year)** lookahead window (`now` to `now + 365 days`, configurable to 180 days / 6 months via `AlarmTiming.LOOKAHEAD_DAYS`) from `CalendarContract.Instances`.
   - Before executing a manual schedule check, requests an immediate expedited sync via `ContentResolver.requestSync(null, CalendarContract.AUTHORITY, extras)` with `SYNC_EXTRAS_MANUAL` and `SYNC_EXTRAS_EXPEDITED`.
   - Excludes all-day events (`ALL_DAY = 0`), declined events (`SELF_ATTENDEE_STATUS IS NULL OR SELF_ATTENDEE_STATUS != ATTENDEE_STATUS_DECLINED`), and canceled events (`STATUS IS NULL OR STATUS != STATUS_CANCELED`).

2. **Automatic Default Scheduling & 1-by-1 Manual Review**:
   - A periodic background job (`WorkManager`, 1-hour interval) and an initial startup scan automatically register a default **20-minute-before** alarm record (`isReviewedByUser = false`) for each newly discovered event instance in the 1-year lookahead window.
   - To respect Android's system limit of 500 concurrent `AlarmManager` alarms per app UID (`MAX_ALARMS_PER_UID`), `AlarmStore` persists all scheduled alarms across the full 1-year window while `AlarmScheduler` registers OS-level `AlarmManager` wakeups for a rolling 30-day horizon (capped at the next 100 upcoming alarms), automatically promoting later alarms as time advances.
   - Expired alarms and expired skipped-event keys are pruned automatically during each sync cycle.
   - Tapping **"Check Upcoming Schedule (1 Year)"** loads all unreviewed upcoming alarms (`isReviewedByUser == false`) into a 1-by-1 review card wizard. For each event, the user can:
     - Modify the numeric lead time in minutes (`minutesBefore`).
     - Modify the alarm label (`customDescription`).
     - Save the alarm (`isReviewedByUser = true`) or skip/remove the alarm (canceling any pending handoff and recording the event's `instanceKey` in `skipped_keys` so background sync does not recreate it).
   - All scheduled alarms are listed below the review card. Alarms that have not yet been handed off to the system Clock app can be edited or canceled in-place.

3. **Deferred System Clock Handoff (`AlarmManager` $\rightarrow$ `AlarmClock.ACTION_SET_ALARM`)**:
   - Android's `AlarmClock.ACTION_SET_ALARM` intent accepts only `EXTRA_HOUR` and `EXTRA_MINUTES` (scheduling the next occurrence of that time within 24 hours) and does not provide an API to delete or modify an alarm once created in the system Clock app.
   - For alarms whose target trigger time (`triggerAtMillis`) is more than 2 hours in the future, `AlarmScheduler` schedules an exact wakeup via `AlarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, handoffAtMillis, operationPi)` at `handoffAtMillis = triggerAtMillis - 2 hours`.
   - Using `setExactAndAllowWhileIdle` instead of `setAlarmClock` avoids displaying a premature alarm icon on the device status bar or lock screen for the internal 2-hour handoff timestamp.
   - Unreviewed auto-default alarms (`isReviewedByUser == false`) that are less than 2 hours away are scheduled via `AlarmManager` rather than launching `ClockHandoffActivity` immediately during sync, preventing unexpected Clock UI interruptions while the user is reviewing events.
   - When the handoff wakeup fires (or immediately when a user explicitly saves a reviewed alarm that is within 2 hours of `triggerAtMillis`), `ClockHandoffActivity` verifies that `triggerAtMillis > System.currentTimeMillis()` and dispatches `AlarmClock.ACTION_SET_ALARM` with `EXTRA_HOUR`, `EXTRA_MINUTES`, `EXTRA_MESSAGE`, and `EXTRA_SKIP_UI = true`.
   - If a user cancels an alarm that has already been transferred to the system Clock app (`pushedToSystemClock == true`), the UI informs the user that the native Clock alarm must be turned off in the system Clock app and provides a shortcut button (`AlarmClock.ACTION_SHOW_ALARMS`) to open the system Clock app directly.

---

## 2. Project Structure & Target File Tree

Package name: `com.example.calendartoalarm`

```text
CalendarToAlarmAndroid/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
└── app/
    ├── build.gradle.kts
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   └── java/com/example/calendartoalarm/
        │       ├── model/
        │       │   └── Models.kt                   # Data models & deterministic ID calculation
        │       ├── data/
        │       │   ├── CalendarRepository.kt       # Expedited sync & CalendarContract.Instances query
        │       │   ├── AlarmStore.kt               # Thread-safe SharedPreferences JSON persistence & pruning
        │       │   └── AutoScheduleEngine.kt       # Default 20-minute alarm generation & cleanup
        │       ├── alarm/
        │       │   ├── AlarmScheduler.kt           # AlarmManager handoff scheduling & Clock intent builder
        │       │   ├── AlarmReceiver.kt            # BroadcastReceiver for handoff trigger & BOOT_COMPLETED
        │       │   ├── ClockHandoffActivity.kt     # Translucent Activity executing ACTION_SET_ALARM
        │       │   └── CalendarSyncWorker.kt       # Periodic WorkManager background sync
        │       └── ui/
        │           └── MainActivity.kt             # Compose UI: startup sync, 1-by-1 review, alarm list
        └── test/
            └── java/com/example/calendartoalarm/
                └── AlarmLogicTest.kt               # Unit tests for ID hashing, timing math, and pruning
```

---

## 3. Incremental Implementation Phases

Implement the project in the following four sequential phases. Verify the exit criteria of each phase before proceeding to the next.

| Phase | Scope | Files | Verification / Exit Criteria |
|---|---|---|---|
| **Phase 1: Build & Manifest Scaffolding** | Configure Gradle repositories, plugins, dependencies, and Android application manifest. | `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml` | `./gradlew tasks` succeeds with zero configuration errors. |
| **Phase 2: Models, Storage & Calendar Query** | Implement domain models, thread-safe JSON storage with expiration pruning, and `CalendarContract.Instances` queries. | `Models.kt`, `AlarmStore.kt`, `CalendarRepository.kt` |Files compile cleanly as part of Kotlin source set. |
| **Phase 3: Alarm Scheduling & Background Sync** | Implement `AlarmManager` handoff scheduling, `ClockHandoffActivity`, `AlarmReceiver`, `AutoScheduleEngine`, and `CalendarSyncWorker`. | `AlarmScheduler.kt`, `ClockHandoffActivity.kt`, `AlarmReceiver.kt`, `AutoScheduleEngine.kt`, `CalendarSyncWorker.kt` | All background and receiver references in `AndroidManifest.xml` resolve without error. |
| **Phase 4: Compose UI & Unit Verification** | Implement `MainActivity` Compose UI and JVM unit tests. | `MainActivity.kt`, `AlarmLogicTest.kt` | `./gradlew assembleDebug testDebugUnitTest` completes with exit code 0. |

---

## 4. Phase 1 — Gradle Configuration & `AndroidManifest.xml`

### File 1.1: `settings.gradle.kts`
Place at project root `settings.gradle.kts`:

```kotlin
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "CalendarToAlarm"
include(":app")
```

### File 1.2: Root `build.gradle.kts`
Place at project root `build.gradle.kts`:

```kotlin
plugins {
    id("com.android.application") version "8.4.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
}
```

### File 1.3: `gradle.properties`
Place at project root `gradle.properties`:

```properties
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
android.useAndroidX=true
kotlin.code.style=official
android.nonTransitiveRClass=true
```

### File 1.4: `app/build.gradle.kts`
Place at `app/build.gradle.kts`:

```kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.calendartoalarm"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.calendartoalarm"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildFeatures {
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.2")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.work:work-runtime-ktx:2.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
```

### File 1.5: `app/src/main/AndroidManifest.xml`
Place at `app/src/main/AndroidManifest.xml`. Lock-screen presentation for `ClockHandoffActivity` is configured programmatically in `onCreate()` for API 27+ compatibility rather than using deprecated manifest attributes.

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-permission android:name="android.permission.READ_CALENDAR" />
    <uses-permission android:name="com.android.alarm.permission.SET_ALARM" />
    <uses-permission android:name="android.permission.USE_EXACT_ALARM" />
    <uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.USE_FULL_SCREEN_INTENT" />
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />

    <application
        android:allowBackup="true"
        android:label="Calendar To Alarm"
        android:supportsRtl="true"
        android:theme="@android:style/Theme.Material.Light.NoActionBar">

        <activity
            android:name=".ui.MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.action.LAUNCHER" />
            </intent-filter>
        </activity>

        <activity
            android:name=".alarm.ClockHandoffActivity"
            android:exported="false"
            android:excludeFromRecents="true"
            android:noHistory="true"
            android:theme="@android:style/Theme.Translucent.NoTitleBar" />

        <receiver
            android:name=".alarm.AlarmReceiver"
            android:exported="true">
            <intent-filter>
                <action android:name="com.example.calendartoalarm.ACTION_HANDOFF_TO_CLOCK" />
                <action android:name="android.intent.action.BOOT_COMPLETED" />
            </intent-filter>
        </receiver>

    </application>
</manifest>
```

---

## 5. Phase 2 — Domain Models, Storage & Calendar Repository

### File 2.1: `app/src/main/java/com/example/calendartoalarm/model/Models.kt`
Defines data classes and deterministic non-negative request code generation (`hashCode() and 0x7FFFFFFF`, avoiding `abs(Int.MIN_VALUE)` overflow) plus pure timing helper functions.

```kotlin
package com.example.calendartoalarm.model

import java.util.concurrent.TimeUnit

data class CalendarEventInstance(
    val eventId: Long,
    val title: String,
    val description: String,
    val beginMillis: Long,
    val endMillis: Long,
    val calendarDisplayName: String
) {
    val instanceKey: String
        get() = "${eventId}_${beginMillis}"
}

data class ScheduledAlarm(
    val alarmId: Int,                // Non-negative bitmasked hash of instanceKey
    val instanceKey: String,         // "${eventId}_${beginMillis}"
    val eventTitle: String,
    val calendarDisplayName: String,
    val eventNotes: String,
    val customDescription: String,   // Label passed to AlarmClock.EXTRA_MESSAGE
    val eventStartMillis: Long,
    val minutesBefore: Int,          // Lead time in minutes (default 20)
    val triggerAtMillis: Long,       // eventStartMillis - minutesBefore * 60_000L
    val isReviewedByUser: Boolean,   // False for auto-generated default alarms
    val pushedToSystemClock: Boolean // True once ACTION_SET_ALARM has been dispatched
)

object AlarmTiming {
    const val LOOKAHEAD_DAYS: Long = 365L // 1-year lookahead (set to 180L for 6 months)
    val LOOKAHEAD_WINDOW_MILLIS: Long = TimeUnit.DAYS.toMillis(LOOKAHEAD_DAYS)
    val ALARM_MANAGER_HORIZON_MILLIS: Long = TimeUnit.DAYS.toMillis(30)
    const val MAX_ACTIVE_OS_ALARMS: Int = 100
    val HANDOFF_LEAD_MILLIS: Long = TimeUnit.HOURS.toMillis(2)
    const val MIN_DELAY_FOR_UNREVIEWED_MILLIS: Long = 60_000L

    /**
     * Produces a deterministic non-negative 31-bit integer ID from instanceKey.
     * Avoids Math.abs(Int.MIN_VALUE) negative overflow.
     */
    fun stableAlarmId(instanceKey: String): Int {
        return instanceKey.hashCode() and 0x7FFFFFFF
    }

    fun computeTriggerMillis(eventStartMillis: Long, minutesBefore: Int): Long {
        return eventStartMillis - (minutesBefore * 60_000L)
    }

    fun computeHandoffMillis(triggerAtMillis: Long): Long {
        return triggerAtMillis - HANDOFF_LEAD_MILLIS
    }

    /**
     * Returns true if the alarm's handoff time falls within the rolling 30-day OS registration horizon.
     */
    fun isWithinOsRegistrationHorizon(triggerAtMillis: Long, nowMillis: Long): Boolean {
        val handoffAtMillis = computeHandoffMillis(triggerAtMillis)
        return triggerAtMillis > nowMillis && (handoffAtMillis - nowMillis) <= ALARM_MANAGER_HORIZON_MILLIS
    }

    /**
     * Extracts the beginMillis suffix from an instanceKey formatted as "${eventId}_${beginMillis}".
     */
    fun parseBeginMillisFromKey(instanceKey: String): Long? {
        val underscoreIndex = instanceKey.lastIndexOf('_')
        if (underscoreIndex < 0 || underscoreIndex == instanceKey.length - 1) return null
        return instanceKey.substring(underscoreIndex + 1).toLongOrNull()
    }
}
```

### File 2.2: `app/src/main/java/com/example/calendartoalarm/data/AlarmStore.kt`
Thread-safe persistence backed by `SharedPreferences`. All read and write operations are synchronized on a process-wide lock object `LOCK` to prevent concurrent read-modify-write race conditions across `MainActivity`, `CalendarSyncWorker`, `AlarmReceiver`, and `ClockHandoffActivity`. Includes `pruneExpiredAlarms(currentTimeMillis)` to remove past alarms and expired `skipped_keys`.

```kotlin
package com.example.calendartoalarm.data

import android.content.Context
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm
import org.json.JSONArray
import org.json.JSONObject

class AlarmStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSkippedKeys(): Set<String> = synchronized(LOCK) {
        prefs.getStringSet(KEY_SKIPPED, emptySet())?.toSet() ?: emptySet()
    }

    fun markInstanceSkipped(instanceKey: String) = synchronized(LOCK) {
        val updated = (prefs.getStringSet(KEY_SKIPPED, emptySet()) ?: emptySet()).toMutableSet()
        updated.add(instanceKey)
        prefs.edit().putStringSet(KEY_SKIPPED, updated).apply()
    }

    fun saveOrUpdateAlarm(alarm: ScheduledAlarm) = synchronized(LOCK) {
        val current = readAlarmsInternal().filterNot { it.instanceKey == alarm.instanceKey }.toMutableList()
        current.add(alarm)
        writeAlarmsInternal(current)
    }

    fun removeAlarmAndMarkSkipped(instanceKey: String) = synchronized(LOCK) {
        val updatedSkipped = (prefs.getStringSet(KEY_SKIPPED, emptySet()) ?: emptySet()).toMutableSet()
        updatedSkipped.add(instanceKey)
        val remainingAlarms = readAlarmsInternal().filterNot { it.instanceKey == instanceKey }
        writeAlarmsInternal(remainingAlarms)
        prefs.edit().putStringSet(KEY_SKIPPED, updatedSkipped).apply()
    }

    fun removeAlarmById(alarmId: Int) = synchronized(LOCK) {
        val remaining = readAlarmsInternal().filterNot { it.alarmId == alarmId }
        writeAlarmsInternal(remaining)
    }

    fun markPushedToSystemClock(alarmId: Int) = synchronized(LOCK) {
        val updated = readAlarmsInternal().map {
            if (it.alarmId == alarmId) it.copy(pushedToSystemClock = true) else it
        }
        writeAlarmsInternal(updated)
    }

    /**
     * Removes stored alarms whose eventStartMillis is in the past and prunes skipped_keys
     * whose encoded beginMillis is in the past.
     */
    fun pruneExpiredAlarms(currentTimeMillis: Long) = synchronized(LOCK) {
        val activeAlarms = readAlarmsInternal().filter { it.eventStartMillis > currentTimeMillis }
        writeAlarmsInternal(activeAlarms)

        val currentSkipped = prefs.getStringSet(KEY_SKIPPED, emptySet()) ?: emptySet()
        val activeSkipped = currentSkipped.filterTo(mutableSetOf()) { key ->
            val beginMillis = AlarmTiming.parseBeginMillisFromKey(key)
            beginMillis == null || beginMillis > currentTimeMillis
        }
        if (activeSkipped.size != currentSkipped.size) {
            prefs.edit().putStringSet(KEY_SKIPPED, activeSkipped).apply()
        }
    }

    fun getAlarms(): List<ScheduledAlarm> = synchronized(LOCK) {
        readAlarmsInternal()
    }

    private fun readAlarmsInternal(): List<ScheduledAlarm> {
        val raw = prefs.getString(KEY_ALARMS, "[]") ?: "[]"
        val arr = JSONArray(raw)
        val list = mutableListOf<ScheduledAlarm>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            list.add(
                ScheduledAlarm(
                    alarmId = obj.getInt("alarmId"),
                    instanceKey = obj.getString("instanceKey"),
                    eventTitle = obj.getString("eventTitle"),
                    calendarDisplayName = obj.optString("calendarDisplayName", ""),
                    eventNotes = obj.optString("eventNotes", ""),
                    customDescription = obj.getString("customDescription"),
                    eventStartMillis = obj.getLong("eventStartMillis"),
                    minutesBefore = obj.getInt("minutesBefore"),
                    triggerAtMillis = obj.getLong("triggerAtMillis"),
                    isReviewedByUser = obj.optBoolean("isReviewedByUser", false),
                    pushedToSystemClock = obj.optBoolean("pushedToSystemClock", false)
                )
            )
        }
        return list.sortedBy { it.triggerAtMillis }
    }

    private fun writeAlarmsInternal(alarms: List<ScheduledAlarm>) {
        val arr = JSONArray()
        alarms.forEach { alarm ->
            arr.put(
                JSONObject().apply {
                    put("alarmId", alarm.alarmId)
                    put("instanceKey", alarm.instanceKey)
                    put("eventTitle", alarm.eventTitle)
                    put("calendarDisplayName", alarm.calendarDisplayName)
                    put("eventNotes", alarm.eventNotes)
                    put("customDescription", alarm.customDescription)
                    put("eventStartMillis", alarm.eventStartMillis)
                    put("minutesBefore", alarm.minutesBefore)
                    put("triggerAtMillis", alarm.triggerAtMillis)
                    put("isReviewedByUser", alarm.isReviewedByUser)
                    put("pushedToSystemClock", alarm.pushedToSystemClock)
                }
            )
        }
        prefs.edit().putString(KEY_ALARMS, arr.toString()).apply()
    }

    companion object {
        private val LOCK = Any()
        private const val PREFS_NAME = "calendar_to_alarm_prefs"
        private const val KEY_SKIPPED = "skipped_keys"
        private const val KEY_ALARMS = "scheduled_alarms"
    }
}
```

### File 2.3: `app/src/main/java/com/example/calendartoalarm/data/CalendarRepository.kt`
Queries `CalendarContract.Instances` across the full 1-year (`AlarmTiming.LOOKAHEAD_DAYS = 365L`, or 180 days for 6 months) lookahead window. Explicitly checks `IS NULL OR != ...` on `SELF_ATTENDEE_STATUS` and `STATUS` so personal events without attendee rows are preserved.

```kotlin
package com.example.calendartoalarm.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.os.Bundle
import android.provider.CalendarContract
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.CalendarEventInstance
import java.util.concurrent.TimeUnit

class CalendarRepository(private val context: Context) {

    fun requestImmediateSync() {
        val extras = Bundle().apply {
            putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
        }
        ContentResolver.requestSync(null, CalendarContract.AUTHORITY, extras)
    }

    fun getUpcomingEvents(lookaheadDays: Long = AlarmTiming.LOOKAHEAD_DAYS): List<CalendarEventInstance> {
        val now = System.currentTimeMillis()
        val endWindow = now + TimeUnit.DAYS.toMillis(lookaheadDays)

        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, now)
        ContentUris.appendId(builder, endWindow)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            CalendarContract.Instances.STATUS
        )

        val declined = CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED
        val canceled = CalendarContract.Events.STATUS_CANCELED

        val selection = buildString {
            append("${CalendarContract.Instances.ALL_DAY} = 0")
            append(" AND ${CalendarContract.Instances.BEGIN} > ?")
            append(" AND (${CalendarContract.Instances.SELF_ATTENDEE_STATUS} IS NULL OR ${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != $declined)")
            append(" AND (${CalendarContract.Instances.STATUS} IS NULL OR ${CalendarContract.Instances.STATUS} != $canceled)")
        }
        val selectionArgs = arrayOf(now.toString())
        val sortOrder = "${CalendarContract.Instances.BEGIN} ASC"

        val results = mutableListOf<CalendarEventInstance>()

        context.contentResolver.query(
            builder.build(),
            projection,
            selection,
            selectionArgs,
            sortOrder
        )?.use { cursor ->
            val eventIdIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_ID)
            val titleIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.TITLE)
            val descIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.DESCRIPTION)
            val beginIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
            val endIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.END)
            val calNameIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.CALENDAR_DISPLAY_NAME)

            while (cursor.moveToNext()) {
                val eventId = cursor.getLong(eventIdIdx)
                val beginMillis = cursor.getLong(beginIdx)
                val title = cursor.getString(titleIdx)?.takeIf { it.isNotBlank() } ?: "(Untitled Event)"
                val description = cursor.getString(descIdx)?.trim().orEmpty()
                val endMillis = cursor.getLong(endIdx)
                val calendarName = cursor.getString(calNameIdx).orEmpty()

                results.add(
                    CalendarEventInstance(
                        eventId = eventId,
                        title = title,
                        description = description,
                        beginMillis = beginMillis,
                        endMillis = endMillis,
                        calendarDisplayName = calendarName
                    )
                )
            }
        }
        return results
    }
}
```

---

## 6. Phase 3 — Alarm Scheduling, Clock Handoff & Background Sync

### File 3.1: `app/src/main/java/com/example/calendartoalarm/alarm/AlarmScheduler.kt`
Schedules internal handoff wakeups via `setExactAndAllowWhileIdle` (with `canScheduleExactAlarms()` permission check and `SecurityException` fallback to `setAndAllowWhileIdle`).
- When `allowImmediateClockLaunch == true` (used only when the user explicitly saves an alarm in the UI) and `handoffAtMillis <= now`, launches `ClockHandoffActivity` immediately.
- When `allowImmediateClockLaunch == false` (used during automatic background/startup sync for unreviewed events) and `handoffAtMillis <= now`, schedules a background `AlarmManager` wakeup rather than interrupting the foreground UI or locking the alarm in the system Clock app before the user reviews it.

```kotlin
package com.example.calendartoalarm.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.AlarmClock
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm
import java.util.Calendar

class AlarmScheduler(private val context: Context) {
    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun scheduleOrHandoff(alarm: ScheduledAlarm, allowImmediateClockLaunch: Boolean) {
        val now = System.currentTimeMillis()
        if (alarm.triggerAtMillis <= now || alarm.pushedToSystemClock) return

        val handoffAtMillis = AlarmTiming.computeHandoffMillis(alarm.triggerAtMillis)

        if (handoffAtMillis <= now && allowImmediateClockLaunch) {
            cancelPendingHandoff(alarm.alarmId)
            launchClockHandoff(alarm)
            return
        }

        // Only register OS-level AlarmManager wakeups for alarms inside the rolling 30-day horizon.
        // Alarms 2–12 months in the future remain persisted in AlarmStore and are promoted into
        // AlarmManager by CalendarSyncWorker as they enter the 30-day window.
        if (!AlarmTiming.isWithinOsRegistrationHorizon(alarm.triggerAtMillis, now)) {
            return
        }

        // For unreviewed alarms < 2h away, defer handoff slightly so the user can review/skip first,
        // without exceeding triggerAtMillis.
        val effectiveWakeupMillis = if (handoffAtMillis <= now) {
            minOf(now + AlarmTiming.MIN_DELAY_FOR_UNREVIEWED_MILLIS, alarm.triggerAtMillis - 5_000L)
                .coerceAtLeast(now + 1_000L)
        } else {
            handoffAtMillis
        }

        val handoffIntent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_HANDOFF_TO_CLOCK
            putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarm.alarmId)
        }
        val operationPi = PendingIntent.getBroadcast(
            context,
            alarm.alarmId,
            handoffIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        scheduleExactWakeupSafely(effectiveWakeupMillis, operationPi)
    }

    private fun scheduleExactWakeupSafely(triggerAtMillis: Long, operationPi: PendingIntent) {
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }

        try {
            if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    operationPi
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    operationPi
                )
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                operationPi
            )
        }
    }

    fun cancelPendingHandoff(alarmId: Int) {
        val handoffIntent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_HANDOFF_TO_CLOCK
        }
        val operationPi = PendingIntent.getBroadcast(
            context,
            alarmId,
            handoffIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(operationPi)
    }

    fun launchClockHandoff(alarm: ScheduledAlarm) {
        val now = System.currentTimeMillis()
        if (alarm.triggerAtMillis <= now) return

        val calendar = Calendar.getInstance().apply {
            timeInMillis = alarm.triggerAtMillis
        }
        val hour = calendar.get(Calendar.HOUR_OF_DAY)
        val minute = calendar.get(Calendar.MINUTE)

        val handoffActivityIntent = Intent(context, ClockHandoffActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(ClockHandoffActivity.EXTRA_ALARM_ID, alarm.alarmId)
            putExtra(ClockHandoffActivity.EXTRA_TRIGGER_AT_MILLIS, alarm.triggerAtMillis)
            putExtra(ClockHandoffActivity.EXTRA_HOUR, hour)
            putExtra(ClockHandoffActivity.EXTRA_MINUTE, minute)
            putExtra(ClockHandoffActivity.EXTRA_MESSAGE, alarm.customDescription)
        }
        context.startActivity(handoffActivityIntent)
    }

    companion object {
        fun buildSystemClockIntent(hour: Int, minute: Int, message: String): Intent {
            return Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, message)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        }
    }
}
```

### File 3.2: `app/src/main/java/com/example/calendartoalarm/alarm/ClockHandoffActivity.kt`
Translucent Activity that verifies `triggerAtMillis > System.currentTimeMillis()` before invoking `AlarmClock.ACTION_SET_ALARM`. If the target alarm time has already passed (e.g., due to the phone being powered off), it drops the expired alarm instead of scheduling it for the next day.

```kotlin
package com.example.calendartoalarm.alarm

import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.example.calendartoalarm.data.AlarmStore

class ClockHandoffActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }

        val alarmId = intent.getIntExtra(EXTRA_ALARM_ID, 0)
        val triggerAtMillis = intent.getLongExtra(EXTRA_TRIGGER_AT_MILLIS, 0L)
        val hour = intent.getIntExtra(EXTRA_HOUR, 0)
        val minute = intent.getIntExtra(EXTRA_MINUTE, 0)
        val message = intent.getStringExtra(EXTRA_MESSAGE) ?: "Calendar Event"

        val store = AlarmStore(this)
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
```

### File 3.3: `app/src/main/java/com/example/calendartoalarm/alarm/AlarmReceiver.kt`
Handles `ACTION_HANDOFF_TO_CLOCK` and `Intent.ACTION_BOOT_COMPLETED`. Checks `alarm.triggerAtMillis > now` before dispatching the Clock handoff so delayed broadcasts never set an alarm for the following day.

```kotlin
package com.example.calendartoalarm.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.calendartoalarm.data.AlarmStore
import com.example.calendartoalarm.model.AlarmTiming
import java.util.Calendar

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

                val cal = Calendar.getInstance().apply { timeInMillis = alarm.triggerAtMillis }
                val hour = cal.get(Calendar.HOUR_OF_DAY)
                val minute = cal.get(Calendar.MINUTE)

                val handoffIntent = Intent(context, ClockHandoffActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(ClockHandoffActivity.EXTRA_ALARM_ID, alarm.alarmId)
                    putExtra(ClockHandoffActivity.EXTRA_TRIGGER_AT_MILLIS, alarm.triggerAtMillis)
                    putExtra(ClockHandoffActivity.EXTRA_HOUR, hour)
                    putExtra(ClockHandoffActivity.EXTRA_MINUTE, minute)
                    putExtra(ClockHandoffActivity.EXTRA_MESSAGE, alarm.customDescription)
                }

                val fullScreenPi = PendingIntent.getActivity(
                    context,
                    alarm.alarmId,
                    handoffIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                val nm = context.getSystemService(NotificationManager::class.java)
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Clock Handoff",
                    NotificationManager.IMPORTANCE_HIGH
                )
                nm.createNotificationChannel(channel)

                val notification = Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle("Setting alarm: ${alarm.eventTitle}")
                    .setContentText(alarm.customDescription)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setFullScreenIntent(fullScreenPi, true)
                    .setAutoCancel(true)
                    .build()

                nm.notify(alarm.alarmId, notification)

                try {
                    context.startActivity(handoffIntent)
                } catch (_: Exception) {
                }
            }

            Intent.ACTION_BOOT_COMPLETED -> {
                store.pruneExpiredAlarms(now)
                store.getAlarms()
                    .filter { !it.pushedToSystemClock && AlarmTiming.isWithinOsRegistrationHorizon(it.triggerAtMillis, now) }
                    .take(AlarmTiming.MAX_ACTIVE_OS_ALARMS)
                    .forEach { alarm ->
                        scheduler.scheduleOrHandoff(
                            alarm = alarm,
                            allowImmediateClockLaunch = false
                        )
                    }
            }
        }
    }

    companion object {
        const val ACTION_HANDOFF_TO_CLOCK = "com.example.calendartoalarm.ACTION_HANDOFF_TO_CLOCK"
        const val EXTRA_ALARM_ID = "extra_alarm_id"
        private const val CHANNEL_ID = "clock_handoff_channel"
    }
}
```

### File 3.4: `app/src/main/java/com/example/calendartoalarm/data/AutoScheduleEngine.kt`
Prunes expired alarms, scans up to 1 year (`AlarmTiming.LOOKAHEAD_DAYS = 365L`) of upcoming events, and creates default 20-minute-before alarms (`isReviewedByUser = false`) for newly discovered events. Also promotes any stored alarms that have newly entered the 30-day rolling OS horizon (up to `MAX_ACTIVE_OS_ALARMS = 100`) into `AlarmManager`.

```kotlin
package com.example.calendartoalarm.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.calendartoalarm.alarm.AlarmScheduler
import com.example.calendartoalarm.model.AlarmTiming
import com.example.calendartoalarm.model.ScheduledAlarm

class AutoScheduleEngine(private val context: Context) {

    fun syncAndAutoScheduleDefaults(defaultMinutesBefore: Int = DEFAULT_MINUTES_BEFORE) {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return

        val repo = CalendarRepository(context)
        val store = AlarmStore(context)
        val scheduler = AlarmScheduler(context)

        val now = System.currentTimeMillis()
        store.pruneExpiredAlarms(now)

        val skippedKeys = store.getSkippedKeys()
        val existingByKey = store.getAlarms().associateBy { it.instanceKey }

        val upcomingEvents = repo.getUpcomingEvents(AlarmTiming.LOOKAHEAD_DAYS)

        for (event in upcomingEvents) {
            if (event.instanceKey in skippedKeys) continue
            if (event.instanceKey in existingByKey) continue

            val triggerAt = AlarmTiming.computeTriggerMillis(event.beginMillis, defaultMinutesBefore)
            if (triggerAt <= now) continue

            val defaultDesc = if (event.description.isNotBlank()) {
                "${event.title} - ${event.description}"
            } else {
                event.title
            }

            val autoAlarm = ScheduledAlarm(
                alarmId = AlarmTiming.stableAlarmId(event.instanceKey),
                instanceKey = event.instanceKey,
                eventTitle = event.title,
                calendarDisplayName = event.calendarDisplayName,
                eventNotes = event.description,
                customDescription = defaultDesc,
                eventStartMillis = event.beginMillis,
                minutesBefore = defaultMinutesBefore,
                triggerAtMillis = triggerAt,
                isReviewedByUser = false,
                pushedToSystemClock = false
            )

            store.saveOrUpdateAlarm(autoAlarm)
        }

        // Register or refresh OS-level AlarmManager wakeups for the nearest upcoming alarms
        // within the rolling 30-day horizon (capped at MAX_ACTIVE_OS_ALARMS to stay well below
        // Android's 500-alarm per-UID limit).
        store.getAlarms()
            .filter { !it.pushedToSystemClock && AlarmTiming.isWithinOsRegistrationHorizon(it.triggerAtMillis, now) }
            .take(AlarmTiming.MAX_ACTIVE_OS_ALARMS)
            .forEach { alarm ->
                scheduler.scheduleOrHandoff(
                    alarm = alarm,
                    allowImmediateClockLaunch = false
                )
            }
    }

    companion object {
        const val DEFAULT_MINUTES_BEFORE = 20
    }
}
```

### File 3.5: `app/src/main/java/com/example/calendartoalarm/alarm/CalendarSyncWorker.kt`
Periodic `WorkManager` worker executing every 1 hour to request calendar sync and schedule default alarms for new events.

```kotlin
package com.example.calendartoalarm.alarm

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.calendartoalarm.data.AutoScheduleEngine
import com.example.calendartoalarm.data.CalendarRepository
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

class CalendarSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = CalendarRepository(applicationContext)
        repo.requestImmediateSync()
        delay(2000L)
        AutoScheduleEngine(applicationContext).syncAndAutoScheduleDefaults()
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "periodic_calendar_alarm_sync"

        fun enqueuePeriodicWork(context: Context) {
            val request = PeriodicWorkRequestBuilder<CalendarSyncWorker>(1, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
```

---

## 7. Phase 4 — Jetpack Compose UI & Unit Tests

### File 4.1: `app/src/main/java/com/example/calendartoalarm/ui/MainActivity.kt`
Implements:
1. Automatic startup sync inside `LaunchedEffect(Unit)` when `READ_CALENDAR` is already granted.
2. **"Check Next 7 Days Schedule"** button that forces cloud calendar sync, runs `AutoScheduleEngine`, and loads unreviewed events into the 1-by-1 review card.
3. `LazyColumn` keyed by `alarm.instanceKey` (preventing hash key collisions).
4. Post-handoff cancellation dialog (`pushedToSystemClock == true`) informing the user that the alarm has already been created in the native Clock app and offering a direct button (`AlarmClock.ACTION_SHOW_ALARMS`) to open the system Clock app.

```kotlin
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

    fun refreshAndLoadReviewQueue(loadUnreviewedIntoWizard: Boolean) {
        scope.launch {
            isSyncing = true
            repository.requestImmediateSync()
            delay(1200L)
            autoEngine.syncAndAutoScheduleDefaults()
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
                Text(if (isSyncing) "Syncing Google Calendar..." else "Check Upcoming Schedule (1 Year)")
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
                    onSaveAlarm = {
                        val minutes = minutesBeforeText.toIntOrNull() ?: 20
                        val newTrigger = AlarmTiming.computeTriggerMillis(
                            currentReviewAlarm.eventStartMillis,
                            minutes
                        )
                        val now = System.currentTimeMillis()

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
                            customDescription = alarmDescriptionText.trim()
                                .ifBlank { currentReviewAlarm.eventTitle },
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
                    },
                    onSkipOrRemove = {
                        alarmScheduler.cancelPendingHandoff(currentReviewAlarm.alarmId)
                        alarmStore.removeAlarmAndMarkSkipped(currentReviewAlarm.instanceKey)
                        scheduledAlarms = alarmStore.getAlarms()
                        currentIndex++
                    }
                )
            } else if (hasCheckedOnce) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "All upcoming events for the next 1 year have been reviewed.",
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onSkipOrRemove,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Skip / Remove")
                }
                Button(
                    onClick = onSaveAlarm,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Save Alarm")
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
    val sdf = SimpleDateFormat("EEE, MMM d, yyyy • h:mm a", Locale.getDefault())
    return sdf.format(Date(millis))
}
```

### File 4.2: `app/src/test/java/com/example/calendartoalarm/AlarmLogicTest.kt`
Unit test suite verifying deterministic non-negative ID generation, trigger and handoff timestamp arithmetic, 30-day rolling OS registration horizon checks, and `instanceKey` timestamp extraction for expiration pruning.

```kotlin
package com.example.calendartoalarm

import com.example.calendartoalarm.model.AlarmTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class AlarmLogicTest {

    @Test
    fun stableAlarmId_isAlwaysNonNegative() {
        val samples = listOf(
            "101_1700000000000",
            "999999_1700086400000",
            "polygenelubricants", // Known string whose Java hashCode() is Int.MIN_VALUE
            ""
        )
        for (sample in samples) {
            val id = AlarmTiming.stableAlarmId(sample)
            assertTrue("Expected non-negative ID for '$sample', got $id", id >= 0)
        }
    }

    @Test
    fun computeTriggerAndHandoffMillis_calculatesExactOffsets() {
        val eventStart = 1_700_000_000_000L
        val trigger20m = AlarmTiming.computeTriggerMillis(eventStart, 20)
        assertEquals(eventStart - 20 * 60_000L, trigger20m)

        val handoff = AlarmTiming.computeHandoffMillis(trigger20m)
        assertEquals(trigger20m - 2 * 3_600_000L, handoff)
    }

    @Test
    fun isWithinOsRegistrationHorizon_respects30DayRollingWindow() {
        val now = 1_700_000_000_000L
        val tenDaysLater = now + TimeUnit.DAYS.toMillis(10)
        val sixMonthsLater = now + TimeUnit.DAYS.toMillis(180)

        assertTrue(AlarmTiming.isWithinOsRegistrationHorizon(tenDaysLater, now))
        assertFalse(AlarmTiming.isWithinOsRegistrationHorizon(sixMonthsLater, now))
    }

    @Test
    fun parseBeginMillisFromKey_extractsTimestampOrReturnsNull() {
        assertEquals(1700000000000L, AlarmTiming.parseBeginMillisFromKey("42_1700000000000"))
        assertNull(AlarmTiming.parseBeginMillisFromKey("invalidkey"))
        assertNull(AlarmTiming.parseBeginMillisFromKey("42_notanumber"))
    }
}
```

---

## 8. Final Verification Checklist
1. **Build & Unit Test Execution**: Run `./gradlew assembleDebug testDebugUnitTest` and verify exit code `0`.
2. **Expedited Calendar Sync & NULL-Safe Filtering**: Verify `CalendarRepository` calls `ContentResolver.requestSync` with `SYNC_EXTRAS_MANUAL` and `SYNC_EXTRAS_EXPEDITED`, and queries `CalendarContract.Instances` across `LOOKAHEAD_DAYS = 365L` (1 year) with `IS NULL OR != ...` predicates for `SELF_ATTENDEE_STATUS` and `STATUS`.
3. **Unreviewed vs. Reviewed Handoff Behavior**:
   - Auto-generated alarms (`isReviewedByUser == false`) never launch `ClockHandoffActivity` directly during foreground or background sync; they schedule an `AlarmManager.setExactAndAllowWhileIdle` wakeup when within the rolling 30-day OS horizon.
   - Reviewing and saving an alarm in `MainActivity` sets `isReviewedByUser = true` and hands off to the system Clock app immediately if within 2 hours of `triggerAtMillis`, or via `AlarmManager` at `triggerAtMillis - 2 hours`.
4. **Expired Handoff Guard**: Both `AlarmReceiver` and `ClockHandoffActivity` verify `triggerAtMillis > System.currentTimeMillis()` before calling `AlarmClock.ACTION_SET_ALARM`, preventing past alarms from being scheduled for the following day.
5. **Post-Handoff Cancellation Handling**: Attempting to cancel an alarm with `pushedToSystemClock == true` displays the confirmation dialog with a shortcut to `AlarmClock.ACTION_SHOW_ALARMS`.

---

## 9. Improvements Section — 6-Month / 1-Year Full-Calendar Scheduling

This section documents the architectural improvements required to scale the application from a 7-day lookahead to **6 months (180 days) or 1 year (365 days)** for all alarm-eligible events on the user's calendar.

### 9.1 Configurable 6-Month / 1-Year Lookahead Window
* **Requirement**: Query and configure alarms for all eligible calendar events up to 6 months (`180` days) or 1 year (`365` days) in the future rather than only the next 7 days.
* **Implementation**:
  - `AlarmTiming.LOOKAHEAD_DAYS` is set to `365L` (1 year) and can be toggled to `180L` (6 months).
  - `CalendarRepository.getUpcomingEvents(lookaheadDays = AlarmTiming.LOOKAHEAD_DAYS)` appends `[now, now + TimeUnit.DAYS.toMillis(lookaheadDays)]` to `CalendarContract.Instances.CONTENT_URI`.
  - Android's `CalendarContract.Instances` content provider automatically expands recurring event `RRULE` definitions across the full 180-day or 365-day query range and returns all synced single events in chronological order (`BEGIN ASC`).
  - Date formatting in `MainActivity.formatDateTime` includes the 4-digit year (`"EEE, MMM d, yyyy • h:mm a"`) so events months ahead are unambiguous.

### 9.2 Two-Tier Storage & Rolling `AlarmManager` Horizon (Avoiding Android's 500-Alarm Limit)
* **Android Platform Constraint**: Android's `AlarmManagerService` enforces a hard limit of **500 concurrent `AlarmManager` alarms per application UID** (`MAX_ALARMS_PER_UID = 500`). Over a 6-month to 1-year window, a calendar with daily or multiple weekly events can exceed 500 instances, causing `AlarmManager.setExactAndAllowWhileIdle` to throw `IllegalStateException`.
* **Solution (Implemented in `AlarmTiming`, `AlarmScheduler`, and `AutoScheduleEngine`)**:
  1. **Full-Horizon Persistence (`AlarmStore`)**: Every eligible event up to 1 year in the future is stored in `AlarmStore` (`scheduled_alarms` JSON) and is immediately visible in the UI for 1-by-1 review, custom lead-time configuration, or cancellation—even if the event is 11 months away.
  2. **Rolling 30-Day OS Registration Horizon (`AlarmTiming.ALARM_MANAGER_HORIZON_MILLIS = 30 days`, `MAX_ACTIVE_OS_ALARMS = 100`)**: Only alarms whose handoff time falls within the next 30 days (capped at the nearest 100 upcoming alarms) are registered as active `PendingIntent`s in Android's `AlarmManager`.
  3. **Automatic Promotion**: Because `CalendarSyncWorker` runs every hour (and `AlarmReceiver` runs on `BOOT_COMPLETED`), alarms scheduled 2 to 12 months in advance are automatically promoted from `AlarmStore` into `AlarmManager` as soon as they enter the rolling 30-day window.

### 9.3 Optional Series-Level Action for Recurring Events Over a 1-Year Window
* **Problem**: Over a 6-month or 1-year window, a weekly recurring meeting expands into 26 to 52 individual instances in `CalendarContract.Instances`. Reviewing or skipping all 52 instances 1-by-1 requires 52 button taps.
* **Recommended Enhancement**:
  - Extract `eventId` from `instanceKey` (`instanceKey.substringBefore('_').toLong()`).
  - In `AlarmReviewCard`, when multiple unreviewed instances share the same `eventId` (`reviewQueue.count { it.instanceKey.startsWith("${eventId}_") } > 1`), display a checkbox: **"Apply to all ${count} occurrences of this recurring event"**.
  - When checked:
    - **Save Alarm**: Updates `minutesBefore`, `customDescription`, `triggerAtMillis`, and `isReviewedByUser = true` for all matching alarms with the same `eventId` in `AlarmStore`, and advances `currentIndex` past all occurrences of that `eventId`.
    - **Skip / Remove**: Cancels pending handoffs and adds all matching `instanceKey`s for that `eventId` to `skipped_keys` in a single batch operation.

### 9.4 User-Selectable Lookahead Horizon (6 Months vs. 1 Year)
* To let the user switch between **6 Months (180 Days)** and **1 Year (365 Days)** in the UI:
  - Add a two-option `FilterChip` row in `MainActivity` (`"6 Months (180d)"` and `"1 Year (365d)"`) backed by a `lookaheadDays` preference in `AlarmStore` (default `365L`), and pass that value into `AutoScheduleEngine.syncAndAutoScheduleDefaults(lookaheadDays)`.
