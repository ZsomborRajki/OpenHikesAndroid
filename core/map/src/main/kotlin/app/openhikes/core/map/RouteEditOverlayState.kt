package app.openhikes.core.map

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTrimHandle
import app.openhikes.core.model.RouteTrimSpan
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live map rendering snapshot for an active Edit Route visit: the line with its ends cut off, dashed
 * orange picked-stretch or pull rubber-band, and draggable handle positions.
 *
 * [line] is one instance until a step, an undo, or an answered check makes another line. A handle
 * moves at drag rate and only changes which of the line's points are [kept], or [picked] while a
 * stretch is chosen: no point is copied, and two snapshots are compared without reading one. A saved
 * trim whose two ends fall on one spot keeps nothing: [kept] is `null`, and its handles still show.
 */
@Immutable
data class MapRouteEditOverlay(
    val hikeId: HikeId,
    val tintHex: String,
    val borderHex: String = RouteBorder.NONE_HEX,
    val widthDp: Float,
    val linePattern: RouteLinePattern = RouteLinePattern.Default,
    val line: RouteProfile,
    val kept: RouteTrimSpan? = RouteTrimSpan.whole(line),
    val picked: RouteTrimSpan? = null,
    val focusedCheckSegments: List<List<GeoCoordinate>> = emptyList(),
    val pullCoverSegments: List<List<GeoCoordinate>> = emptyList(),
    val pullBandCoordinates: List<GeoCoordinate> = emptyList(),
    val startHandle: GeoCoordinate,
    val endHandle: GeoCoordinate,
    val isSelectingStretch: Boolean = false
)

/**
 * Callbacks bridging map handle drags, TalkBack handle adjustments, and long-press line pulls
 * back into the owning Edit Route session.
 */
interface RouteEditMapInteractionHandler {
    fun onDragHandle(handle: RouteTrimHandle, towards: GeoCoordinate)

    fun onAdjustHandle(handle: RouteTrimHandle, direction: Int)

    fun onBeginPull(coordinate: GeoCoordinate, reachMeters: Double): Boolean

    fun onMovePull(coordinate: GeoCoordinate)

    fun onEndPull(coordinate: GeoCoordinate, movedEnough: Boolean)

    fun onCancelPull()
}

/**
 * Isolated state holder for active route-editing map geometry and handle drags so drag-rate updates
 * only redraw map overlay layers and handles without recomposing root shell chrome.
 */
@Singleton
class RouteEditOverlayState @Inject constructor() {
    private val overlayFlow = MutableStateFlow<MapRouteEditOverlay?>(null)

    @Volatile
    var boundHikeId: HikeId? = null
        private set

    @Volatile
    var interactionHandler: RouteEditMapInteractionHandler? = null
        private set

    val overlay: StateFlow<MapRouteEditOverlay?> = overlayFlow.asStateFlow()

    fun show(overlay: MapRouteEditOverlay) {
        overlayFlow.value = overlay
    }

    fun bindHandler(hikeId: HikeId, handler: RouteEditMapInteractionHandler) {
        // A replacement may still be loading its line, even when it reopens the same hike.
        if (interactionHandler != null && interactionHandler !== handler) overlayFlow.value = null
        boundHikeId = hikeId
        interactionHandler = handler
    }

    fun clearIfHandler(handler: RouteEditMapInteractionHandler) {
        if (interactionHandler !== handler) return
        boundHikeId = null
        interactionHandler = null
        overlayFlow.value = null
    }
}
