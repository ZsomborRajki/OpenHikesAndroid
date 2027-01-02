package app.openhikes.feature.trailmaker

import app.openhikes.core.common.HikeTitle
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailStopRecent
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.InteractionHaptics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The search a stop is chosen in: what is typed and found, the recent stops, and *My Location*. It
 * touches the drawing only when a stop is picked, and then hands over to [onPicked], called once the
 * search is closed.
 */
@Suppress("LongParameterList")
internal class TrailStopSearchController(
    private val scope: CoroutineScope,
    private val engine: TrailDraftEngine,
    private val searchSource: StopPlaceSearchSource,
    private val draftRepository: TrailDraftRepository,
    private val locationFeed: LocationFeed,
    private val cameraTracker: MapCameraTracker,
    private val haptics: InteractionHaptics,
    private val canMutateDraft: () -> Boolean,
    private val onPicked: (TrailStopSearchTarget, GeoCoordinate) -> Unit
) {
    private val stateFlow = MutableStateFlow<TrailStopSearchUiState?>(null)

    /** The search while it is open, else `null`. */
    val state: StateFlow<TrailStopSearchUiState?> = stateFlow.asStateFlow()

    private var recentStops: List<TrailStopRecent> = emptyList()
    private var searchJob: Job? = null
    private var myLocationCoordinate: GeoCoordinate? = null
    private var myLocationJob: Job? = null

    fun observeRecents() {
        scope.launch {
            draftRepository.recentStops.collect { list ->
                recentStops = list
                stateFlow.value = stateFlow.value?.copy(recents = list)
            }
        }
    }

    fun open(target: TrailStopSearchTarget) {
        cancelMyLocationLookup()
        locationFeed.refreshPermissionStatus()
        val prefill = when (target) {
            is TrailStopSearchTarget.Existing ->
                engine.waypoints
                    .firstOrNull { it.id == target.waypointId }
                    ?.name
                    .orEmpty()
            is TrailStopSearchTarget.Open, TrailStopSearchTarget.NewStop -> ""
        }
        val permission = locationFeed.permissionStatus.value
        val denied = permission == LocationPermissionStatus.DENIED
        val cached = if (denied) null else locationFeed.lastKnownCoordinate()
        myLocationCoordinate = cached
        stateFlow.value = TrailStopSearchUiState(
            target = target,
            query = prefill,
            prefill = prefill,
            recents = recentStops,
            myLocationAvailable = cached != null,
            myLocationDenied = denied
        )
        if (!denied) {
            startMyLocationLookup(needsOneShot = cached == null)
        }
    }

    private fun startMyLocationLookup(needsOneShot: Boolean) {
        myLocationJob = scope.launch {
            launch {
                // The search can stay open while the app is closed and an arrival is confirmed on this
                // feed: those fixes stay on the phone, and a picked place does not.
                locationFeed.fixes.filter { locationFeed.mayLeavePhone(it) }.collect { fix ->
                    val coord = runCatching { GeoCoordinate(fix.latitude, fix.longitude) }.getOrNull() ?: return@collect
                    publishResolvedMyLocation(coord)
                }
            }
            if (needsOneShot) {
                lookUpMyLocation()
                // Leaving the app ends a lookup, so a search still without a position looks again once
                // its screen, which listens only while it shows, is back.
                stateFlow.subscriptionCount
                    .map { it > 0 }
                    .distinctUntilChanged()
                    .dropWhile { isShown -> isShown }
                    .filter { isShown -> isShown }
                    .collect { if (myLocationCoordinate == null) lookUpMyLocation() }
            }
        }
    }

    private suspend fun lookUpMyLocation() {
        val fresh = locationFeed.requestCurrentCoordinate()
        if (fresh != null) {
            publishResolvedMyLocation(fresh)
        } else if (locationFeed.permissionStatus.value == LocationPermissionStatus.DENIED) {
            val active = stateFlow.value ?: return
            stateFlow.value = active.copy(myLocationAvailable = false, myLocationDenied = true)
        }
    }

    private fun publishResolvedMyLocation(coordinate: GeoCoordinate) {
        myLocationCoordinate = coordinate
        val active = stateFlow.value ?: return
        if (!active.myLocationAvailable || active.myLocationDenied) {
            stateFlow.value = active.copy(myLocationAvailable = true, myLocationDenied = false)
        }
    }

    private fun cancelMyLocationLookup() {
        myLocationJob?.cancel()
        myLocationJob = null
    }

    fun close() {
        cancel()
        stateFlow.value = null
    }

    /** Ends the search and the look for the hiker's position still out, for a screen that is going away. */
    fun cancel() {
        searchJob?.cancel()
        searchJob = null
        cancelMyLocationLookup()
    }

    fun updateQuery(query: String) {
        val current = stateFlow.value.takeIf { canMutateDraft() } ?: return
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty() || query == current.prefill) {
            stateFlow.value = current.copy(
                query = query,
                results = emptyList(),
                isSearching = false,
                failure = null
            )
            return
        }
        stateFlow.value = current.copy(query = query, isSearching = true, failure = null)
        searchJob = scope.launch {
            delay(SEARCH_DEBOUNCE_MILLIS)
            // Read once, as the search goes out: the area moves with every camera frame, so nothing collects it.
            val showing = cameraTracker.currentCommunityRegionOrNull()
            val answer = searchSource.search(trimmed, showing)
            val active = stateFlow.value
            if (active != null && active.query == query) {
                stateFlow.value = when (answer) {
                    is TrailStopSearchAnswer.Found ->
                        active.copy(results = answer.results, isSearching = false, failure = null)
                    is TrailStopSearchAnswer.Failed ->
                        active.copy(results = emptyList(), isSearching = false, failure = answer.reason)
                }
            }
        }
    }

    fun pickMyLocation() {
        if (!canMutateDraft()) return
        val here = myLocationCoordinate ?: locationFeed.lastKnownCoordinate() ?: return
        pick(coordinate = here, name = "", subtitle = "", recordRecent = false)
    }

    fun pick(coordinate: GeoCoordinate, name: String, subtitle: String, recordRecent: Boolean = true) {
        if (!canMutateDraft()) return
        val target = stateFlow.value?.target ?: return
        val boundedName = HikeTitle.bounded(name).orEmpty()
        val previous = engine.waypoints
        when (target) {
            is TrailStopSearchTarget.Open -> engine.fill(target.role, coordinate, boundedName)
            is TrailStopSearchTarget.Existing -> engine.place(target.waypointId, coordinate, boundedName)
            TrailStopSearchTarget.NewStop -> {
                if (!engine.fillOpenField(coordinate, boundedName)) {
                    engine.append(coordinate, boundedName)
                }
            }
        }
        if (engine.waypoints != previous) haptics.signal(InteractionHaptic.TARGET_HIT)
        if (recordRecent && boundedName.isNotEmpty()) {
            scope.launch {
                draftRepository.recordRecentStop(
                    TrailStopRecent(
                        name = boundedName,
                        subtitle = subtitle,
                        latitude = coordinate.latitude,
                        longitude = coordinate.longitude
                    )
                )
            }
        }
        close()
        onPicked(target, coordinate)
    }

    fun removeRecent(id: String) {
        if (!canMutateDraft()) return
        scope.launch {
            draftRepository.removeRecentStop(id)
        }
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MILLIS = 250L
    }
}
