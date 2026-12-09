package com.example.data.repository

import android.content.ContentUris
import android.content.Context
import android.database.sqlite.SQLiteException
import android.provider.CalendarContract
import com.example.data.model.EventEntity
import com.example.util.AppLogger
import com.example.util.CalendarColorMapper
import com.example.util.CalendarDateFormatter
import com.example.util.CalendarEventColorProperties

/**
 * Encapsulates read queries against Android's native [CalendarContract] provider
 * (`Calendars`, `Instances`, and fallback `Events`) with extended-to-core projection fallback.
 */
internal class CalendarProviderDataSource(
    private val context: Context,
    private val onQueryError: (String) -> Unit
) {

    fun queryAvailableCalendars(): List<CalendarAccountInfo> {
        val list = mutableListOf<CalendarAccountInfo>()
        try {
            val projection = arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.IS_PRIMARY,
                CalendarContract.Calendars.OWNER_ACCOUNT,
                CalendarContract.Calendars.CALENDAR_COLOR,
                CalendarContract.Calendars.CALENDAR_COLOR_KEY,
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Calendars.VISIBLE,
                CalendarContract.Calendars.SYNC_EVENTS
            )

            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                null,
                null,
                "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars._ID} ASC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CalendarContract.Calendars._ID)
                val nameIdx = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
                val typeIdx = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_TYPE)
                val displayIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
                val primaryIdx = cursor.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)
                val ownerIdx = cursor.getColumnIndex(CalendarContract.Calendars.OWNER_ACCOUNT)
                val colorIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_COLOR)
                val colorKeyIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_COLOR_KEY)
                val accessIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)
                val visibleIdx = cursor.getColumnIndex(CalendarContract.Calendars.VISIBLE)
                val syncEventsIdx = cursor.getColumnIndex(CalendarContract.Calendars.SYNC_EVENTS)

                while (cursor.moveToNext()) {
                    val id = if (idIdx != -1) cursor.getLong(idIdx) else 0L
                    val accountName = if (nameIdx != -1) cursor.getString(nameIdx) ?: "" else ""
                    val accountType = if (typeIdx != -1) cursor.getString(typeIdx) ?: "" else ""
                    val displayName = if (displayIdx != -1) cursor.getString(displayIdx) ?: accountName else accountName
                    val isPrimary = if (primaryIdx != -1) cursor.getInt(primaryIdx) == 1 else false
                    val owner = if (ownerIdx != -1) cursor.getString(ownerIdx) ?: "" else ""
                    val color = if (colorIdx != -1) cursor.getInt(colorIdx) else 0
                    val colorKey = if (colorKeyIdx != -1) cursor.getString(colorKeyIdx) else null
                    val accessLevel = if (accessIdx != -1) cursor.getInt(accessIdx) else CalendarContract.Calendars.CAL_ACCESS_OWNER
                    val isWritable = accessLevel >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
                    val isVisible = if (visibleIdx != -1 && !cursor.isNull(visibleIdx)) cursor.getInt(visibleIdx) != 0 else true
                    val isSyncEventsEnabled = if (syncEventsIdx != -1 && !cursor.isNull(syncEventsIdx)) cursor.getInt(syncEventsIdx) != 0 else true
                    val hex = CalendarColorMapper.resolveCalendarColor(displayName, color, colorKey, context.contentResolver)

                    list.add(
                        CalendarAccountInfo(
                            id = id,
                            accountName = accountName.ifBlank { owner },
                            displayName = displayName,
                            accountType = accountType,
                            isPrimary = isPrimary,
                            color = color,
                            colorHex = hex,
                            isWritable = isWritable,
                            isVisible = isVisible,
                            isSyncEventsEnabled = isSyncEventsEnabled
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            onQueryError("Permission denied querying calendars: ${e.message}")
            AppLogger.w(AppLogger.TAG_REPO, "Permission denied querying CalendarContract.Calendars", e)
        } catch (e: Exception) {
            onQueryError("Calendars query failed: ${e.message ?: e.javaClass.simpleName}")
            AppLogger.e(AppLogger.TAG_REPO, "Error querying CalendarContract.Calendars", e)
        }
        return list
    }

    fun queryInstances(
        startMillis: Long,
        endMillis: Long,
        calendarIds: Set<Long>? = null
    ): List<EventEntity> {
        val events = mutableListOf<EventEntity>()
        if (calendarIds != null && calendarIds.isEmpty()) return events

        try {
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, startMillis)
            ContentUris.appendId(builder, endMillis)
            val uri = builder.build()

            val fullProjection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.DESCRIPTION,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.DISPLAY_COLOR,
                CalendarContract.Instances.EVENT_COLOR,
                CalendarContract.Instances.CALENDAR_COLOR,
                CalendarContract.Instances.EVENT_COLOR_KEY,
                CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                CalendarContract.Instances.CALENDAR_ID,
                CalendarContract.Instances.RRULE,
                CalendarContract.Instances.EVENT_TIMEZONE,
                CalendarContract.Events.DELETED,
                CalendarContract.Instances.STATUS
            )

            val safeStatusProjection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.DESCRIPTION,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.CALENDAR_COLOR,
                CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                CalendarContract.Instances.CALENDAR_ID,
                CalendarContract.Instances.RRULE,
                CalendarContract.Events.DELETED,
                CalendarContract.Instances.STATUS
            )

            val coreProjection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.DESCRIPTION,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.CALENDAR_COLOR,
                CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                CalendarContract.Instances.CALENDAR_ID,
                CalendarContract.Instances.RRULE
            )

            val activeEventFilter =
                "${CalendarContract.Events.DELETED} = 0 AND (${CalendarContract.Instances.STATUS} IS NULL OR ${CalendarContract.Instances.STATUS} != ${CalendarContract.Events.STATUS_CANCELED})"

            val fullSelection: String
            var coreSelection: String? = null
            var selectionArgs: Array<String>? = null

            if (!calendarIds.isNullOrEmpty()) {
                val placeholders = calendarIds.joinToString(",") { "?" }
                val calClause = "${CalendarContract.Instances.CALENDAR_ID} IN ($placeholders)"
                fullSelection = "$activeEventFilter AND $calClause"
                coreSelection = calClause
                selectionArgs = calendarIds.map { it.toString() }.toTypedArray()
            } else {
                fullSelection = activeEventFilter
            }

            val cursor = queryInstancesWithFallback(
                uri = uri,
                fullProjection = fullProjection,
                safeStatusProjection = safeStatusProjection,
                coreProjection = coreProjection,
                fullSelection = fullSelection,
                coreSelection = coreSelection,
                selectionArgs = selectionArgs
            )

            var inactiveEventIds: Set<Long>? = null
            cursor?.use { c ->
                val idIndex = c.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                val titleIndex = c.getColumnIndex(CalendarContract.Instances.TITLE)
                val descIndex = c.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
                val locIndex = c.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                val beginIndex = c.getColumnIndex(CalendarContract.Instances.BEGIN)
                val endIndex = c.getColumnIndex(CalendarContract.Instances.END)
                val allDayIndex = c.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                val displayColorIndex = c.getColumnIndex(CalendarContract.Instances.DISPLAY_COLOR)
                val eventColorIndex = c.getColumnIndex(CalendarContract.Instances.EVENT_COLOR)
                val calColorIndex = c.getColumnIndex(CalendarContract.Instances.CALENDAR_COLOR)
                val eventColorKeyIndex = c.getColumnIndex(CalendarContract.Instances.EVENT_COLOR_KEY)
                val calNameIndex = c.getColumnIndex(CalendarContract.Instances.CALENDAR_DISPLAY_NAME)
                val calIdIndex = c.getColumnIndex(CalendarContract.Instances.CALENDAR_ID)
                val rruleIndex = c.getColumnIndex(CalendarContract.Instances.RRULE)
                val deletedIndex = c.getColumnIndex(CalendarContract.Events.DELETED)
                val statusIndex = c.getColumnIndex(CalendarContract.Instances.STATUS)

                val needsInactiveCrossCheck = deletedIndex == -1 || statusIndex == -1
                if (needsInactiveCrossCheck) {
                    inactiveEventIds = queryInactiveEventIds(calendarIds)
                }

                while (c.moveToNext()) {
                    val isDeleted = deletedIndex != -1 && !c.isNull(deletedIndex) && c.getInt(deletedIndex) != 0
                    val eventStatus = if (statusIndex != -1 && !c.isNull(statusIndex)) c.getInt(statusIndex) else null
                    val eventIdLong = if (idIndex != -1 && !c.isNull(idIndex)) c.getLong(idIndex) else null
                    if (isDeleted ||
                        eventStatus == CalendarContract.Events.STATUS_CANCELED ||
                        (eventIdLong != null && inactiveEventIds?.contains(eventIdLong) == true)
                    ) {
                        continue
                    }

                    val eventIdStr = eventIdLong?.toString() ?: ""
                    val title = (if (titleIndex != -1) c.getString(titleIndex) else null)
                        ?.takeIf { it.isNotBlank() } ?: "(No title)"
                    val desc = if (descIndex != -1) c.getString(descIndex) else null
                    val loc = if (locIndex != -1) c.getString(locIndex) else null
                    val rawBegin = if (beginIndex != -1) c.getLong(beginIndex) else 0L
                    val rawEnd = if (endIndex != -1) c.getLong(endIndex) else rawBegin + 3600000L
                    val allDay = if (allDayIndex != -1) c.getInt(allDayIndex) == 1 else false
                    val begin = if (allDay) CalendarDateFormatter.utcAllDayToLocalMillis(rawBegin) else rawBegin
                    val end = if (allDay) CalendarDateFormatter.utcAllDayToLocalMillis(rawEnd) else rawEnd
                    val displayColor = if (displayColorIndex != -1 && !c.isNull(displayColorIndex)) c.getInt(displayColorIndex) else null
                    val eventColor = if (eventColorIndex != -1 && !c.isNull(eventColorIndex)) c.getInt(eventColorIndex) else null
                    val calColor = if (calColorIndex != -1 && !c.isNull(calColorIndex)) c.getInt(calColorIndex) else null
                    val eventColorKey = if (eventColorKeyIndex != -1 && !c.isNull(eventColorKeyIndex)) c.getString(eventColorKeyIndex) else null
                    val calName = if (calNameIndex != -1) c.getString(calNameIndex) ?: "Google Calendar" else "Google Calendar"
                    val sourceCalId = if (calIdIndex != -1 && !c.isNull(calIdIndex)) c.getLong(calIdIndex) else -1L
                    val rrule = if (rruleIndex != -1) c.getString(rruleIndex) else null

                    val colorHex = CalendarColorMapper.resolveEventColor(
                        CalendarEventColorProperties(
                            eventColor = eventColor,
                            calendarColor = calColor,
                            displayColor = displayColor,
                            eventColorKey = eventColorKey,
                            calendarDisplayName = calName
                        ),
                        contentResolver = context.contentResolver
                    )

                    events.add(
                        EventEntity(
                            id = "dev_${eventIdStr}_$begin",
                            calendarId = calName,
                            sourceCalendarId = sourceCalId,
                            parentEventId = eventIdLong,
                            title = title,
                            description = desc,
                            location = loc,
                            startMillis = begin,
                            endMillis = if (end <= begin) begin + 3600000L else end,
                            isAllDay = allDay,
                            isRecurring = !rrule.isNullOrBlank(),
                            colorHex = colorHex,
                            htmlLink = if (eventIdLong != null) "content://com.android.calendar/events/$eventIdLong" else null,
                            dayHeader = CalendarDateFormatter.computeCanonicalDayHeader(begin),
                            isFirstOfDay = false
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            onQueryError("Permission denied querying Instances: ${e.message}")
            AppLogger.w(AppLogger.TAG_REPO, "Permission denied querying CalendarContract.Instances", e)
        } catch (e: Exception) {
            onQueryError("Instances query failed: ${e.message ?: e.javaClass.simpleName}")
            AppLogger.e(AppLogger.TAG_REPO, "Error querying CalendarContract.Instances", e)
        }
        return events
    }

    fun fetchDirectEvents(
        startMillis: Long,
        endMillis: Long,
        calendarIds: Set<Long>? = null
    ): List<EventEntity> {
        val events = mutableListOf<EventEntity>()
        if (calendarIds != null && calendarIds.isEmpty()) return events
        try {
            val fullProjection = arrayOf(
                CalendarContract.Events._ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DESCRIPTION,
                CalendarContract.Events.EVENT_LOCATION,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.ALL_DAY,
                CalendarContract.Events.DISPLAY_COLOR,
                CalendarContract.Events.EVENT_COLOR,
                CalendarContract.Events.CALENDAR_COLOR,
                CalendarContract.Events.EVENT_COLOR_KEY,
                CalendarContract.Events.CALENDAR_DISPLAY_NAME,
                CalendarContract.Events.CALENDAR_ID,
                CalendarContract.Events.RRULE,
                CalendarContract.Events.DELETED,
                CalendarContract.Events.STATUS
            )

            val safeStatusProjection = arrayOf(
                CalendarContract.Events._ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DESCRIPTION,
                CalendarContract.Events.EVENT_LOCATION,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.ALL_DAY,
                CalendarContract.Events.CALENDAR_COLOR,
                CalendarContract.Events.CALENDAR_DISPLAY_NAME,
                CalendarContract.Events.CALENDAR_ID,
                CalendarContract.Events.RRULE,
                CalendarContract.Events.DELETED,
                CalendarContract.Events.STATUS
            )

            val coreProjection = arrayOf(
                CalendarContract.Events._ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DESCRIPTION,
                CalendarContract.Events.EVENT_LOCATION,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.ALL_DAY,
                CalendarContract.Events.CALENDAR_COLOR,
                CalendarContract.Events.CALENDAR_DISPLAY_NAME,
                CalendarContract.Events.CALENDAR_ID,
                CalendarContract.Events.RRULE
            )

            val rangeClause =
                "${CalendarContract.Events.DTSTART} <= ? AND (${CalendarContract.Events.DTEND} >= ? OR (${CalendarContract.Events.DTEND} IS NULL AND ${CalendarContract.Events.DTSTART} >= ?))"
            val fullSelectionBuilder = StringBuilder(
                "${CalendarContract.Events.DELETED} = 0 AND (${CalendarContract.Events.STATUS} IS NULL OR ${CalendarContract.Events.STATUS} != ${CalendarContract.Events.STATUS_CANCELED}) AND $rangeClause"
            )
            val coreSelectionBuilder = StringBuilder(
                "${CalendarContract.Events.DELETED} = 0 AND $rangeClause"
            )
            val argsList = mutableListOf(endMillis.toString(), startMillis.toString(), startMillis.toString())

            if (!calendarIds.isNullOrEmpty()) {
                val placeholders = calendarIds.joinToString(",") { "?" }
                val calClause = " AND ${CalendarContract.Events.CALENDAR_ID} IN ($placeholders)"
                fullSelectionBuilder.append(calClause)
                coreSelectionBuilder.append(calClause)
                calendarIds.forEach { argsList.add(it.toString()) }
            }

            val argsArray = argsList.toTypedArray()
            val cursor = queryEventsWithFallback(
                fullProjection = fullProjection,
                safeStatusProjection = safeStatusProjection,
                coreProjection = coreProjection,
                fullSelection = fullSelectionBuilder.toString(),
                coreSelection = coreSelectionBuilder.toString(),
                selectionArgs = argsArray
            )

            var inactiveEventIds: Set<Long>? = null
            cursor?.use { c ->
                val idIdx = c.getColumnIndex(CalendarContract.Events._ID)
                val titleIdx = c.getColumnIndex(CalendarContract.Events.TITLE)
                val descIdx = c.getColumnIndex(CalendarContract.Events.DESCRIPTION)
                val locIdx = c.getColumnIndex(CalendarContract.Events.EVENT_LOCATION)
                val startIdx = c.getColumnIndex(CalendarContract.Events.DTSTART)
                val endIdx = c.getColumnIndex(CalendarContract.Events.DTEND)
                val allDayIdx = c.getColumnIndex(CalendarContract.Events.ALL_DAY)
                val displayColorIdx = c.getColumnIndex(CalendarContract.Events.DISPLAY_COLOR)
                val eventColorIdx = c.getColumnIndex(CalendarContract.Events.EVENT_COLOR)
                val calColorIdx = c.getColumnIndex(CalendarContract.Events.CALENDAR_COLOR)
                val eventColorKeyIdx = c.getColumnIndex(CalendarContract.Events.EVENT_COLOR_KEY)
                val calNameIdx = c.getColumnIndex(CalendarContract.Events.CALENDAR_DISPLAY_NAME)
                val calIdIdx = c.getColumnIndex(CalendarContract.Events.CALENDAR_ID)
                val rruleIdx = c.getColumnIndex(CalendarContract.Events.RRULE)
                val deletedIdx = c.getColumnIndex(CalendarContract.Events.DELETED)
                val statusIdx = c.getColumnIndex(CalendarContract.Events.STATUS)

                val needsInactiveCrossCheck = deletedIdx == -1 || statusIdx == -1
                if (needsInactiveCrossCheck) {
                    inactiveEventIds = queryInactiveEventIds(calendarIds)
                }

                while (c.moveToNext()) {
                    val isDeleted = deletedIdx != -1 && !c.isNull(deletedIdx) && c.getInt(deletedIdx) != 0
                    val eventStatus = if (statusIdx != -1 && !c.isNull(statusIdx)) c.getInt(statusIdx) else null
                    val id = if (idIdx != -1 && !c.isNull(idIdx)) c.getLong(idIdx) else -1L
                    if (id < 0L ||
                        isDeleted ||
                        eventStatus == CalendarContract.Events.STATUS_CANCELED ||
                        inactiveEventIds?.contains(id) == true
                    ) {
                        continue
                    }

                    val title = (if (titleIdx != -1) c.getString(titleIdx) else null)
                        ?.takeIf { it.isNotBlank() } ?: "(No title)"
                    val desc = if (descIdx != -1) c.getString(descIdx) else null
                    val loc = if (locIdx != -1) c.getString(locIdx) else null
                    val rawStart = if (startIdx != -1) c.getLong(startIdx) else 0L
                    val rawEnd = if (endIdx != -1 && !c.isNull(endIdx)) c.getLong(endIdx) else rawStart + 3600000L
                    val allDay = if (allDayIdx != -1) c.getInt(allDayIdx) == 1 else false
                    val start = if (allDay) CalendarDateFormatter.utcAllDayToLocalMillis(rawStart) else rawStart
                    val end = if (allDay) CalendarDateFormatter.utcAllDayToLocalMillis(rawEnd) else rawEnd
                    val displayColor = if (displayColorIdx != -1 && !c.isNull(displayColorIdx)) c.getInt(displayColorIdx) else null
                    val eventColor = if (eventColorIdx != -1 && !c.isNull(eventColorIdx)) c.getInt(eventColorIdx) else null
                    val calColor = if (calColorIdx != -1 && !c.isNull(calColorIdx)) c.getInt(calColorIdx) else null
                    val eventColorKey = if (eventColorKeyIdx != -1 && !c.isNull(eventColorKeyIdx)) c.getString(eventColorKeyIdx) else null
                    val calName = if (calNameIdx != -1) c.getString(calNameIdx) ?: "Google Calendar" else "Google Calendar"
                    val sourceCalId = if (calIdIdx != -1 && !c.isNull(calIdIdx)) c.getLong(calIdIdx) else -1L
                    val rrule = if (rruleIdx != -1) c.getString(rruleIdx) else null

                    val colorHex = CalendarColorMapper.resolveEventColor(
                        CalendarEventColorProperties(
                            eventColor = eventColor,
                            calendarColor = calColor,
                            displayColor = displayColor,
                            eventColorKey = eventColorKey,
                            calendarDisplayName = calName
                        ),
                        contentResolver = context.contentResolver
                    )

                    events.add(
                        EventEntity(
                            id = "dev_${id}_$start",
                            calendarId = calName,
                            sourceCalendarId = sourceCalId,
                            parentEventId = id,
                            title = title,
                            description = desc,
                            location = loc,
                            startMillis = start,
                            endMillis = if (end <= start) start + 3600000L else end,
                            isAllDay = allDay,
                            isRecurring = !rrule.isNullOrBlank(),
                            colorHex = colorHex,
                            htmlLink = "content://com.android.calendar/events/$id",
                            dayHeader = CalendarDateFormatter.computeCanonicalDayHeader(start),
                            isFirstOfDay = false
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            onQueryError("Permission denied querying Events: ${e.message}")
            AppLogger.w(AppLogger.TAG_REPO, "Permission denied querying CalendarContract.Events", e)
        } catch (e: Exception) {
            onQueryError("Events query failed: ${e.message ?: e.javaClass.simpleName}")
            AppLogger.e(AppLogger.TAG_REPO, "Error querying CalendarContract.Events", e)
        }
        return events
    }

    private fun queryInstancesWithFallback(
        uri: android.net.Uri,
        fullProjection: Array<String>,
        safeStatusProjection: Array<String>,
        coreProjection: Array<String>,
        fullSelection: String,
        coreSelection: String?,
        selectionArgs: Array<String>?
    ): android.database.Cursor? {
        return try {
            context.contentResolver.query(
                uri,
                fullProjection,
                fullSelection,
                selectionArgs,
                "${CalendarContract.Instances.BEGIN} ASC"
            )
        } catch (e: Exception) {
            if (e !is IllegalArgumentException && e !is SQLiteException) throw e
            AppLogger.w(AppLogger.TAG_REPO, "Extended Instances projection rejected; retrying with status-filtered projection", e)
            try {
                context.contentResolver.query(
                    uri,
                    safeStatusProjection,
                    fullSelection,
                    selectionArgs,
                    "${CalendarContract.Instances.BEGIN} ASC"
                )
            } catch (e2: Exception) {
                if (e2 !is IllegalArgumentException && e2 !is SQLiteException) throw e2
                AppLogger.w(AppLogger.TAG_REPO, "Status-filtered Instances projection rejected; retrying with core projection", e2)
                context.contentResolver.query(
                    uri,
                    coreProjection,
                    coreSelection,
                    selectionArgs,
                    "${CalendarContract.Instances.BEGIN} ASC"
                )
            }
        }
    }

    private fun queryEventsWithFallback(
        fullProjection: Array<String>,
        safeStatusProjection: Array<String>,
        coreProjection: Array<String>,
        fullSelection: String,
        coreSelection: String,
        selectionArgs: Array<String>
    ): android.database.Cursor? {
        return try {
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                fullProjection,
                fullSelection,
                selectionArgs,
                "${CalendarContract.Events.DTSTART} ASC"
            )
        } catch (e: Exception) {
            if (e !is IllegalArgumentException && e !is SQLiteException) throw e
            AppLogger.w(AppLogger.TAG_REPO, "Extended Events projection rejected; retrying with status-filtered projection", e)
            try {
                context.contentResolver.query(
                    CalendarContract.Events.CONTENT_URI,
                    safeStatusProjection,
                    fullSelection,
                    selectionArgs,
                    "${CalendarContract.Events.DTSTART} ASC"
                )
            } catch (e2: Exception) {
                if (e2 !is IllegalArgumentException && e2 !is SQLiteException) throw e2
                AppLogger.w(AppLogger.TAG_REPO, "Status-filtered Events projection rejected; retrying with core projection", e2)
                context.contentResolver.query(
                    CalendarContract.Events.CONTENT_URI,
                    coreProjection,
                    coreSelection,
                    selectionArgs,
                    "${CalendarContract.Events.DTSTART} ASC"
                )
            }
        }
    }

    /**
     * Queries event IDs marked deleted or canceled in [CalendarContract.Events] so core fallback
     * projections on OEM providers still exclude soft-deleted or canceled items.
     */
    private fun queryInactiveEventIds(calendarIds: Set<Long>?): Set<Long> {
        val inactiveIds = mutableSetOf<Long>()
        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.DELETED,
            CalendarContract.Events.STATUS
        )
        val baseFilter =
            "(${CalendarContract.Events.DELETED} != 0 OR ${CalendarContract.Events.STATUS} = ${CalendarContract.Events.STATUS_CANCELED})"
        val args: Array<String>?
        val selection = if (!calendarIds.isNullOrEmpty()) {
            val placeholders = calendarIds.joinToString(",") { "?" }
            args = calendarIds.map { it.toString() }.toTypedArray()
            "$baseFilter AND ${CalendarContract.Events.CALENDAR_ID} IN ($placeholders)"
        } else {
            args = null
            baseFilter
        }
        try {
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                projection,
                selection,
                args,
                null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CalendarContract.Events._ID)
                val deletedIdx = cursor.getColumnIndex(CalendarContract.Events.DELETED)
                val statusIdx = cursor.getColumnIndex(CalendarContract.Events.STATUS)
                while (cursor.moveToNext()) {
                    val id = if (idIdx != -1 && !cursor.isNull(idIdx)) cursor.getLong(idIdx) else null
                    val deleted = deletedIdx != -1 && !cursor.isNull(deletedIdx) && cursor.getInt(deletedIdx) != 0
                    val status = if (statusIdx != -1 && !cursor.isNull(statusIdx)) cursor.getInt(statusIdx) else null
                    if (id != null && (deleted || status == CalendarContract.Events.STATUS_CANCELED)) {
                        inactiveIds.add(id)
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.w(AppLogger.TAG_REPO, "Unable to cross-check inactive CalendarContract event IDs", e)
        }
        return inactiveIds
    }
}
