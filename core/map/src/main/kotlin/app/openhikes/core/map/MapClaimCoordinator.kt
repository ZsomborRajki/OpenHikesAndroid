package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Consumed tap event forwarded from [TrailMapHost] to the deepest map-owning route (such as Offline Maps).
 */
data class MapTapEvent(val id: Long, val coordinate: GeoCoordinate)

/**
 * Overlay, selection, outline, and camera claim owned by a route entry on the Navigation 3 back stack.
 * [placeMarker] pins a looked-up place for as long as the route owns the map. [previewRoute] draws
 * a line that is not in the hiker's library, such as a hike opened from a shared link, as the
 * selected route for as long as the route owns the map.
 */
data class MapClaim(
    val routeKey: Any,
    val depth: Int,
    val overlayOverride: MapOverlayState? = null,
    val cameraCommand: MapCameraCommand? = null,
    val selectedHikeId: HikeId? = null,
    val hiddenRouteHikeId: HikeId? = null,
    val countryOutlines: List<MapCountryOutline>? = null,
    val placeMarker: MapPlaceMarker? = null,
    val previewRoute: MapRouteOverlay? = null,
    val offersTrailFollow: Boolean = false
)

/**
 * Arbitrates map camera, route selection, country outlines, tap delivery, and overlay ownership
 * so the deepest active back-stack entry always owns the map, independent of composition timing.
 */
@Singleton
class MapClaimCoordinator @Inject constructor() {
    private val lock = Any()
    private val commandIdGenerator = AtomicLong(0L)
    private val tapIdGenerator = AtomicLong(0L)
    private val claimsByRoute = LinkedHashMap<Any, MapClaim>()
    private val lastKnownDepthByKey = HashMap<Any, Int>()
    private val foregroundTrailKeyState = MutableStateFlow<Any?>(null)
    private val activeClaimState = MutableStateFlow<MapClaim?>(null)
    private val pendingCameraCommandState = MutableStateFlow<MapCameraCommand?>(null)
    private val pendingMapTapState = MutableStateFlow<MapTapEvent?>(null)
    private var cameraHeldFor: Any? = null

    /** The deepest hike detail keeps supplying the follow marker under a photo, editor or recording. */
    val foregroundTrailKey: StateFlow<Any?> = foregroundTrailKeyState.asStateFlow()
    val activeClaim: StateFlow<MapClaim?> = activeClaimState.asStateFlow()
    val pendingCameraCommand: StateFlow<MapCameraCommand?> = pendingCameraCommandState.asStateFlow()
    val pendingMapTap: StateFlow<MapTapEvent?> = pendingMapTapState.asStateFlow()

    fun nextCommandId(): Long = commandIdGenerator.incrementAndGet()

    fun dispatchMapTap(coordinate: GeoCoordinate) {
        synchronized(lock) {
            pendingMapTapState.value = MapTapEvent(
                id = tapIdGenerator.incrementAndGet(),
                coordinate = coordinate
            )
        }
    }

    fun consumeMapTap(tapId: Long) {
        synchronized(lock) {
            if (pendingMapTapState.value?.id == tapId) {
                pendingMapTapState.value = null
            }
        }
    }

    fun registerClaim(claim: MapClaim) {
        synchronized(lock) {
            val resolvedDepth = lastKnownDepthByKey[claim.routeKey] ?: claim.depth
            claimsByRoute[claim.routeKey] = claim.copy(depth = resolvedDepth)
            recomputeLocked()
        }
    }

    fun releaseClaim(routeKey: Any) {
        synchronized(lock) {
            if (claimsByRoute.remove(routeKey) != null) {
                recomputeLocked()
            }
        }
    }

    /**
     * The claim of the screen [routeKey] was opened over: the deepest claim shallower than its own,
     * or `null` when [routeKey] holds no claim or nothing beneath it does.
     *
     * A screen drawn over the whole window, such as a full-screen photo, closes onto this one, so
     * it is where whatever it asks the map to show has to stay open.
     */
    fun claimBeneath(routeKey: Any): MapClaim? = synchronized(lock) {
        val depth = claimsByRoute[routeKey]?.depth ?: return null
        claimsByRoute.values
            .filter { it.routeKey != routeKey && it.depth < depth }
            .maxByOrNull { it.depth }
    }

    /**
     * [routeKey], a screen over the whole window such as a full-screen photo, has framed the map for
     * the screen beneath it on the back stack, which it closes onto. That screen keeps the framing
     * even when it is only created as the other one closes, as it is after process death with the
     * photo on top: the framing it opens with ([requestOpeningCameraCommand]) is dropped once.
     */
    fun handCameraBeneath(routeKey: Any) {
        synchronized(lock) {
            val depth = lastKnownDepthByKey[routeKey] ?: return
            cameraHeldFor = lastKnownDepthByKey.entries.firstOrNull { it.value == depth - 1 }?.key
        }
    }

    /**
     * The framing a screen opens with, such as fitting the whole hike, which [requestCameraCommand]
     * enqueues unless a screen closing onto this one has just framed the map for it
     * ([handCameraBeneath]).
     */
    fun requestOpeningCameraCommand(routeKey: Any, command: MapCameraCommand) {
        synchronized(lock) {
            if (cameraHeldFor == routeKey) {
                cameraHeldFor = null
                return
            }
            requestCameraCommandLocked(routeKey, command)
        }
    }

    /**
     * Enqueues a one-shot [command] only when [routeKey] is the current deepest map owner
     * (or equals [ROOT_CAMERA_KEY]).
     */
    fun requestCameraCommand(routeKey: Any, command: MapCameraCommand) {
        synchronized(lock) { requestCameraCommandLocked(routeKey, command) }
    }

    private fun requestCameraCommandLocked(routeKey: Any, command: MapCameraCommand) {
        val active = activeClaimState.value
        val isOwner = routeKey == ROOT_CAMERA_KEY || active?.routeKey == routeKey
        if (isOwner) {
            pendingCameraCommandState.value = command
        }
    }

    fun consumeCameraCommand(commandId: Long) {
        synchronized(lock) {
            if (pendingCameraCommandState.value?.id == commandId) {
                pendingCameraCommandState.value = null
            }
        }
    }

    /**
     * Synchronizes claim depths and membership against [activeKeysInOrder] (bottom to top),
     * atomically removing claims whose routes left the back stack.
     */
    fun syncBackStack(activeKeysInOrder: List<Any>) {
        synchronized(lock) {
            lastKnownDepthByKey.clear()
            activeKeysInOrder.forEachIndexed { index, key ->
                lastKnownDepthByKey[key] = index
            }
            if (cameraHeldFor !in lastKnownDepthByKey) cameraHeldFor = null
            val iterator = claimsByRoute.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val newDepth = lastKnownDepthByKey[entry.key]
                if (newDepth == null) {
                    iterator.remove()
                } else if (entry.value.depth != newDepth) {
                    entry.setValue(entry.value.copy(depth = newDepth))
                }
            }
            recomputeLocked()
        }
    }

    private fun recomputeLocked() {
        var winner: MapClaim? = null
        var trail: MapClaim? = null
        for (claim in claimsByRoute.values) {
            if (claim.offersTrailFollow && (trail == null || claim.depth >= trail.depth)) {
                trail = claim
            }
            val current = winner
            if (current == null || claim.depth >= current.depth) {
                winner = claim
            }
        }
        foregroundTrailKeyState.value = trail?.routeKey
        activeClaimState.value = winner
    }

    companion object {
        const val ROOT_CAMERA_KEY = "openhikes-root-camera"
    }
}
