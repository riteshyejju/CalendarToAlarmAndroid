package com.example.calendartoalarm.alarm

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.calendartoalarm.data.AlarmStore
import com.example.calendartoalarm.data.AutoScheduleEngine
import com.example.calendartoalarm.data.CalendarRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class CalendarSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val repo = CalendarRepository(applicationContext)
        val store = AlarmStore(applicationContext)
        val lookaheadDays = store.getLookaheadDays()

        repo.requestImmediateSync()
        delay(2000L)
        AutoScheduleEngine(applicationContext).syncAndAutoScheduleDefaults(lookaheadDays = lookaheadDays)
        Result.success()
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
