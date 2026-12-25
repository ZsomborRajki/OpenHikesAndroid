package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.data.MapViewpointRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapLaunchCamera
import app.openhikes.core.model.MapLaunchOpening
import app.openhikes.core.model.MapViewpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Decides where the map opens and remembers where the hiker leaves it, following
 * [MapLaunchCamera]: on the hiker when their position is already known, else where the map was
 * last left, else the default spot.
 *
 * [initialCamera] stays `null` until that is known. It is known at once for a named start; otherwise
 * only after [knownHikerCoordinate], which may wait for the hiker's settings, and, without one, the
 * saved spot are read from disk, a few milliseconds the map waits for rather than opening on the
 * default spot and jumping.
 *
 * When the map could not open on the hiker, the first fix the shell finds at launch
 * ([onHikerLocated]) may still glide it there, once. Any camera command, a hand on the map, or
 * following the hiker spends that chance first. A fix that arrives before the saved spot is read
 * simply becomes where the map opens.
 *
 * UI tests pin their start: a test launch opens on its named start or the default spot, and an
 * isolated store neither restores nor saves a viewpoint.
 */
internal class MapLaunchCameraCoordinator(
    launchConfig: LaunchConfig,
    knownHikerCoordinate: suspend () -> GeoCoordinate?,
    private val mapViewpointRepository: MapViewpointRepository?,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val isFollowingHiker: () -> Boolean,
    private val scope: CoroutineScope
) {
    private val initialCameraState = MutableStateFlow<MapCameraState?>(null)
    private val remembersViewpoint = mapViewpointRepository != null && !launchConfig.useIsolatedDataStore
    private var opening: MapLaunchOpening? = null
    private var fixBeforeOpening: GeoCoordinate? = null
    private var hasHikerMovedMap = false
    private var hasFramedSomething = false
    private var hasSpentGlide = false

    /** Where the map opens, or `null` while the saved spot is still being read. */
    val initialCamera: StateFlow<MapCameraState?> = initialCameraState.asStateFlow()

    init {
        scope.launch {
            mapClaimCoordinator.pendingCameraCommand.filterNotNull().first()
            hasFramedSomething = true
        }
        // Undispatched, so a map that has nothing to wait for is open before its first frame.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val namedStart = launchConfig.mapStart
            val hiker = if (namedStart == null) knownHikerCoordinate() else null
            val savedSpotSource = mapViewpointRepository?.takeIf {
                remembersViewpoint && namedStart == null && hiker == null
            }
            val saved = savedSpotSource?.lastViewpoint()
            open(MapLaunchCamera.opening(namedStart, MapCameraState.DEFAULT_ZOOM, hiker ?: fixBeforeOpening, saved))
        }
    }

    /** The hiker panned, zoomed, or turned the map, which a late first fix must not undo. */
    fun onHikerMovedMap() {
        hasHikerMovedMap = true
    }

    /**
     * The shell's one-shot launch fix arrived: glides the map to [coordinate] if nothing has
     * claimed it yet, or opens the map there if it has not opened.
     */
    fun onHikerLocated(coordinate: GeoCoordinate) {
        val current = opening
        if (current == null) {
            fixBeforeOpening = coordinate
            return
        }
        if (hasSpentGlide) return
        hasSpentGlide = true
        val mayGlide = MapLaunchCamera.mayGlideToFirstFix(
            opening = current,
            hasHikerMovedMap = hasHikerMovedMap,
            hasFramedSomething = hasFramedSomething,
            isFollowingHiker = isFollowingHiker()
        )
        if (mayGlide) {
            mapClaimCoordinator.requestCameraCommand(
                routeKey = MapClaimCoordinator.ROOT_CAMERA_KEY,
                command = MapCameraCommand.MoveTo(
                    id = mapClaimCoordinator.nextCommandId(),
                    center = coordinate,
                    zoom = MapLaunchCamera.HIKER_ZOOM
                )
            )
        }
    }

    /**
     * Saves where the map rests, a moment after each camera change settles, so the next launch can
     * open there. [cameraStates] is the live camera; only settled positions reach the disk.
     */
    @OptIn(FlowPreview::class)
    fun rememberViewpoints(cameraStates: Flow<MapCameraState>) {
        val repository = mapViewpointRepository?.takeIf { remembersViewpoint } ?: return
        scope.launch {
            initialCamera.filterNotNull().first()
            // The opening itself counts: a map opened on the hiker and left untouched is where the
            // next launch should open when it cannot find the hiker.
            cameraStates
                .map { MapViewpoint(center = it.center, zoom = it.zoom) }
                .distinctUntilChanged()
                .debounce(VIEWPOINT_SAVE_DEBOUNCE_MILLIS)
                .collect { repository.saveViewpoint(it) }
        }
    }

    private fun open(opening: MapLaunchOpening) {
        this.opening = opening
        hasSpentGlide = opening.isOnHiker
        initialCameraState.value = opening.viewpoint
            ?.let { MapCameraState(center = it.center, zoom = it.zoom) }
            ?: MapCameraState()
    }

    private companion object {
        const val VIEWPOINT_SAVE_DEBOUNCE_MILLIS = 1_000L
    }
}
