package com.example.widget

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.VisibleForTesting
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.example.CalendarApp
import com.example.R
import com.example.data.db.AppDatabase
import com.example.data.pref.GlanceCalendarFilter
import com.example.data.pref.WidgetPreferencesManager
import com.example.data.repository.CalendarAccountInfo
import com.example.data.repository.CalendarRepository
import com.example.ui.theme.AgendaWidgetTheme
import com.example.util.AppLogger
import com.example.util.CalendarColorMapper
import com.example.util.RuntimeEnvironment
import com.example.worker.CalendarSyncScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated Android AppWidget configuration [ComponentActivity] for [CalendarGlanceWidget].
 * Lets users pick specific Google Calendars (or show all calendars) per Glance widget instance.
 */
class GlanceWidgetConfigureActivity : ComponentActivity() {

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Follow Android AppWidget contract: default to CANCELED until the user explicitly saves.
        setResult(RESULT_CANCELED)

        appWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            AppLogger.w(
                AppLogger.TAG_WIDGET,
                "GlanceWidgetConfigureActivity started without a valid EXTRA_APPWIDGET_ID"
            )
            finish()
            return
        }

        val appContext = applicationContext
        val app = appContext as? CalendarApp
        val prefsManager = app?.preferencesManager ?: WidgetPreferencesManager.getInstance(appContext)
        val repository = repositoryFactoryForTesting?.invoke(appContext)
            ?: app?.repository
            ?: CalendarRepository(
                appContext,
                AppDatabase.getInstance(appContext).eventDao(),
                prefsManager
            )

        val initialFilter = prefsManager.resolveEffectiveGlanceCalendarFilter(appWidgetId)

        setContent {
            AgendaWidgetTheme {
                val context = LocalContext.current
                val lifecycleOwner = LocalLifecycleOwner.current

                var hasPermission by remember { mutableStateOf(repository.checkCalendarPermission()) }
                var calendars by remember {
                    mutableStateOf(
                        if (hasPermission) repository.availableCalendars.value else emptyList()
                    )
                }
                var isRefreshing by remember { mutableStateOf(false) }
                var isSaving by remember { mutableStateOf(false) }

                fun reloadCalendars() {
                    if (isRefreshing) return
                    val granted = repository.checkCalendarPermission()
                    hasPermission = granted
                    if (!granted) {
                        calendars = emptyList()
                        return
                    }
                    isRefreshing = true
                    lifecycleScope.launch {
                        try {
                            val loaded = withContext(Dispatchers.IO) {
                                repository.queryAvailableCalendars()
                            }
                            calendars = loaded
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLogger.w(AppLogger.TAG_WIDGET, "Failed refreshing calendars in Glance config", e)
                        } finally {
                            isRefreshing = false
                        }
                    }
                }

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    repository.updatePermissionState(explicitGrant = granted, refreshCalendars = false)
                    hasPermission = granted
                    if (granted) {
                        reloadCalendars()
                    } else {
                        calendars = emptyList()
                    }
                }

                LaunchedEffect(Unit) {
                    if (hasPermission) {
                        reloadCalendars()
                    }
                }

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME && !RuntimeEnvironment.isRunningInTestEnvironment) {
                            val nowGranted = repository.checkCalendarPermission()
                            if (nowGranted != hasPermission || (nowGranted && calendars.isEmpty())) {
                                reloadCalendars()
                            }
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                GlanceWidgetConfigureScreen(
                    availableCalendars = calendars,
                    hasCalendarPermission = hasPermission,
                    initialFilter = initialFilter,
                    isRefreshing = isRefreshing,
                    isSaving = isSaving,
                    onRequestPermission = {
                        permissionLauncher.launch(Manifest.permission.READ_CALENDAR)
                    },
                    onOpenAppSettings = { openAppSettings(context) },
                    onRefreshCalendars = { reloadCalendars() },
                    onSave = { selectedFilter ->
                        if (isSaving) return@GlanceWidgetConfigureScreen
                        isSaving = true
                        lifecycleScope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    prefsManager.setGlanceCalendarFilter(appWidgetId, selectedFilter)
                                    if (!RuntimeEnvironment.isRunningInTestEnvironment) {
                                        CalendarSyncScheduler.schedulePeriodicSync(appContext)
                                        if (prefsManager.getLastSuccessfulSyncMillis() == 0L &&
                                            repository.checkCalendarPermission()
                                        ) {
                                            repository.syncEvents(
                                                forceRefresh = false,
                                                notifyWidgets = false
                                            )
                                        }
                                    }

                                    val glanceManager = GlanceAppWidgetManager(appContext)
                                    val glanceId = try {
                                        glanceManager.getGlanceIdBy(appWidgetId)
                                    } catch (e: IllegalArgumentException) {
                                        AppLogger.d(
                                            AppLogger.TAG_WIDGET,
                                            "No GlanceId currently registered for appWidgetId=$appWidgetId"
                                        )
                                        null
                                    }
                                    if (glanceId != null) {
                                        updateAppWidgetState(
                                            context = appContext,
                                            definition = PreferencesGlanceStateDefinition,
                                            glanceId = glanceId
                                        ) { prefs ->
                                            prefs.toMutablePreferences().apply {
                                                this[CalendarGlanceWidget.KEY_HAS_CUSTOM_CALENDAR_FILTER] = true
                                                this[CalendarGlanceWidget.KEY_ALL_CALENDARS] =
                                                    selectedFilter.isAllCalendarsSelected
                                                this[CalendarGlanceWidget.KEY_SELECTED_CALENDAR_IDS] =
                                                    selectedFilter.selectedCalendarIds.map { it.toString() }.toSet()
                                                val nextRev = (this[CalendarGlanceWidget.KEY_SYNC_REVISION] ?: 0) + 1
                                                this[CalendarGlanceWidget.KEY_SYNC_REVISION] = nextRev
                                            }
                                        }
                                        CalendarGlanceWidget().update(appContext, glanceId)
                                    }
                                }

                                val resultValue = Intent().putExtra(
                                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                                    appWidgetId
                                )
                                setResult(RESULT_OK, resultValue)
                                finish()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                AppLogger.e(
                                    AppLogger.TAG_WIDGET,
                                    "Failed saving Glance configuration for appWidgetId=$appWidgetId",
                                    e
                                )
                                isSaving = false
                            }
                        }
                    },
                    onCancel = {
                        setResult(RESULT_CANCELED)
                        finish()
                    }
                )
            }
        }
    }

    companion object {
        @Volatile
        @VisibleForTesting
        internal var repositoryFactoryForTesting: ((Context) -> CalendarRepository)? = null
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun GlanceWidgetConfigureScreen(
    availableCalendars: List<CalendarAccountInfo>,
    hasCalendarPermission: Boolean,
    initialFilter: GlanceCalendarFilter,
    isRefreshing: Boolean,
    isSaving: Boolean,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRefreshCalendars: () -> Unit,
    onSave: (GlanceCalendarFilter) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isAllCalendars by remember(initialFilter) {
        mutableStateOf(initialFilter.isAllCalendarsSelected)
    }
    var selectedCalendarIds by remember(initialFilter) {
        mutableStateOf(initialFilter.selectedCalendarIds)
    }
    var searchQuery by remember { mutableStateOf("") }

    val allIds = remember(availableCalendars) {
        availableCalendars.map { it.id }.toSet()
    }
    val effectiveSelectedCount = if (isAllCalendars) {
        availableCalendars.size
    } else {
        selectedCalendarIds.count { it in allIds }
    }
    val hasValidSelection = isAllCalendars || selectedCalendarIds.isNotEmpty()
    val canSave = hasCalendarPermission && hasValidSelection && !isSaving

    val filteredCalendars = remember(availableCalendars, searchQuery) {
        val trimmed = searchQuery.trim()
        if (trimmed.isEmpty()) {
            availableCalendars
        } else {
            availableCalendars.filter { cal ->
                cal.displayName.contains(trimmed, ignoreCase = true) ||
                    cal.accountName.contains(trimmed, ignoreCase = true)
            }
        }
    }

    val googleCalendars = remember(filteredCalendars) {
        filteredCalendars.filter { it.accountType == GOOGLE_ACCOUNT_TYPE }
    }
    val groupedGoogleCalendars = remember(googleCalendars) {
        googleCalendars.groupBy { cal -> cal.accountName.ifBlank { cal.displayName } }
    }
    val otherCalendars = remember(filteredCalendars) {
        filteredCalendars.filter { it.accountType != GOOGLE_ACCOUNT_TYPE }
    }

    fun toggleCalendar(calId: Long) {
        if (isAllCalendars) {
            isAllCalendars = false
            selectedCalendarIds = allIds - calId
        } else {
            selectedCalendarIds = if (calId in selectedCalendarIds) {
                selectedCalendarIds - calId
            } else {
                selectedCalendarIds + calId
            }
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true }
            .testTag("glance_configure_screen"),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                modifier = Modifier.statusBarsPadding(),
                navigationIcon = {
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("configure_cancel_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.action_cancel)
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.glance_configure_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.glance_configure_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onRefreshCalendars,
                        enabled = hasCalendarPermission && !isRefreshing,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("configure_refresh_calendars_button")
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.glance_configure_refresh_desc),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                shadowElevation = 6.dp,
                color = MaterialTheme.colorScheme.surface
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = onCancel,
                            enabled = !isSaving,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("configure_bottom_cancel_button")
                        ) {
                            Text(
                                text = stringResource(R.string.action_cancel),
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Button(
                            onClick = {
                                onSave(
                                    GlanceCalendarFilter(
                                        isAllCalendarsSelected = isAllCalendars,
                                        selectedCalendarIds = selectedCalendarIds
                                    )
                                )
                            },
                            enabled = canSave,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1.4f)
                                .heightIn(min = 48.dp)
                                .testTag("configure_save_button")
                        ) {
                            if (isSaving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.glance_configure_saving),
                                    fontWeight = FontWeight.Bold
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.glance_configure_save_widget),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp)
                    .testTag("configure_calendar_list"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!hasCalendarPermission) {
                    item(key = "permission_card") {
                        ConfigurePermissionCard(
                            onRequestPermission = onRequestPermission,
                            onOpenAppSettings = onOpenAppSettings
                        )
                    }
                } else {
                    // Selection summary banner
                    item(key = "summary_banner") {
                        SelectionSummaryBanner(
                            isAllCalendars = isAllCalendars,
                            selectedCount = effectiveSelectedCount,
                            totalCount = availableCalendars.size
                        )
                    }

                    // All Calendars Toggle Card
                    item(key = "all_calendars_card") {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp)
                                    .clickable {
                                        val nextAll = !isAllCalendars
                                        isAllCalendars = nextAll
                                        if (!nextAll && selectedCalendarIds.isEmpty() && allIds.isNotEmpty()) {
                                            selectedCalendarIds = allIds
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Default.EventAvailable,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.glance_configure_all_calendars_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = stringResource(R.string.glance_configure_all_calendars_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = isAllCalendars,
                                    onCheckedChange = { checked ->
                                        isAllCalendars = checked
                                        if (!checked && selectedCalendarIds.isEmpty() && allIds.isNotEmpty()) {
                                            selectedCalendarIds = allIds
                                        }
                                    },
                                    modifier = Modifier.testTag("configure_all_calendars_switch")
                                )
                            }
                        }
                    }

                    // Inline warning when custom filter has 0 selected calendars
                    if (!isAllCalendars && selectedCalendarIds.isEmpty() && availableCalendars.isNotEmpty()) {
                        item(key = "no_selection_warning") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("configure_no_selection_warning")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.WarningAmber,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.glance_configure_warning_no_selection),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }
                    }

                    if (availableCalendars.isEmpty()) {
                        item(key = "empty_calendars") {
                            EmptyCalendarsStateCard(onRefresh = onRefreshCalendars)
                        }
                    } else {
                        // Quick Actions + Search Bar
                        item(key = "filter_controls") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (availableCalendars.size >= 4) {
                                    OutlinedTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        placeholder = {
                                            Text(stringResource(R.string.glance_configure_search_placeholder))
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Default.Search,
                                                contentDescription = null
                                            )
                                        },
                                        trailingIcon = {
                                            AnimatedVisibility(visible = searchQuery.isNotEmpty()) {
                                                IconButton(
                                                    onClick = { searchQuery = "" },
                                                    modifier = Modifier.size(48.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Clear,
                                                        contentDescription = stringResource(R.string.search_clear_desc)
                                                    )
                                                }
                                            }
                                        },
                                        singleLine = true,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("configure_calendar_search_input")
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(
                                        onClick = {
                                            isAllCalendars = false
                                            selectedCalendarIds = allIds
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("configure_select_all_button")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.glance_configure_select_all),
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(4.dp))
                                    TextButton(
                                        onClick = {
                                            isAllCalendars = false
                                            selectedCalendarIds = emptySet()
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("configure_clear_all_button")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.glance_configure_clear_all),
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }

                        if (filteredCalendars.isEmpty()) {
                            item(key = "no_search_matches") {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.glance_configure_no_search_matches,
                                            searchQuery.trim()
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                }
                            }
                        } else {
                            if (googleCalendars.isNotEmpty()) {
                                item(key = "google_section_header") {
                                    Text(
                                        text = stringResource(
                                            R.string.glance_configure_section_google,
                                            googleCalendars.size
                                        ),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .padding(top = 4.dp)
                                            .testTag("configure_google_section_header")
                                    )
                                }

                                groupedGoogleCalendars.forEach { (accountName, accountCalendars) ->
                                    item(key = "google_account_$accountName") {
                                        AccountCalendarsCard(
                                            accountName = accountName,
                                            calendars = accountCalendars,
                                            isAllCalendars = isAllCalendars,
                                            selectedCalendarIds = selectedCalendarIds,
                                            onToggleCalendar = ::toggleCalendar
                                        )
                                    }
                                }
                            }

                            if (otherCalendars.isNotEmpty()) {
                                item(key = "other_section_header") {
                                    Text(
                                        text = stringResource(
                                            R.string.glance_configure_section_other,
                                            otherCalendars.size
                                        ),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .padding(top = 6.dp)
                                            .testTag("configure_other_section_header")
                                    )
                                }

                                item(key = "other_calendars_card") {
                                    Surface(
                                        shape = RoundedCornerShape(18.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        border = BorderStroke(
                                            1.dp,
                                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.fillMaxWidth()) {
                                            otherCalendars.forEachIndexed { index, cal ->
                                                val isChecked = isAllCalendars || cal.id in selectedCalendarIds
                                                CalendarOptionRow(
                                                    calendar = cal,
                                                    isChecked = isChecked,
                                                    onToggle = { toggleCalendar(cal.id) }
                                                )
                                                if (index < otherCalendars.lastIndex) {
                                                    HorizontalDivider(
                                                        modifier = Modifier.padding(horizontal = 16.dp),
                                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectionSummaryBanner(
    isAllCalendars: Boolean,
    selectedCount: Int,
    totalCount: Int
) {
    val summaryText = when {
        isAllCalendars -> stringResource(R.string.glance_configure_summary_all)
        selectedCount == 0 -> stringResource(R.string.glance_configure_summary_none)
        else -> stringResource(R.string.glance_configure_summary_selected, selectedCount, totalCount)
    }
    val containerColor = if (!isAllCalendars && selectedCount == 0) {
        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
    } else {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
    }
    val contentColor = if (!isAllCalendars && selectedCount == 0) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("configure_summary_banner")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CalendarMonth,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = summaryText,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = contentColor
            )
        }
    }
}

@Composable
private fun AccountCalendarsCard(
    accountName: String,
    calendars: List<CalendarAccountInfo>,
    isAllCalendars: Boolean,
    selectedCalendarIds: Set<Long>,
    onToggleCalendar: (Long) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.AccountCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = accountName,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            calendars.forEachIndexed { index, cal ->
                val isChecked = isAllCalendars || cal.id in selectedCalendarIds
                CalendarOptionRow(
                    calendar = cal,
                    isChecked = isChecked,
                    onToggle = { onToggleCalendar(cal.id) }
                )
                if (index < calendars.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    )
                }
            }
        }
    }
}

@Composable
private fun CalendarOptionRow(
    calendar: CalendarAccountInfo,
    isChecked: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("configure_calendar_row_${calendar.id}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = isChecked,
            onCheckedChange = { onToggle() },
            modifier = Modifier.testTag("configure_calendar_checkbox_${calendar.id}")
        )
        Spacer(modifier = Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .size(12.dp)
                .clip(CircleShape)
                .background(CalendarColorMapper.parseColorHex(calendar.colorHex))
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = calendar.displayName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (calendar.accountName.isNotBlank() &&
                !calendar.accountName.equals(calendar.displayName, ignoreCase = true)
            ) {
                Text(
                    text = calendar.accountName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (calendar.isPrimary) {
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = stringResource(R.string.glance_configure_badge_primary),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        if (!calendar.isSyncEventsEnabled) {
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest
            ) {
                Text(
                    text = stringResource(R.string.glance_configure_badge_sync_off),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}

@Composable
private fun ConfigurePermissionCard(
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("configure_permission_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.LockOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.glance_configure_permission_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Text(
                text = stringResource(R.string.glance_configure_permission_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onRequestPermission,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("configure_grant_permission_button")
                ) {
                    Text(
                        text = stringResource(R.string.permission_card_action_grant),
                        fontWeight = FontWeight.SemiBold
                    )
                }
                OutlinedButton(
                    onClick = onOpenAppSettings,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("configure_open_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = stringResource(R.string.permission_card_action_settings),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyCalendarsStateCard(
    onRefresh: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("configure_empty_calendars_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CalendarMonth,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp)
            )
            Text(
                text = stringResource(R.string.glance_configure_empty_calendars_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.glance_configure_empty_calendars_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(
                onClick = onRefresh,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.glance_configure_refresh_desc))
            }
        }
    }
}

private fun openAppSettings(context: Context) {
    try {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        AppLogger.w(AppLogger.TAG_UI, "App details settings unavailable, falling back to Settings", e)
        try {
            val fallbackIntent = Intent(Settings.ACTION_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(fallbackIntent)
        } catch (fallbackErr: Exception) {
            AppLogger.e(AppLogger.TAG_UI, "Unable to open device Settings", fallbackErr)
        }
    }
}

private const val GOOGLE_ACCOUNT_TYPE = "com.google"
