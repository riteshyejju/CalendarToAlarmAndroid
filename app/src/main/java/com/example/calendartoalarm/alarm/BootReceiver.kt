package com.example.calendartoalarm.alarm

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.calendartoalarm.data.AlarmStore
import java.util.concurrent.Executors

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        val executor = Executors.newSingleThreadExecutor()

        executor.execute {
            try {
                CalendarSyncWorker.enqueuePeriodicWork(appContext)
                val store = AlarmStore(appContext)
                val scheduler = AlarmScheduler(appContext)
                val now = System.currentTimeMillis()

                store.pruneExpiredAlarms(now)
                scheduler.rescheduleUpcomingAlarms(store.getAlarms(), now)
            } finally {
                executor.shutdown()
                pendingResult.finish()
            }
        }
    }

    companion object {
        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )
    }
}
