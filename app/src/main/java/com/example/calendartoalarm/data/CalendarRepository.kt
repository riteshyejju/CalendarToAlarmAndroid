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
        try {
            val extras = Bundle().apply {
                putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
                putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
            }
            ContentResolver.requestSync(null, CalendarContract.AUTHORITY, extras)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    /**
     * Queries CalendarContract.Instances across lookaheadDays (e.g. 180 days or 365 days).
     * Android automatically expands recurring RRULEs across the query window.
     */
    fun getUpcomingEvents(lookaheadDays: Long = AlarmTiming.DEFAULT_LOOKAHEAD_DAYS): List<CalendarEventInstance> {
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
            CalendarContract.Instances.STATUS,
            CalendarContract.Instances.VISIBLE
        )

        val declined = CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED
        val canceled = CalendarContract.Events.STATUS_CANCELED

        val selection = buildString {
            append("${CalendarContract.Instances.ALL_DAY} = 0")
            append(" AND ${CalendarContract.Instances.BEGIN} > ?")
            append(" AND (${CalendarContract.Instances.VISIBLE} IS NULL OR ${CalendarContract.Instances.VISIBLE} = 1)")
            append(" AND (${CalendarContract.Instances.SELF_ATTENDEE_STATUS} IS NULL OR ${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != $declined)")
            append(" AND (${CalendarContract.Instances.STATUS} IS NULL OR ${CalendarContract.Instances.STATUS} != $canceled)")
        }
        val selectionArgs = arrayOf(now.toString())
        val sortOrder = "${CalendarContract.Instances.BEGIN} ASC"

        val results = mutableListOf<CalendarEventInstance>()

        try {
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
        } catch (_: SecurityException) {
            return emptyList()
        }
        return results
    }

    fun getUpcomingEventsNext7Days(): List<CalendarEventInstance> = getUpcomingEvents(7L)
}
