package com.example

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.util.Log
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.example.data.dao.EventDao
import com.example.data.db.AppDatabase
import com.example.data.model.OperationResult
import com.example.data.pref.WidgetPreferences
import com.example.data.pref.WidgetPreferencesManager
import com.example.data.repository.CalendarRepository
import com.example.util.CalendarDateFormatter
import com.example.widget.CalendarAgendaViewsFactory
import com.example.widget.CalendarAgendaWidgetProvider
import com.example.widget.CalendarGlanceWidgetContent
import com.example.widget.GlanceWidgetUpdater
import com.example.widget.WidgetThemeHelper
import com.example.worker.CalendarSyncWorker
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetUpdateSyncTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var eventDao: EventDao
    private lateinit var prefsManager: WidgetPreferencesManager
    private lateinit var repository: CalendarRepository
    private lateinit var provider: UpdatableCalendarProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        if (!WorkManager.isInitialized()) {
            val wmConfig = Configuration.Builder()
                .setMinimumLoggingLevel(Log.DEBUG)
                .setExecutor(SynchronousExecutor())
                .build()
            WorkManagerTestInitHelper.initializeTestWorkManager(context, wmConfig)
        }

        val providerInfo = ProviderInfo().apply {
            authority = CalendarContract.AUTHORITY
        }
        provider = Robolectric.buildContentProvider(UpdatableCalendarProvider::class.java)
            .create(providerInfo)
            .get()
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)

        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        eventDao = database.eventDao()
        prefsManager = WidgetPreferencesManager.getInstance(context)
        prefsManager.setLastSuccessfulSyncMillis(0L)
        prefsManager.updatePreferences(WidgetPreferences(showLocations = true, showDayHeaders = true))
        repository = CalendarRepository(context, eventDao, prefsManager)
        repository.updatePermissionState(explicitGrant = true)
        CalendarSyncWorker.repositoryProviderForTesting = { repository }
    }

    @After
    fun tearDown() {
        CalendarSyncWorker.repositoryProviderForTesting = null
        GlanceWidgetUpdater.testUpdateObserver = null
        provider.clearAll()
        database.close()
    }

    @Test
    fun `external_calendar_entry_update_syncs_to_classic_and_glance_widgets`() = runBlocking {
        val start = CalendarDateFormatter.getStartOfTodayMillis() + TimeUnit.HOURS.toMillis(14)
        val end = start + TimeUnit.HOURS.toMillis(1)
        provider.events.add(
            UpdatableProviderEvent(
                id = 2001L,
                title = "Initial Design Review",
                location = "Room 1A",
                startMillis = start,
                endMillis = end,
                colorInt = 0xFF1A73E8.toInt()
            )
        )

        val initialSync = repository.syncEvents(forceRefresh = true)
        assertTrue(initialSync is OperationResult.Success)

        val factory = CalendarAgendaViewsFactory(context, Intent(), repository)
        factory.onCreate()
        assertEquals(1, factory.count)
        assertEquals("Initial Design Review", applyRowTitle(factory, 0))

        // Simulate external Google Calendar edit: title, location, and time changed
        val newStart = start + TimeUnit.HOURS.toMillis(2)
        val newEnd = newStart + TimeUnit.MINUTES.toMillis(90)
        provider.events.first { it.id == 2001L }.apply {
            title = "Updated Launch Review"
            location = "Main Auditorium"
            startMillis = newStart
            endMillis = newEnd
            colorInt = 0xFF0B8043.toInt()
        }

        val revBefore = prefsManager.widgetDataRevision.value
        var glanceObserverCount = 0
        GlanceWidgetUpdater.testUpdateObserver = { _, _ -> glanceObserverCount++ }

        CalendarAgendaWidgetProvider.performForceSync(
            context = context,
            forceRefresh = false,
            repositoryOverride = repository
        )

        assertTrue(
            "Widget data revision must advance after updated entry sync",
            prefsManager.widgetDataRevision.value > revBefore
        )
        assertEquals(1, glanceObserverCount)

        factory.onDataSetChanged()
        assertEquals(1, factory.count)
        val inflated = factory.getViewAt(0)!!
        val rowView = inflated.apply(context, FrameLayout(context))
        assertEquals(
            "Updated Launch Review",
            rowView.findViewById<TextView>(R.id.widget_item_title).text.toString()
        )
        assertEquals(
            "Main Auditorium",
            rowView.findViewById<TextView>(R.id.widget_item_location).text.toString()
        )

        val updatedEvents = repository.getUpcomingEventsSync()
        assertEquals(1, updatedEvents.size)
        assertEquals(newStart, updatedEvents.first().startMillis)
        assertEquals(newEnd, updatedEvents.first().endMillis)

        val prefs = prefsManager.getPreferences()
        val theme = WidgetThemeHelper.resolveColors(context, prefs)
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(DpSize(300.dp, 260.dp))
            provideComposable {
                CalendarGlanceWidgetContent(
                    events = updatedEvents,
                    prefs = prefs,
                    theme = theme,
                    hasPermission = true,
                    syncRevision = 2,
                    lastSyncMillis = prefsManager.getLastSuccessfulSyncMillis()
                )
            }
            onNode(hasText("Updated Launch Review")).assertExists()
            onNode(hasText("Main Auditorium")).assertExists()
        }
    }

    @Test
    fun `in_app_update_to_tomorrow_all_day_uses_selection_fallback_and_persists_through_sync`() = runBlocking {
        val todayNoon = CalendarDateFormatter.getStartOfTodayMillis() + TimeUnit.HOURS.toMillis(12)
        val initialEnd = todayNoon + TimeUnit.HOURS.toMillis(1)
        provider.requireSelectionUpdate = true
        provider.events.add(
            UpdatableProviderEvent(
                id = 2101L,
                title = "Original Appointment",
                location = "Clinic A",
                startMillis = todayNoon,
                endMillis = initialEnd
            )
        )

        repository.syncEvents(forceRefresh = true)
        val syncedId = "dev_2101_$todayNoon"

        val tomorrowStart = CalendarDateFormatter.getStartOfTodayMillis() + CalendarRepository.DAY_MILLIS
        val updateResult = repository.updateEvent(
            eventId = syncedId,
            title = "All-Day Offsite",
            location = "Mountain Lodge",
            description = "Moved to tomorrow",
            startMillis = tomorrowStart,
            endMillis = tomorrowStart,
            isAllDay = true,
            colorHex = "#0B8043"
        )
        assertTrue(updateResult is OperationResult.Success)
        assertTrue(
            "Selection-based provider update fallback must execute when appended-ID update returns 0",
            provider.updatedIds.contains(2101L)
        )

        val cached = repository.getUpcomingEventsSync()
        assertEquals(1, cached.size)
        assertEquals("All-Day Offsite", cached.first().title)
        assertTrue(cached.first().isAllDay)
        assertTrue(cached.first().endMillis >= tomorrowStart + CalendarRepository.DAY_MILLIS)

        val factory = CalendarAgendaViewsFactory(context, Intent(), repository)
        factory.onCreate()
        assertEquals(1, factory.count)
        val rowView = factory.getViewAt(0)!!.apply(context, FrameLayout(context))
        assertEquals("All-Day Offsite", rowView.findViewById<TextView>(R.id.widget_item_title).text.toString())
        assertEquals("Mountain Lodge", rowView.findViewById<TextView>(R.id.widget_item_location).text.toString())
        assertEquals(
            context.getString(R.string.day_header_tomorrow).uppercase(),
            rowView.findViewById<TextView>(R.id.widget_item_date_header).text.toString()
        )
        assertEquals(
            context.getString(R.string.event_all_day_label),
            rowView.findViewById<TextView>(R.id.widget_item_time).text.toString()
        )

        // Subsequent background sync from provider retains updated title/location/all-day state
        val resync = repository.syncEvents(forceRefresh = false)
        assertTrue(resync is OperationResult.Success)
        factory.onDataSetChanged()
        assertEquals(1, factory.count)
        assertEquals("All-Day Offsite", applyRowTitle(factory, 0))
    }

    @Test
    fun `calendar_sync_worker_refreshes_glance_once_and_updates_classic_widget_on_provider_edit`() = runBlocking {
        val start = CalendarDateFormatter.getStartOfTodayMillis() + TimeUnit.HOURS.toMillis(15)
        provider.events.add(
            UpdatableProviderEvent(
                id = 2201L,
                title = "Initial Sync Meeting",
                location = "Desk 3",
                startMillis = start,
                endMillis = start + TimeUnit.HOURS.toMillis(1)
            )
        )
        repository.syncEvents(forceRefresh = true)

        // External update sets a blank title to verify fallback normalization too
        provider.events.first { it.id == 2201L }.apply {
            title = "   "
            location = "Online Meet"
        }

        val revBefore = prefsManager.widgetDataRevision.value
        val observerTimestamps = mutableListOf<Long>()
        GlanceWidgetUpdater.testUpdateObserver = { _, ts -> observerTimestamps.add(ts) }

        val worker = TestListenableWorkerBuilder<CalendarSyncWorker>(context)
            .setInputData(workDataOf(CalendarSyncWorker.KEY_FORCE_REFRESH to true))
            .build()
        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        assertEquals(1, observerTimestamps.size)
        assertTrue(observerTimestamps.single() > 0L)
        assertTrue(prefsManager.widgetDataRevision.value > revBefore)

        val factory = CalendarAgendaViewsFactory(context, Intent(), repository)
        factory.onCreate()
        assertEquals(1, factory.count)
        val rowView = factory.getViewAt(0)!!.apply(context, FrameLayout(context))
        assertEquals("(No title)", rowView.findViewById<TextView>(R.id.widget_item_title).text.toString())
        assertEquals("Online Meet", rowView.findViewById<TextView>(R.id.widget_item_location).text.toString())
    }

    private fun applyRowTitle(factory: CalendarAgendaViewsFactory, position: Int): String {
        val rv = factory.getViewAt(position)
        assertNotNull(rv)
        val view = rv!!.apply(context, FrameLayout(context))
        return view.findViewById<TextView>(R.id.widget_item_title).text.toString()
    }
}

private data class UpdatableProviderEvent(
    val id: Long,
    var title: String,
    var location: String?,
    var startMillis: Long,
    var endMillis: Long,
    var isAllDay: Int = 0,
    var colorInt: Int = 0xFF1A73E8.toInt(),
    var deleted: Int = 0,
    var status: Int = CalendarContract.Events.STATUS_CONFIRMED
)

private class UpdatableCalendarProvider : ContentProvider() {
    val events = mutableListOf<UpdatableProviderEvent>()
    val updatedIds = mutableSetOf<Long>()
    @Volatile var requireSelectionUpdate: Boolean = false

    fun clearAll() {
        events.clear()
        updatedIds.clear()
        requireSelectionUpdate = false
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val path = uri.path ?: ""
        val cols = projection ?: arrayOf(CalendarContract.Events._ID)
        val cursor = MatrixCursor(cols)
        when {
            path.startsWith("/calendars") -> {
                val row = cols.map { col ->
                    when (col) {
                        CalendarContract.Calendars._ID -> 1L
                        CalendarContract.Calendars.ACCOUNT_NAME -> "user@example.com"
                        CalendarContract.Calendars.ACCOUNT_TYPE -> "com.google"
                        CalendarContract.Calendars.CALENDAR_DISPLAY_NAME -> "Primary"
                        CalendarContract.Calendars.IS_PRIMARY -> 1
                        CalendarContract.Calendars.VISIBLE -> 1
                        CalendarContract.Calendars.SYNC_EVENTS -> 1
                        CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL -> CalendarContract.Calendars.CAL_ACCESS_OWNER
                        else -> null
                    }
                }.toTypedArray<Any?>()
                cursor.addRow(row)
            }

            path.startsWith("/instances/when/") -> {
                events.filter { it.deleted == 0 && it.status != CalendarContract.Events.STATUS_CANCELED }
                    .forEach { evt ->
                        val row = cols.map { col ->
                            when (col) {
                                CalendarContract.Instances.EVENT_ID -> evt.id
                                CalendarContract.Instances.TITLE -> evt.title
                                CalendarContract.Instances.EVENT_LOCATION -> evt.location
                                CalendarContract.Instances.BEGIN -> evt.startMillis
                                CalendarContract.Instances.END -> evt.endMillis
                                CalendarContract.Instances.ALL_DAY -> evt.isAllDay
                                CalendarContract.Instances.DISPLAY_COLOR -> evt.colorInt
                                CalendarContract.Instances.EVENT_COLOR -> evt.colorInt
                                CalendarContract.Instances.CALENDAR_DISPLAY_NAME -> "Primary"
                                CalendarContract.Instances.CALENDAR_ID -> 1L
                                CalendarContract.Events.DELETED -> evt.deleted
                                CalendarContract.Instances.STATUS -> evt.status
                                else -> null
                            }
                        }.toTypedArray<Any?>()
                        cursor.addRow(row)
                    }
            }

            path.startsWith("/events") -> {
                events.filter { it.deleted == 0 && it.status != CalendarContract.Events.STATUS_CANCELED }
                    .forEach { evt ->
                        val row = cols.map { col ->
                            when (col) {
                                CalendarContract.Events._ID -> evt.id
                                CalendarContract.Events.TITLE -> evt.title
                                CalendarContract.Events.EVENT_LOCATION -> evt.location
                                CalendarContract.Events.DTSTART -> evt.startMillis
                                CalendarContract.Events.DTEND -> evt.endMillis
                                CalendarContract.Events.ALL_DAY -> evt.isAllDay
                                CalendarContract.Events.DISPLAY_COLOR -> evt.colorInt
                                CalendarContract.Events.EVENT_COLOR -> evt.colorInt
                                CalendarContract.Events.CALENDAR_DISPLAY_NAME -> "Primary"
                                CalendarContract.Events.CALENDAR_ID -> 1L
                                CalendarContract.Events.DELETED -> evt.deleted
                                CalendarContract.Events.STATUS -> evt.status
                                else -> null
                            }
                        }.toTypedArray<Any?>()
                        cursor.addRow(row)
                    }
            }
        }
        return cursor
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int {
        if (values == null) return 0
        val uriId = runCatching { ContentUris.parseId(uri) }.getOrNull()
        if (requireSelectionUpdate && uriId != null) {
            return 0
        }
        val targetId = uriId ?: selectionArgs?.firstOrNull()?.toLongOrNull() ?: return 0
        val target = events.firstOrNull { it.id == targetId } ?: return 0
        updatedIds.add(targetId)
        values.getAsString(CalendarContract.Events.TITLE)?.let { target.title = it }
        if (values.containsKey(CalendarContract.Events.EVENT_LOCATION)) {
            target.location = values.getAsString(CalendarContract.Events.EVENT_LOCATION)
        }
        values.getAsLong(CalendarContract.Events.DTSTART)?.let { rawStart ->
            val allDay = (values.getAsInteger(CalendarContract.Events.ALL_DAY) ?: target.isAllDay) == 1
            target.isAllDay = if (allDay) 1 else 0
            target.startMillis = rawStart
        }
        values.getAsLong(CalendarContract.Events.DTEND)?.let { target.endMillis = it }
        values.getAsInteger(CalendarContract.Events.EVENT_COLOR)?.let { target.colorInt = it }
        return 1
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun getType(uri: Uri): String? = null
}
