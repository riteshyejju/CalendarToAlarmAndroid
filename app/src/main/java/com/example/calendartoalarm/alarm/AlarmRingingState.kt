package com.example.calendartoalarm.alarm

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ActiveRingingAlarm(
    val alarmId: Int,
    val instanceKey: String,
    val eventTitle: String,
    val calendarDisplayName: String,
    val eventNotes: String,
    val customDescription: String,
    val eventStartMillis: Long,
    val triggerAtMillis: Long,
    val isTestAlarm: Boolean
)

object AlarmRingingState {
    private val _activeAlarm = MutableStateFlow<ActiveRingingAlarm?>(null)
    val activeAlarm: StateFlow<ActiveRingingAlarm?> = _activeAlarm.asStateFlow()

    fun setActive(alarm: ActiveRingingAlarm?) {
        _activeAlarm.value = alarm
    }
}
