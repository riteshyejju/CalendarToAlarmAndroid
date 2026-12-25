package com.example.calendartoalarm.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.calendartoalarm.data.AlarmStore
import com.example.calendartoalarm.model.AlarmTiming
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

                val alarmsToSchedule = store.getAlarms()
                    .filter { !it.pushedToSystemClock && it.triggerAtMillis > now }
                    .filter {
                        AlarmTiming.isWithinActiveOsHorizon(
                            AlarmTiming.computeHandoffMillis(it.triggerAtMillis),
                            now
                        )
                    }
                    .take(AlarmTiming.MAX_ACTIVE_OS_ALARMS)

                var imminentIndex = 0
                for (alarm in alarmsToSchedule) {
                    val isImminent = AlarmTiming.computeHandoffMillis(alarm.triggerAtMillis) <= now
                    val staggerOffset = if (isImminent) {
                        imminentIndex++ * AlarmTiming.IMMINENT_STAGGER_MILLIS
                    } else {
                        0L
                    }
                    scheduler.scheduleOrHandoff(
                        alarm = alarm,
                        allowImmediateClockLaunch = false,
                        staggerOffsetMillis = staggerOffset
                    )
                }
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
            Intent.ACTION_TIMEZONE_CHANGED
        )
    }
}
