package app.openhikes.core.data

import app.openhikes.core.model.HikeId

/**
 * Seam over each placed trail widget’s own state: the hike it is pinned to, and drawing it again.
 *
 * Unlike [WidgetUpdateDispatcher], every call reports failure, so widget setup can keep the previous
 * pin and let the hiker try again instead of finishing on stale state.
 */
interface TrailWidgetPins {
    /** The hike widget [appWidgetId] is pinned to, or `null` while it follows the selected trail. */
    suspend fun loadPinnedHikeId(appWidgetId: Int): Result<HikeId?>

    /** Pins widget [appWidgetId] to [hikeId], or makes it follow the selected trail when `null`. */
    suspend fun savePinnedHikeId(appWidgetId: Int, hikeId: HikeId?): Result<Unit>

    /** Draws widget [appWidgetId] again from its saved pin and snapshots. */
    suspend fun redraw(appWidgetId: Int): Result<Unit>
}
