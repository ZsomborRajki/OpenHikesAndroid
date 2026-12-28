package app.openhikes.widget

import android.appwidget.AppWidgetManager
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.TrailWidgetPins
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedTrailSnapshot
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Applies a trail widget setup choice in order: the pinned hike’s snapshot, then the widget’s pin,
 * then a redraw.
 *
 * The snapshot goes first so a widget is never pinned to a hike it has nothing to draw for (it would
 * show Trail Unavailable). When any step fails, the widget keeps the pin it had, so setup can say so
 * and let the hiker try again instead of finishing on stale state.
 */
class TrailWidgetConfigurator @Inject constructor(
    private val hikeRepository: HikeRepository,
    private val snapshotStore: WidgetSnapshotStore,
    private val pins: TrailWidgetPins,
    private val clock: OpenHikesClock,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) {
    /**
     * The hike widget [appWidgetId] is pinned to, or `null` when it follows the selected trail or its
     * state can’t be read.
     */
    suspend fun pinnedHikeId(appWidgetId: Int): HikeId? = withContext(defaultDispatcher) {
        if (appWidgetId ==
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) {
            null
        } else {
            pins.loadPinnedHikeId(appWidgetId).getOrNull()
        }
    }

    /**
     * Pins widget [appWidgetId] to [hikeId], or makes it follow the selected trail when [hikeId] is
     * `null`.
     *
     * @return `true` once the widget holds the choice; `false` when it still holds its previous one.
     */
    suspend fun apply(appWidgetId: Int, hikeId: HikeId?): Boolean = withContext(defaultDispatcher) {
        when {
            hikeId != null && !savePinnedSnapshot(hikeId) -> false
            appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID -> true
            else -> {
                val previous = pins.loadPinnedHikeId(appWidgetId)
                when {
                    previous.isFailure -> false
                    pins.savePinnedHikeId(appWidgetId, hikeId).isFailure -> false
                    pins.redraw(appWidgetId).isSuccess -> true
                    // The widget on screen still draws the previous pin, so its state goes back to
                    // match it. When that fails too, the new pin is what is stored and what the widget
                    // draws at its next update, so setup reports the choice as made rather than
                    // claiming the widget kept its old one.
                    else -> pins.savePinnedHikeId(appWidgetId, previous.getOrNull()).isFailure
                }
            }
        }
    }

    private suspend fun savePinnedSnapshot(hikeId: HikeId): Boolean {
        val hike = hikeRepository.observeHike(hikeId).first() ?: return false
        val snapshot = SharedTrailSnapshot.fromHike(hike = hike, updatedAtEpochMillis = clock.nowEpochMillis())
        // Every widget pinned to this hike shares the file, even if saving this widget’s pin fails.
        return snapshotStore.updatePinnedTrail(hikeId) { current ->
            if (current == null) snapshot else snapshot.retainingProgressOf(current)
        }
    }
}
