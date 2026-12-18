package app.openhikes.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import app.openhikes.core.model.HikeId
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

/**
 * The hikes pinned by Trail and Trail Stats widgets still placed on a home screen.
 *
 * Pinned snapshot files are not a substitute: they stay behind when a widget is reconfigured to
 * another hike or removed, and observing their hikes would keep reloading routes no widget shows.
 */
fun interface InstalledTrailWidgetPins {
    suspend fun pinnedHikeIds(): Set<HikeId>
}

/**
 * Reads each placed Trail and Trail Stats widget's pin from its Glance state.
 */
internal class GlanceInstalledTrailWidgetPins @Inject constructor(@ApplicationContext private val context: Context) :
    InstalledTrailWidgetPins {
    override suspend fun pinnedHikeIds(): Set<HikeId> = try {
        val manager = GlanceAppWidgetManager(context)
        (manager.getGlanceIds(TrailGlanceWidget::class.java) + manager.getGlanceIds(TrailStatsGlanceWidget::class.java))
            .mapNotNullTo(HashSet()) { glanceId ->
                getAppWidgetState(
                    context,
                    PreferencesGlanceStateDefinition,
                    glanceId
                )[TrailGlanceWidget.PINNED_HIKE_ID_KEY]
                    ?.takeIf(String::isNotBlank)
                    ?.let(::HikeId)
            }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // An unreadable widget state means no pin can be confirmed; observe nothing until the next change.
        emptySet()
    }
}
