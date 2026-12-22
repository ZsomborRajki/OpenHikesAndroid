package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import org.maplibre.compose.map.LocalMapState
import org.maplibre.compose.sources.CustomVectorTileSource

/**
 * Has the composed [source]'s visible tiles that were drawn without their extras loaded again when
 * [tracker] says their turn has come, while the hiker can see the map. A picture of the map has no
 * [retries] and is drawn once.
 */
@Composable
internal fun ExtrasTileRetryEffect(
    source: CustomVectorTileSource,
    tracker: ExtrasTileRetryTracker,
    retries: LiveMapTileRetries?,
    maxZoom: Int
) {
    val mapState = LocalMapState.current
    LaunchedEffect(mapState, source, tracker, retries, maxZoom) {
        val activeMap = mapState ?: return@LaunchedEffect
        retries?.whileInSight {
            tracker.collectInvalidations(
                isTileVisible = { tile ->
                    val viewport = activeMap.viewport
                    viewport == null ||
                        isComposedTileVisible(
                            tile = tile,
                            cameraZoom = viewport.cameraPosition.zoom,
                            visibleBounds = viewport.visibleBounds,
                            maxZoom = maxZoom
                        )
                },
                onInvalidate = { tile -> activeMap.style.sources[source]?.invalidateTile(tile) }
            )
        }
    }
}
