package com.example.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.color.ColorProvider as DayNightColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.example.R
import com.example.util.CalendarDateFormatter

enum class GlanceSyncStatusStyle {
    /** Compact inline status row suited for widget headers beneath the date title. */
    INLINE,

    /** Rounded Material 3 pill badge suited for standalone or footer placement. */
    PILL
}

/**
 * Reusable Jetpack Glance UI component displaying the timestamp of the last successful
 * synchronization with Android's native [android.provider.CalendarContract] provider.
 *
 * Renders a live status dot alongside a locale-aware, 12h/24h-respecting timestamp label
 * ("Not synced", "Syncing…", "Synced just now", or formatted sync time/date), with full
 * Day/Night color support and screen-reader semantics.
 */
@Composable
fun GlanceLastSyncStatus(
    lastSyncMillis: Long,
    accentColor: ColorProvider,
    textColor: ColorProvider,
    modifier: GlanceModifier = GlanceModifier,
    isSyncing: Boolean = false,
    isCompact: Boolean = false,
    fontSizeSp: Float = 10f,
    containerColor: ColorProvider? = null,
    style: GlanceSyncStatusStyle = GlanceSyncStatusStyle.INLINE,
    nowMillis: Long = System.currentTimeMillis(),
    onClick: Action? = null
) {
    val context = LocalContext.current
    val statusText = formatGlanceLastSyncLabel(
        context = context,
        lastSyncMillis = lastSyncMillis,
        isSyncing = isSyncing,
        isCompact = isCompact,
        nowMillis = nowMillis
    )
    val accessibilityDescription = formatGlanceLastSyncContentDescription(
        context = context,
        lastSyncMillis = lastSyncMillis,
        isSyncing = isSyncing,
        nowMillis = nowMillis
    )
    val syncDotProvider = when {
        isSyncing -> accentColor
        lastSyncMillis > 0L -> DayNightColorProvider(
            day = Color(0xFF137333),
            night = Color(0xFF81C995)
        )
        else -> textColor
    }

    val styledModifier = modifier
        .let { base ->
            if (style == GlanceSyncStatusStyle.PILL && containerColor != null) {
                base
                    .background(containerColor)
                    .cornerRadius(12.dp)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            } else {
                base
            }
        }
        .let { base ->
            if (onClick != null) base.clickable(onClick) else base
        }
        .semantics {
            testTag = "glance_sync_status"
            contentDescription = accessibilityDescription
        }

    Row(
        modifier = styledModifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = GlanceModifier
                .size(if (style == GlanceSyncStatusStyle.PILL) 7.dp else 6.dp)
                .cornerRadius(if (style == GlanceSyncStatusStyle.PILL) 3.5.dp else 3.dp)
                .background(syncDotProvider)
                .semantics { testTag = "glance_sync_dot" }
        ) {}

        Spacer(modifier = GlanceModifier.width(if (style == GlanceSyncStatusStyle.PILL) 6.dp else 4.dp))

        Text(
            text = statusText,
            style = TextStyle(
                color = textColor,
                fontSize = fontSizeSp.coerceIn(9f, 13f).sp,
                fontWeight = if (style == GlanceSyncStatusStyle.PILL) FontWeight.Medium else FontWeight.Normal
            ),
            maxLines = 1,
            modifier = GlanceModifier.semantics { testTag = "glance_sync_time_text" }
        )
    }
}

internal fun formatGlanceLastSyncLabel(
    context: Context,
    lastSyncMillis: Long,
    isSyncing: Boolean,
    isCompact: Boolean,
    nowMillis: Long = System.currentTimeMillis()
): String {
    if (isSyncing) {
        return context.getString(R.string.widget_sync_in_progress)
    }
    return CalendarDateFormatter.formatLastSyncIndicator(
        context = context,
        lastSyncMillis = lastSyncMillis,
        nowMillis = nowMillis,
        compact = isCompact
    )
}

internal fun formatGlanceLastSyncContentDescription(
    context: Context,
    lastSyncMillis: Long,
    isSyncing: Boolean,
    nowMillis: Long = System.currentTimeMillis()
): String {
    if (isSyncing) {
        return context.getString(R.string.widget_sync_in_progress)
    }
    if (lastSyncMillis <= 0L) {
        return context.getString(R.string.widget_sync_tooltip_never)
    }
    val fullIndicator = CalendarDateFormatter.formatLastSyncIndicator(
        context = context,
        lastSyncMillis = lastSyncMillis,
        nowMillis = nowMillis,
        compact = false
    )
    return context.getString(R.string.widget_sync_tooltip_at, fullIndicator)
}
