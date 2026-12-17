package app.openhikes.core.map

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.maplibre.compose.map.MapEvent

/** What [awaitCleanRender] needs to know of a map event. */
internal enum class MapRenderSignal { SOURCE_FAILED, SETTLED, OTHER }

internal fun MapEvent.toRenderSignal(): MapRenderSignal = when (this) {
    is MapEvent.SourceDataFailed -> MapRenderSignal.SOURCE_FAILED
    is MapEvent.Idle -> MapRenderSignal.SETTLED
    else -> MapRenderSignal.OTHER
}

/** Waits until the map's [events] settle after a stretch in which no source failed to load. */
internal suspend fun Flow<MapEvent>.awaitCleanMapRender() = map { it.toRenderSignal() }.awaitCleanRender()

/**
 * Suspends until the map settles after a stretch in which no source failed to load. A raster
 * style with no signal also settles, with every tile failed; a settle that follows a failure
 * starts the watch over, so an empty map is never taken for a drawn one.
 */
internal suspend fun Flow<MapRenderSignal>.awaitCleanRender() {
    var failedSinceLastSettle = false
    first { signal ->
        when (signal) {
            MapRenderSignal.SOURCE_FAILED -> {
                failedSinceLastSettle = true
                false
            }
            MapRenderSignal.SETTLED -> {
                val clean = !failedSinceLastSettle
                failedSinceLastSettle = false
                clean
            }
            MapRenderSignal.OTHER -> false
        }
    }
}
