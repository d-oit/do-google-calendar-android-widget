package com.example

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.preferencesOf
import org.xmlpull.v1.XmlPullParser
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.EventEntity
import com.example.data.pref.GlanceCalendarFilter
import com.example.data.pref.WidgetPreferences
import com.example.data.pref.WidgetPreferencesManager
import com.example.data.repository.CalendarAccountInfo
import com.example.data.repository.CalendarRepository
import com.example.ui.theme.AgendaWidgetTheme
import com.example.widget.CalendarGlanceWidget
import com.example.widget.CalendarGlanceWidgetReceiver
import com.example.widget.GlanceWidgetConfigureActivity
import com.example.widget.GlanceWidgetConfigureScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GlanceWidgetConfigureTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var prefsManager: WidgetPreferencesManager
    private lateinit var repository: CalendarRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefsManager = WidgetPreferencesManager.getInstance(context)
        prefsManager.updatePreferences(WidgetPreferences())
        prefsManager.clearGlanceWidgetConfig(101)
        prefsManager.clearGlanceWidgetConfig(102)
        prefsManager.clearGlanceWidgetConfig(103)
        prefsManager.clearGlanceWidgetConfig(777)
        repository = CalendarRepository(context, database.eventDao(), prefsManager)
    }

    @After
    fun tearDown() {
        GlanceWidgetConfigureActivity.repositoryFactoryForTesting = null
        prefsManager.clearGlanceWidgetConfig(101)
        prefsManager.clearGlanceWidgetConfig(102)
        prefsManager.clearGlanceWidgetConfig(103)
        prefsManager.clearGlanceWidgetConfig(777)
        prefsManager.updatePreferences(WidgetPreferences())
        database.close()
    }

    @Test
    fun `manifest_and_widget_provider_register_GlanceWidgetConfigureActivity`() {
        val packageManager = context.packageManager
        val updateIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setPackage(context.packageName)
        val receivers = packageManager.queryBroadcastReceivers(
            updateIntent,
            PackageManager.GET_META_DATA
        )
        val glanceReceiver = receivers.firstOrNull {
            it.activityInfo?.name == CalendarGlanceWidgetReceiver::class.java.name
        }
        assertNotNull("CalendarGlanceWidgetReceiver must be registered as an AppWidget provider", glanceReceiver)
        val providerXmlResId = glanceReceiver!!.activityInfo.metaData?.getInt("android.appwidget.provider", 0) ?: 0
        assertEquals(R.xml.calendar_glance_widget_info, providerXmlResId)

        var configuredActivityName: String? = null
        context.resources.getXml(providerXmlResId).use { parser ->
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG && parser.name == "appwidget-provider") {
                    configuredActivityName = parser.getAttributeValue(
                        "http://schemas.android.com/apk/res/android",
                        "configure"
                    )
                    break
                }
                eventType = parser.next()
            }
        }
        assertEquals(GlanceWidgetConfigureActivity::class.java.name, configuredActivityName)

        val activityInfo = packageManager.getActivityInfo(
            ComponentName(context, GlanceWidgetConfigureActivity::class.java),
            PackageManager.GET_META_DATA
        )
        assertTrue(activityInfo.exported)
    }

    @Test
    fun `per_widget_glance_calendar_filter_persists_and_cleans_up_on_delete`() {
        assertNull(prefsManager.getGlanceCalendarFilter(101))

        val filterWork = GlanceCalendarFilter(
            isAllCalendarsSelected = false,
            selectedCalendarIds = setOf(10L)
        )
        val filterPersonal = GlanceCalendarFilter(
            isAllCalendarsSelected = false,
            selectedCalendarIds = setOf(20L, 30L)
        )

        prefsManager.setGlanceCalendarFilter(101, filterWork)
        prefsManager.setGlanceCalendarFilter(102, filterPersonal)

        assertEquals(filterWork, prefsManager.getGlanceCalendarFilter(101))
        assertEquals(filterPersonal, prefsManager.getGlanceCalendarFilter(102))

        // Unconfigured widget falls back to global WidgetPreferences
        prefsManager.updatePreferences(
            WidgetPreferences(
                isAllCalendarsSelected = false,
                selectedCalendarIds = setOf(99L)
            )
        )
        assertNull(prefsManager.getGlanceCalendarFilter(103))
        assertEquals(
            GlanceCalendarFilter(isAllCalendarsSelected = false, selectedCalendarIds = setOf(99L)),
            prefsManager.resolveEffectiveGlanceCalendarFilter(103)
        )

        // Deleting widget 101 via receiver clears only 101's configuration
        CalendarGlanceWidgetReceiver().onDeleted(context, intArrayOf(101))
        assertNull(prefsManager.getGlanceCalendarFilter(101))
        assertEquals(filterPersonal, prefsManager.getGlanceCalendarFilter(102))
    }

    @Test
    fun `repository_getUpcomingEventsSync_isolates_multiple_glance_widgets_and_extracts_state`() = runBlocking {
        val now = System.currentTimeMillis()
        val workEvent = EventEntity(
            id = "dev_10_$now",
            calendarId = "Work",
            sourceCalendarId = 10L,
            title = "Architecture Review",
            startMillis = now + 3_600_000L,
            endMillis = now + 7_200_000L,
            colorHex = "#1A73E8",
            dayHeader = "TODAY",
            isFirstOfDay = true
        )
        val personalEvent = EventEntity(
            id = "dev_20_$now",
            calendarId = "Personal",
            sourceCalendarId = 20L,
            title = "Dentist Checkup",
            startMillis = now + 10_800_000L,
            endMillis = now + 14_400_000L,
            colorHex = "#0B8043",
            dayHeader = "TODAY",
            isFirstOfDay = false
        )
        val familyEvent = EventEntity(
            id = "dev_30_$now",
            calendarId = "Family",
            sourceCalendarId = 30L,
            title = "Family Dinner",
            startMillis = now + 18_000_000L,
            endMillis = now + 21_600_000L,
            colorHex = "#D50000",
            dayHeader = "TODAY",
            isFirstOfDay = false
        )
        database.eventDao().replaceAllEvents(listOf(workEvent, personalEvent, familyEvent))

        // Global default (all calendars)
        prefsManager.updatePreferences(WidgetPreferences(isAllCalendarsSelected = true))
        val allEvents = repository.getUpcomingEventsSync()
        assertEquals(listOf("Architecture Review", "Dentist Checkup", "Family Dinner"), allEvents.map { it.title })

        // Widget 1: Work calendar only
        val workOnlyEvents = repository.getUpcomingEventsSync(
            GlanceCalendarFilter(isAllCalendarsSelected = false, selectedCalendarIds = setOf(10L))
        )
        assertEquals(listOf("Architecture Review"), workOnlyEvents.map { it.title })

        // Widget 2: Personal + Family
        val personalFamilyEvents = repository.getUpcomingEventsSync(
            GlanceCalendarFilter(isAllCalendarsSelected = false, selectedCalendarIds = setOf(20L, 30L))
        )
        assertEquals(listOf("Dentist Checkup", "Family Dinner"), personalFamilyEvents.map { it.title })

        // Empty custom filter yields zero events
        val noneEvents = repository.getUpcomingEventsSync(
            GlanceCalendarFilter(isAllCalendarsSelected = false, selectedCalendarIds = emptySet())
        )
        assertTrue(noneEvents.isEmpty())

        // Glance Preferences extraction
        assertNull(CalendarGlanceWidget.extractCalendarFilter(preferencesOf()))
        val extracted = CalendarGlanceWidget.extractCalendarFilter(
            preferencesOf(
                CalendarGlanceWidget.KEY_HAS_CUSTOM_CALENDAR_FILTER to true,
                CalendarGlanceWidget.KEY_ALL_CALENDARS to false,
                CalendarGlanceWidget.KEY_SELECTED_CALENDAR_IDS to setOf("10", "30", "invalid")
            )
        )
        assertEquals(
            GlanceCalendarFilter(isAllCalendarsSelected = false, selectedCalendarIds = setOf(10L, 30L)),
            extracted
        )
    }

    @Test
    fun `configure_screen_handles_missing_permission_and_disables_save`() {
        var permissionRequested = false
        var settingsOpened = false

        composeTestRule.setContent {
            AgendaWidgetTheme {
                GlanceWidgetConfigureScreen(
                    availableCalendars = emptyList(),
                    hasCalendarPermission = false,
                    initialFilter = GlanceCalendarFilter(),
                    isRefreshing = false,
                    isSaving = false,
                    onRequestPermission = { permissionRequested = true },
                    onOpenAppSettings = { settingsOpened = true },
                    onRefreshCalendars = {},
                    onSave = {},
                    onCancel = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("configure_permission_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("configure_save_button").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("configure_grant_permission_button").performClick()
        assertTrue(permissionRequested)

        composeTestRule.onNodeWithTag("configure_open_settings_button").performClick()
        assertTrue(settingsOpened)
    }

    @Test
    fun `configure_screen_groups_google_calendars_toggles_selection_searches_and_saves`() {
        val sampleCalendars = listOf(
            CalendarAccountInfo(
                id = 1L,
                accountName = "alex@gmail.com",
                displayName = "Alex Personal",
                accountType = "com.google",
                isPrimary = true,
                colorHex = "#1A73E8",
                isSyncEventsEnabled = true
            ),
            CalendarAccountInfo(
                id = 2L,
                accountName = "alex@gmail.com",
                displayName = "Team Engineering",
                accountType = "com.google",
                isPrimary = false,
                colorHex = "#0B8043",
                isSyncEventsEnabled = true
            ),
            CalendarAccountInfo(
                id = 3L,
                accountName = "alex@company.com",
                displayName = "Company Holidays",
                accountType = "com.google",
                isPrimary = false,
                colorHex = "#E67C73",
                isSyncEventsEnabled = false
            ),
            CalendarAccountInfo(
                id = 4L,
                accountName = "Phone Local",
                displayName = "Birthdays",
                accountType = "com.android.local",
                isPrimary = false,
                colorHex = "#8E24AA",
                isSyncEventsEnabled = true
            )
        )

        var savedFilter: GlanceCalendarFilter? = null

        composeTestRule.setContent {
            AgendaWidgetTheme {
                GlanceWidgetConfigureScreen(
                    availableCalendars = sampleCalendars,
                    hasCalendarPermission = true,
                    initialFilter = GlanceCalendarFilter(isAllCalendarsSelected = true),
                    isRefreshing = false,
                    isSaving = false,
                    onRequestPermission = {},
                    onOpenAppSettings = {},
                    onRefreshCalendars = {},
                    onSave = { savedFilter = it },
                    onCancel = {}
                )
            }
        }

        // Google & Other sections present, All Calendars initially ON
        composeTestRule.onNodeWithTag("configure_all_calendars_switch").assertIsOn()
        composeTestRule.onNodeWithTag("configure_save_button").assertIsEnabled()
        composeTestRule.onNodeWithTag("configure_calendar_list")
            .performScrollToNode(hasTestTag("configure_google_section_header"))
        composeTestRule.onNodeWithTag("configure_google_section_header").assertIsDisplayed()

        // Tapping a calendar row while "All Calendars" is ON smoothly transitions to custom mode
        composeTestRule.onNodeWithTag("configure_calendar_list")
            .performScrollToNode(hasTestTag("configure_calendar_row_1"))
        composeTestRule.onNodeWithTag("configure_calendar_row_1").performClick()
        composeTestRule.onNodeWithTag("configure_calendar_list")
            .performScrollToNode(hasTestTag("configure_all_calendars_switch"))
        composeTestRule.onNodeWithTag("configure_all_calendars_switch").assertIsOff()
        composeTestRule.onNodeWithTag("configure_calendar_list")
            .performScrollToNode(hasTestTag("configure_calendar_row_1"))
        composeTestRule.onNodeWithTag("configure_calendar_checkbox_1").assertIsOff()
        composeTestRule.onNodeWithTag("configure_calendar_list")
            .performScrollToNode(hasTestTag("configure_calendar_row_2"))
        composeTestRule.onNodeWithTag("configure_calendar_checkbox_2").assertIsOn()

        // Clear all triggers validation warning & disables Save
        composeTestRule.onNodeWithTag("configure_calendar_list")
            .performScrollToNode(hasTestTag("configure_clear_all_button"))
        composeTestRule.onNodeWithTag("configure_clear_all_button").performClick()
        composeTestRule.onNodeWithTag("configure_calendar_list")
            .performScrollToNode(hasTestTag("configure_no_selection_warning"))
        composeTestRule.onNodeWithTag("configure_no_selection_warning").assertIsDisplayed()
        composeTestRule.onNodeWithTag("configure_save_button").assertIsNotEnabled()

        // Search narrows list to Company Holidays and selects it
        composeTestRule.onNodeWithTag("configure_calendar_list")
            .performScrollToNode(hasTestTag("configure_calendar_search_input"))
        composeTestRule.onNodeWithTag("configure_calendar_search_input").performTextInput("Company")
        composeTestRule.onNodeWithTag("configure_calendar_list")
            .performScrollToNode(hasTestTag("configure_calendar_row_3"))
        assertEquals(1, composeTestRule.onAllNodesWithTag("configure_calendar_row_3").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("configure_calendar_row_1").fetchSemanticsNodes().size)

        composeTestRule.onNodeWithTag("configure_calendar_row_3").performClick()
        composeTestRule.onNodeWithTag("configure_save_button").assertIsEnabled()
        composeTestRule.onNodeWithTag("configure_save_button").performClick()

        assertEquals(
            GlanceCalendarFilter(isAllCalendarsSelected = false, selectedCalendarIds = setOf(3L)),
            savedFilter
        )
    }

    @Test
    fun `configure_activity_enforces_invalid_id_cancellation_and_saves_result_ok`() {
        // 1. Missing EXTRA_APPWIDGET_ID finishes immediately with RESULT_CANCELED
        val invalidController = Robolectric.buildActivity(
            GlanceWidgetConfigureActivity::class.java,
            Intent(context, GlanceWidgetConfigureActivity::class.java)
        ).setup()
        val invalidActivity = invalidController.get()
        assertTrue(invalidActivity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, Shadows.shadowOf(invalidActivity).resultCode)

        // 2. Valid EXTRA_APPWIDGET_ID defaults to RESULT_CANCELED until Save is clicked
        repository.updatePermissionState(explicitGrant = true, refreshCalendars = false)
        GlanceWidgetConfigureActivity.repositoryFactoryForTesting = { repository }

        val validIntent = Intent(context, GlanceWidgetConfigureActivity::class.java).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 777)
        }
        val controller = Robolectric.buildActivity(
            GlanceWidgetConfigureActivity::class.java,
            validIntent
        ).setup()
        val activity = controller.get()
        assertFalse(activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, Shadows.shadowOf(activity).resultCode)

        // Save button is enabled because permission is granted and default is "All calendars"
        composeTestRule.onNodeWithTag("configure_save_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.isFinishing
        }

        val shadow = Shadows.shadowOf(activity)
        assertEquals(Activity.RESULT_OK, shadow.resultCode)
        assertEquals(
            777,
            shadow.resultIntent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
        )
        assertNotNull(prefsManager.getGlanceCalendarFilter(777))
        assertTrue(prefsManager.getGlanceCalendarFilter(777)!!.isAllCalendarsSelected)
    }
}
