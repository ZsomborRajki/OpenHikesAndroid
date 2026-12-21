package app.openhikes.core.map

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteShadeStretch
import app.openhikes.core.model.TrailDraftDroppedPin
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailStroke
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Selectable alternative path drawn beneath a Trail Maker leg.
 */
@Immutable
data class MapTrailDraftAlternative(
    val legIndex: Int,
    val alternativeIndex: Int,
    val coordinates: List<GeoCoordinate>,
    val midpoint: GeoCoordinate,
    val formattedTime: String,
    val spokenDescription: String
)

/**
 * One leg rendered by the Trail Maker overlay.
 */
@Immutable
data class MapTrailDraftLeg(
    val id: String,
    val ends: TrailLegEnds,
    val coordinates: List<GeoCoordinate>,
    val snap: TrailLegSnap,
    val alternatives: List<MapTrailDraftAlternative> = emptyList()
)

/**
 * One numbered/labeled waypoint pin rendered by the Trail Maker overlay.
 */
@Immutable
data class MapTrailDraftPin(
    val id: String,
    val index: Int,
    val coordinate: GeoCoordinate,
    val role: TrailStopRole,
    val label: String,
    val badgeText: String
)

/**
 * Total trip duration pill rendered along the longest leg when no leg is routing.
 */
@Immutable
data class MapTrailDraftTimeBubble(val coordinate: GeoCoordinate, val label: String, val spokenDescription: String)

/**
 * Live map rendering snapshot for an active Trail Maker session.
 */
@Immutable
data class MapTrailDraftOverlay(
    val legs: List<MapTrailDraftLeg> = emptyList(),
    val pins: List<MapTrailDraftPin> = emptyList(),
    val droppedPin: TrailDraftDroppedPin? = null,
    val previewCoordinates: List<GeoCoordinate> = emptyList(),
    val routeTimeBubble: MapTrailDraftTimeBubble? = null,
    val snapsToPaths: Boolean = true,
    val drawing: Boolean = false,
    val draggedPinIndex: Int? = null,
    val draggedCoordinate: GeoCoordinate? = null,
    val shadedStretches: List<RouteShadeStretch> = emptyList(),
    val returnsToStart: Boolean = false,
    /**
     * The Wikimedia Commons photos *Search This Area* found, one pin per spot. Drawn under the
     * found places and the stops, which give way to nothing: a photo is something to plan toward.
     */
    val photoPins: List<MapCommonsPhotoPinItem> = emptyList()
) {
    /**
     * The two ends of leg [legIndex] while a pin is held, or `null` when the held pin is neither.
     * A loop's last leg arrives back at the first pin, so holding the start bends that leg too.
     */
    fun bentLegEnds(legIndex: Int): List<GeoCoordinate>? {
        val held = draggedPinIndex
        val heldAt = draggedCoordinate
        val endIndex = if (returnsToStart && legIndex == pins.lastIndex) 0 else legIndex + 1
        if ((held != legIndex && held != endIndex) || heldAt == null) return null
        val start = if (held == legIndex) heldAt else pins.getOrNull(legIndex)?.coordinate
        val end = if (held == endIndex) heldAt else pins.getOrNull(endIndex)?.coordinate
        return if (start != null && end != null) listOf(start, end) else null
    }
}

/**
 * Callbacks bridging map long-presses, pin drags, pin taps, and alternative taps into Trail Maker.
 */
interface TrailDraftMapInteractionHandler {
    fun onStroke(stroke: TrailStroke) = Unit

    fun onDropPin(coordinate: GeoCoordinate, legEnds: TrailLegEnds?)

    fun onTapStopPin(waypointId: String)

    fun onTapDroppedPin()

    fun onChooseAlternative(legIndex: Int, alternativeIndex: Int)

    fun onBeginPinDrag(index: Int): Boolean

    fun onMovePinDrag(coordinate: GeoCoordinate)

    fun onEndPinDrag()

    fun onCancelPinDrag()

    /** A tap on one of [MapTrailDraftOverlay.photoPins], by its [MapCommonsPhotoPinItem.groupId]. */
    fun onTapPhotoPin(groupId: String) = Unit
}

/**
 * One-shot destination handoff used by *Plan a Trail Here* (for example from an area Wikimedia
 * Commons photograph) to open Trail Maker with the destination stop placed and start left open.
 */
data class PendingTrailPlanDestination(val coordinate: GeoCoordinate, val name: String = "")

/**
 * Isolated state holder for active Trail Maker map geometry and drags so drag-rate updates
 * only redraw map overlays without recomposing root shell chrome.
 */
@Singleton
class TrailDraftOverlayState @Inject constructor() {
    private val overlayFlow = MutableStateFlow<MapTrailDraftOverlay?>(null)
    private val pendingDestinationLock = Any()

    @Volatile
    private var pendingPlanDestination: PendingTrailPlanDestination? = null

    @Volatile
    var interactionHandler: TrailDraftMapInteractionHandler? = null
        private set

    val overlay: StateFlow<MapTrailDraftOverlay?> = overlayFlow.asStateFlow()

    fun requestPlanDestination(coordinate: GeoCoordinate, name: String = "") {
        synchronized(pendingDestinationLock) {
            pendingPlanDestination = PendingTrailPlanDestination(coordinate = coordinate, name = name)
        }
    }

    fun consumePendingPlanDestination(): PendingTrailPlanDestination? = synchronized(pendingDestinationLock) {
        pendingPlanDestination.also { pendingPlanDestination = null }
    }

    fun show(overlay: MapTrailDraftOverlay) {
        overlayFlow.value = overlay
    }

    fun bindHandler(handler: TrailDraftMapInteractionHandler) {
        interactionHandler = handler
    }

    fun clearOverlay() {
        overlayFlow.value = null
    }

    fun clear() {
        overlayFlow.value = null
        interactionHandler = null
    }
}
