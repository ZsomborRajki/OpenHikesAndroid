package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.RouteGeometry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.compose.sources.GeometryTileProvider
import org.maplibre.compose.sources.VectorTileProvider

/**
 * Gives ground and water first turn during a fast pan. MapLibre cancels a request when its tile
 * leaves the view, so a detail tile that flies past can leave without being built or laid out.
 * Already drawn detail stays on the map. A tile still needed starts as soon as motion slows, or
 * after a short bound even on a continuous drag. Waiting holds no worker or network slot.
 *
 * One per live map. Only the camera collector on the main thread touches the samples. Tile
 * workers see only the decision, and no composable observes it.
 */
internal class MapDetailLoading(private val clock: OpenHikesClock) {
    private val movingFast = MutableStateFlow(false)
    private var previous: MapCameraState? = null
    private var sampledAt = 0L

    fun onCameraChanged(camera: MapCameraState) {
        val now = clock.monotonicMillis()
        val last = previous
        val elapsed = now - sampledAt
        if (last != null) {
            if (elapsed < SAMPLE_MILLIS) return
            val metersPerDp = MapScaleBarPolicy.metersPerDp(camera.center.latitude, camera.zoom)
            val distance = RouteGeometry.distanceMeters(last.center, camera.center)
            // A fling decelerates between swipes. Avoid releasing every waiting tile on the
            // first slower frame while the camera is still crossing the tile.
            val threshold = if (movingFast.value) SLOW_DP_PER_MS else FAST_DP_PER_MS
            movingFast.value = distance > elapsed * threshold * metersPerDp
        }
        sampledAt = now
        previous = camera
    }

    fun onCameraStopped() {
        previous = null
        movingFast.value = false
    }

    private suspend fun awaitTurn() {
        if (movingFast.value) withTimeoutOrNull(MAX_WAIT_MILLIS) { movingFast.first { !it } }
    }

    fun schedule(provider: VectorTileProvider) = VectorTileProvider { tile ->
        awaitTurn()
        provider.loadTile(tile)
    }

    fun schedule(provider: GeometryTileProvider) = GeometryTileProvider { tile ->
        awaitTurn()
        provider.loadTile(tile)
    }

    private companion object {
        const val SAMPLE_MILLIS = 16L
        const val FAST_DP_PER_MS = 1.0
        const val SLOW_DP_PER_MS = 0.25
        const val MAX_WAIT_MILLIS = 650L
    }
}

/** Keep the same source through a fling. Pictures use the provider directly. */
@Composable
internal fun rememberDetailTileProvider(
    provider: VectorTileProvider,
    details: MapDetailLoading?,
    retries: LiveMapTileRetries?
): VectorTileProvider = remember(provider, details, retries) {
    (details?.schedule(provider) ?: provider).askedAgainBy(retries)
}
