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
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.dao.EventDao
import com.example.data.db.AppDatabase
import com.example.data.model.AppError
import com.example.data.model.EventEntity
import com.example.data.model.OperationResult
import com.example.data.pref.WidgetPreferences
import com.example.data.pref.WidgetPreferencesManager
import com.example.data.repository.CalendarRepository
import com.example.widget.CalendarAgendaViewsFactory
import com.example.widget.CalendarAgendaWidgetProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class WidgetDeleteRefreshTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var eventDao: EventDao
    private lateinit var prefsManager: WidgetPreferencesManager
    private lateinit var repository: CalendarRepository
    private lateinit var provider: DeletableCalendarProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val providerInfo = ProviderInfo().apply {
            authority = CalendarContract.AUTHORITY
        }
        provider = Robolectric.buildContentProvider(DeletableCalendarProvider::class.java)
            .create(providerInfo)
            .get()
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)

        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        eventDao = database.eventDao()
        prefsManager = WidgetPreferencesManager.getInstance(context)
        prefsManager.setLastSuccessfulSyncMillis(0L)
        prefsManager.updatePreferences(WidgetPreferences())
        repository = CalendarRepository(context, eventDao, prefsManager)
        repository.updatePermissionState(explicitGrant = true)
    }

    @After
    fun tearDown() {
        provider.clearAll()
        database.close()
    }

    @Test
    fun `soft_deleted_and_canceled_calendar_entries_are_removed_from_widget_after_refresh`() = runBlocking {
        val now = System.currentTimeMillis()
        provider.events.add(
            ProviderEvent(
                id = 501L,
                title = "Keep Standup",
                startMillis = now + TimeUnit.HOURS.toMillis(1),
                endMillis = now + TimeUnit.HOURS.toMillis(2),
                deleted = 0,
                status = CalendarContract.Events.STATUS_CONFIRMED
            )
        )
        provider.events.add(
            ProviderEvent(
                id = 502L,
                title = "Deleted Externally",
                startMillis = now + TimeUnit.HOURS.toMillis(3),
                endMillis = now + TimeUnit.HOURS.toMillis(4),
                deleted = 0,
                status = CalendarContract.Events.STATUS_CONFIRMED
            )
        )
        provider.events.add(
            ProviderEvent(
                id = 503L,
                title = "Canceled Recurring Instance",
                startMillis = now + TimeUnit.HOURS.toMillis(5),
                endMillis = now + TimeUnit.HOURS.toMillis(6),
                deleted = 0,
                status = CalendarContract.Events.STATUS_CONFIRMED
            )
        )

        // Initial sync populates all 3 entries in widget factory
        repository.syncEvents(forceRefresh = true)
        val factory = CalendarAgendaViewsFactory(context, Intent(), repository)
        factory.onCreate()
        assertEquals(3, factory.count)

        // Simulate Google Calendar soft-deleting event 502 (DELETED=1) and canceling event 503 (STATUS_CANCELED)
        // Even if the provider still returns those rows in cursor, CalendarProviderDataSource must filter them out.
        provider.events.first { it.id == 502L }.deleted = 1
        provider.events.first { it.id == 503L }.status = CalendarContract.Events.STATUS_CANCELED

        val revisionBeforeRefresh = prefsManager.widgetDataRevision.value
        CalendarAgendaWidgetProvider.performForceSync(
            context = context,
            forceRefresh = true,
            repositoryOverride = repository
        )

        assertTrue(
            "Widget data revision must advance after refresh so active Glance sessions reload",
            prefsManager.widgetDataRevision.value > revisionBeforeRefresh
        )

        factory.onDataSetChanged()
        assertEquals(1, factory.count)
        val remaining = repository.getUpcomingEventsSync()
        assertEquals(1, remaining.size)
        assertEquals("Keep Standup", remaining.first().title)
    }

    @Test
    fun `deleting_last_calendar_entry_leaves_widget_empty_after_refresh_even_with_direct_events_fallback`() = runBlocking {
        val now = System.currentTimeMillis()
        provider.events.add(
            ProviderEvent(
                id = 601L,
                title = "Only Event Today",
                startMillis = now + TimeUnit.HOURS.toMillis(2),
                endMillis = now + TimeUnit.HOURS.toMillis(3),
                deleted = 0,
                status = CalendarContract.Events.STATUS_CONFIRMED
            )
        )

        repository.syncEvents(forceRefresh = true)
        val factory = CalendarAgendaViewsFactory(context, Intent(), repository)
        factory.onCreate()
        assertEquals(1, factory.count)

        // Mark the only event as canceled in provider (Instances now yields 0, triggering fetchDirectEvents fallback)
        provider.events.first { it.id == 601L }.status = CalendarContract.Events.STATUS_CANCELED

        CalendarAgendaWidgetProvider.performForceSync(
            context = context,
            forceRefresh = true,
            repositoryOverride = repository
        )

        factory.onDataSetChanged()
        assertEquals(0, factory.count)
        assertTrue(repository.getUpcomingEventsSync().isEmpty())
    }

    @Test
    fun `in_app_delete_removes_all_cached_instances_of_parent_event_and_provider_row`() = runBlocking {
        val now = System.currentTimeMillis()
        val firstStart = now + TimeUnit.HOURS.toMillis(2)
        val secondStart = now + TimeUnit.DAYS.toMillis(1)
        provider.events.add(
            ProviderEvent(
                id = 701L,
                title = "Weekly Sync",
                startMillis = firstStart,
                endMillis = firstStart + TimeUnit.HOURS.toMillis(1),
                deleted = 0,
                status = CalendarContract.Events.STATUS_CONFIRMED
            )
        )

        eventDao.insertEvents(
            listOf(
                EventEntity(
                    id = "dev_701_$firstStart",
                    parentEventId = 701L,
                    title = "Weekly Sync",
                    startMillis = firstStart,
                    endMillis = firstStart + TimeUnit.HOURS.toMillis(1),
                    isRecurring = true
                ),
                EventEntity(
                    id = "dev_701_$secondStart",
                    parentEventId = 701L,
                    title = "Weekly Sync",
                    startMillis = secondStart,
                    endMillis = secondStart + TimeUnit.HOURS.toMillis(1),
                    isRecurring = true
                )
            )
        )
        prefsManager.setLastSuccessfulSyncMillis(now)

        val result = repository.deleteEvent("dev_701_$firstStart")
        assertTrue(result is OperationResult.Success)
        assertTrue(provider.deletedIds.contains(701L))
        assertEquals(0, eventDao.getEventCount())
        assertTrue(repository.getUpcomingEventsSync().isEmpty())
    }

    @Test
    fun `in_app_delete_of_synced_event_requires_write_permission`() = runBlocking {
        val now = System.currentTimeMillis()
        val start = now + TimeUnit.HOURS.toMillis(2)
        eventDao.insertEvent(
            EventEntity(
                id = "dev_801_$start",
                parentEventId = 801L,
                title = "Read-Only Synced Event",
                startMillis = start,
                endMillis = start + TimeUnit.HOURS.toMillis(1)
            )
        )
        repository.updatePermissionState(explicitGrant = false)

        val result = repository.deleteEvent("dev_801_$start")
        assertTrue(result is OperationResult.Failure)
        assertTrue((result as OperationResult.Failure).error is AppError.PermissionDenied)
        assertFalse(provider.deletedIds.contains(801L))
        assertEquals(1, eventDao.getEventCount())
    }
}

private data class ProviderEvent(
    val id: Long,
    val title: String,
    val startMillis: Long,
    val endMillis: Long,
    var deleted: Int = 0,
    var status: Int = CalendarContract.Events.STATUS_CONFIRMED
)

private class DeletableCalendarProvider : ContentProvider() {
    val events = mutableListOf<ProviderEvent>()
    val deletedIds = mutableSetOf<Long>()

    fun clearAll() {
        events.clear()
        deletedIds.clear()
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
                }.toTypedArray()
                cursor.addRow(row)
            }

            path.startsWith("/instances/when/") -> {
                // Deliberately return ALL rows (including deleted=1 / STATUS_CANCELED) to verify
                // CalendarProviderDataSource filters them out defensively.
                events.forEach { evt ->
                    val row = cols.map { col ->
                        when (col) {
                            CalendarContract.Instances.EVENT_ID -> evt.id
                            CalendarContract.Instances.TITLE -> evt.title
                            CalendarContract.Instances.BEGIN -> evt.startMillis
                            CalendarContract.Instances.END -> evt.endMillis
                            CalendarContract.Instances.ALL_DAY -> 0
                            CalendarContract.Instances.CALENDAR_DISPLAY_NAME -> "Primary"
                            CalendarContract.Instances.CALENDAR_ID -> 1L
                            CalendarContract.Events.DELETED -> evt.deleted
                            CalendarContract.Instances.STATUS -> evt.status
                            else -> null
                        }
                    }.toTypedArray()
                    cursor.addRow(row)
                }
            }

            path.startsWith("/events") -> {
                // Deliberately return ALL rows (including deleted=1 / STATUS_CANCELED) to verify
                // fetchDirectEvents filters them out defensively.
                events.forEach { evt ->
                    val row = cols.map { col ->
                        when (col) {
                            CalendarContract.Events._ID -> evt.id
                            CalendarContract.Events.TITLE -> evt.title
                            CalendarContract.Events.DTSTART -> evt.startMillis
                            CalendarContract.Events.DTEND -> evt.endMillis
                            CalendarContract.Events.ALL_DAY -> 0
                            CalendarContract.Events.CALENDAR_DISPLAY_NAME -> "Primary"
                            CalendarContract.Events.CALENDAR_ID -> 1L
                            CalendarContract.Events.DELETED -> evt.deleted
                            CalendarContract.Events.STATUS -> evt.status
                            else -> null
                        }
                    }.toTypedArray()
                    cursor.addRow(row)
                }
            }
        }
        return cursor
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
        deletedIds.add(id)
        val target = events.firstOrNull { it.id == id } ?: return 0
        target.deleted = 1
        return 1
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun getType(uri: Uri): String? = null
}
