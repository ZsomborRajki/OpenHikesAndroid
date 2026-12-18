package app.openhikes.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import app.openhikes.core.data.TrailWidgetPins
import app.openhikes.core.model.HikeId
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * Production [TrailWidgetPins] keeping each widget’s pin in its Jetpack Glance state, for the
 * Trail and the Trail Stats widgets alike.
 *
 * Glance reports trouble in several ways: a widget ID the launcher no longer knows, a Glance
 * DataStore that can’t be written, or a redraw that can’t be scheduled. Each one becomes a failed
 * [Result] here, so setup never mistakes it for a saved pin.
 */
@Singleton
internal class GlanceTrailWidgetPins @Inject constructor(@ApplicationContext private val context: Context) :
    TrailWidgetPins {
    override suspend fun loadPinnedHikeId(appWidgetId: Int): Result<HikeId?> = catchingGlanceFailures {
        val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceIdOf(appWidgetId))
        prefs[TrailGlanceWidget.PINNED_HIKE_ID_KEY]?.takeIf(String::isNotBlank)?.let(::HikeId)
    }

    override suspend fun savePinnedHikeId(appWidgetId: Int, hikeId: HikeId?): Result<Unit> = catchingGlanceFailures {
        updateAppWidgetState(context, glanceIdOf(appWidgetId)) { prefs ->
            if (hikeId != null) {
                prefs[TrailGlanceWidget.PINNED_HIKE_ID_KEY] = hikeId.value
            } else {
                prefs.remove(TrailGlanceWidget.PINNED_HIKE_ID_KEY)
            }
        }
    }

    override suspend fun redraw(appWidgetId: Int): Result<Unit> = catchingGlanceFailures {
        widgetFor(appWidgetId).update(context, glanceIdOf(appWidgetId))
    }

    /**
     * The widget placed as [appWidgetId]: the setup screen pins both kinds, and each must be
     * redrawn by its own widget, or one would be drawn with the other's layout.
     */
    internal fun widgetFor(appWidgetId: Int): GlanceAppWidget {
        val provider = AppWidgetManager.getInstance(context).getAppWidgetInfo(appWidgetId)?.provider
        return if (provider?.className == TrailStatsWidgetReceiver::class.java.name) {
            TrailStatsGlanceWidget()
        } else {
            TrailGlanceWidget()
        }
    }

    private fun glanceIdOf(appWidgetId: Int): GlanceId = GlanceAppWidgetManager(context).getGlanceIdBy(appWidgetId)

    private inline fun <T> catchingGlanceFailures(block: () -> T): Result<T> = runCatching(block).onFailure { error ->
        if (error is CancellationException) throw error
    }
}
