package app.openhikes.core.map

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteShadeStretch
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The stretches the map colours [hikeId]'s line in by [coloring], measured along the line that [routeRevision] and
 * [elevationRevision] name. A line edited since has others, so they hold for that one alone.
 */
data class RouteShading(
    val hikeId: HikeId,
    val routeRevision: String,
    val elevationRevision: String,
    val coloring: RouteColoring,
    val stretches: List<RouteShadeStretch>
) {
    fun describes(hikeId: HikeId, routeRevision: String, elevationRevision: String): Boolean = this.hikeId == hikeId &&
        this.routeRevision == routeRevision &&
        this.elevationRevision == elevationRevision
}

/**
 * What the map colours the open hike's line in, for the hike's elevation chart to draw in the same
 * colours. The map measures it, once, and publishes it here; difficulty can take a download, so a
 * second measurement beside it would be slow as well as free to disagree.
 *
 * `null` while there is nothing to go by: no hike is open, *Color By* is off, or the line is still
 * being measured.
 */
@Singleton
class RouteShadingState @Inject constructor() {
    private val current = MutableStateFlow<RouteShading?>(null)

    val shading: StateFlow<RouteShading?> = current.asStateFlow()

    fun publish(shading: RouteShading?) {
        current.value = shading
    }
}
