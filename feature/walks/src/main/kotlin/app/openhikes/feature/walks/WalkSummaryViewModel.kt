package app.openhikes.feature.walks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.unavailability
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.MapWalkCoverageOverlay
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.OrderedHikePhotos
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.ui.navigation.WalkSummaryRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Scoped ViewModel for [WalkSummaryRoute]: what one finished walk came to, laid out as the hike's
 * own screen is — the trail's profile with the stretches the walk covered drawn on it, the walk's
 * own figures, and the hike's photos.
 *
 * The covered stretches are on the map for as long as the summary owns it, and leave with it. They
 * used to wait for *Show on Map*, so the map behind the summary said nothing about the walk until it
 * was asked; *Show on Map* now brings the map to the trail they are drawn over. The map's pin stands
 * under the graph's tracker, which starts at the furthest point the walk reached, and moves with a
 * touch on the graph.
 *
 * "Owns the map" is the [MapClaimCoordinator]'s answer, never the composition's: a screen pushed over
 * the summary that claims the map (the photo viewer, Offline Maps) takes the stretches and the pin
 * off, and the summary puts them back, the pin where the hiker left the tracker, when it owns the map
 * again. Each is taken off by the revision that put it there, so a pin or stretches another screen
 * placed since are left alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = WalkSummaryViewModel.Factory::class)
class WalkSummaryViewModel @AssistedInject constructor(
    @Assisted(ASSISTED_HIKE_ID) rawHikeId: String,
    @Assisted(ASSISTED_WALK_ID) val walkId: String,
    private val hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val walkOverlayState: WalkOverlayState,
    routeHighlightState: RouteHighlightState,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    libraryStorage: LibraryStorage = LibraryStorage.Durable
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(
            @Assisted(ASSISTED_HIKE_ID) rawHikeId: String,
            @Assisted(ASSISTED_WALK_ID) walkId: String
        ): WalkSummaryViewModel
    }

    val hikeId: HikeId = HikeId(rawHikeId)
    private val routeKey = WalkSummaryRoute(hikeId = hikeId, walkId = walkId)

    private val scrubDistanceState = MutableStateFlow(0.0)

    /**
     * The graph's tracker, apart from [uiState] so a scrub redraws the chart's leaves and nothing
     * above them.
     */
    val scrubDistanceMeters: StateFlow<Double> = scrubDistanceState.asStateFlow()

    /** The revision the stretches this summary has on the map were shown at — see [WalkOverlayState]. */
    private var shownStretchesAt: Long? = null

    /** The summary's own pin, taken off without touching one another screen has placed since. */
    private val pin = routeHighlightState.pin()

    /** The trail and walk the tracker was last stood for, so it is stood once per trail. */
    private var trackerStoodFor: Pair<String, String>? = null

    @Volatile
    private var latestTrail: WalkSummaryTrail? = null

    @Volatile
    private var latestTintHex: String = RouteTint.DEFAULT_HEX

    private val hikeFlow: SharedFlow<Hike?> = hikeRepository.observeHike(hikeId)
        .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)

    private val walkFlow: SharedFlow<HikeWalk?> = hikeRepository.observeWalk(walkId)
        .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)

    /** The trail as this screen reads it, prepared off the main thread once per line. */
    private val trailFlow: SharedFlow<WalkSummaryTrail?> = hikeFlow
        .map { it?.route }
        .distinctUntilChanged()
        .mapLatest { route -> route?.takeIf { it.isNotEmpty() }?.let(WalkSummaryTrail::prepare) }
        .flowOn(defaultDispatcher)
        .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)

    /**
     * The stretches the walk covered along the trail, as lines for the map, or `null` where there
     * are none to draw: a walk that covered nothing, or a trail that has changed since the walk.
     * Keyed on what the walk covered as well as the line, so a walk that catches up with an edited
     * line gets its stretches on the map as well as on the graph.
     */
    private val stretchesFlow: StateFlow<WalkSummaryStretches?> = combine(trailFlow, walkFlow) { trail, walk ->
        trail to walk?.takeIf { trail != null && trail.isWalkedBy(it) }?.coverage?.ranges.orEmpty()
    }
        .distinctUntilChanged()
        .mapLatest { (trail, ranges) -> trail?.coveredStretches(ranges) }
        .flowOn(defaultDispatcher)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val photosFlow: Flow<List<HikePhoto>> = hikeFlow
        .map { it?.photos.orEmpty() }
        .distinctUntilChanged()
        .map { OrderedHikePhotos.from(it).photos }

    private val ownsMap: Flow<Boolean> = mapClaimCoordinator.activeClaim
        .map { it?.routeKey == routeKey }
        .distinctUntilChanged()

    val uiState: StateFlow<WalkSummaryUiState> = combine(
        hikeFlow,
        walkFlow,
        trailFlow,
        userSettingsRepository.userSettings.catch { exception ->
            if (exception is IOException) emit(UserSettings()) else throw exception
        },
        photosFlow
    ) { hike: Hike?, walk: HikeWalk?, trail: WalkSummaryTrail?, settings: UserSettings, photos: List<HikePhoto> ->
        summaryState(hike = hike, walk = walk, trail = trail, settings = settings, photos = photos)
    }
        .combine(libraryStorage.unavailability()) { state, isUnavailable ->
            state.copy(isLibraryUnavailable = isUnavailable)
        }
        .flowOn(defaultDispatcher)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = WalkSummaryUiState(hikeId = hikeId, walkId = walkId)
        )

    init {
        mapClaimCoordinator.registerClaim(
            MapClaim(
                routeKey = routeKey,
                depth = SUMMARY_CLAIM_DEPTH,
                selectedHikeId = hikeId
            )
        )
        viewModelScope.launch {
            combine(ownsMap, stretchesFlow, hikeFlow) { owns, stretches, hike ->
                hike?.let { latestTintHex = it.tintHex }
                stretches?.takeIf { owns && hike != null }
            }.collect { shown -> if (shown != null) showStretches(shown) else takeStretchesOff() }
        }
        viewModelScope.launch {
            combine(ownsMap, trailFlow, walkFlow, ::PinInputs).collect(::updatePin)
        }
    }

    override fun onCleared() {
        takeStretchesOff()
        releasePin()
        mapClaimCoordinator.releaseClaim(routeKey)
    }

    /**
     * Moves the graph's tracker, and the map's pin under it, to [distanceMeters] along the trail.
     */
    fun onScrubDistance(distanceMeters: Double) {
        val trail = latestTrail ?: return
        val clamped = distanceMeters.coerceIn(0.0, trail.profile.totalDistanceMeters)
        scrubDistanceState.value = clamped
        if (mapClaimCoordinator.activeClaim.value?.routeKey == routeKey) {
            placePin(trail.profile.coordinateAt(clamped))
        }
    }

    suspend fun loadPhotoThumbnailBytes(photo: HikePhoto): ByteArray? = hikeRepository.readPhotoThumbnailBytes(photo)

    /**
     * Fits the map to the trail the stretches are drawn over, and lowers the sheet out of its way.
     * Off where there is nothing to show: a walk that covered nothing, or a trail changed since.
     */
    fun onShowOnMap(onCollapseSheet: () -> Unit) {
        val stretches = stretchesFlow.value
        val bounds = latestTrail?.profile?.boundingBox ?: stretches?.bounds
        if (stretches == null || bounds == null) return
        // Drawn again first, for stretches something else took off the map since.
        showStretches(stretches)
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.FitBounds(id = mapClaimCoordinator.nextCommandId(), bounds = bounds)
        )
        onCollapseSheet()
    }

    private fun summaryState(
        hike: Hike?,
        walk: HikeWalk?,
        trail: WalkSummaryTrail?,
        settings: UserSettings,
        photos: List<HikePhoto>
    ): WalkSummaryUiState {
        val walked = if (walk != null && trail != null && trail.isWalkedBy(walk)) walk else null
        return WalkSummaryUiState(
            hikeId = hikeId,
            walkId = walkId,
            hikeTitle = hike?.displayTitle.orEmpty(),
            tintHex = hike?.tintHex ?: RouteTint.DEFAULT_HEX,
            walk = walk,
            graph = if (walk != null && trail != null) trail.graph(hike, walk) else WalkSummaryGraph.Bar,
            figures = walk?.let {
                WalkShareFigures.from(it, title = "", profile = trail?.profile?.takeIf { walked != null })
            },
            trailAscentMeters = trail?.ascentMeters,
            distanceUnit = settings.distanceUnit,
            isRouteChanged = walk != null && trail != null && walked == null,
            canShowOnMap = walked != null && walked.coverage.ranges.isNotEmpty(),
            canShare = walk != null && trail != null,
            hasHike = hike != null,
            photos = if (hike != null) photos else emptyList(),
            isLoaded = true
        )
    }

    private fun showStretches(stretches: WalkSummaryStretches) {
        shownStretchesAt = walkOverlayState.show(
            MapWalkCoverageOverlay(
                hikeId = hikeId,
                segments = stretches.segments,
                tintHex = latestTintHex.ifBlank { RouteTint.DEFAULT_HEX }
            )
        )
    }

    private fun takeStretchesOff() {
        walkOverlayState.clear(shownAt = shownStretchesAt)
        shownStretchesAt = null
    }

    private fun updatePin(inputs: PinInputs) {
        val trail = inputs.trail
        val walk = inputs.walk
        latestTrail = trail
        if (trail == null || walk == null) {
            releasePin()
            return
        }
        // Once per trail: back from a screen pushed over the summary, the tracker is where the
        // hiker left it, and the pin goes back under it.
        val standFor = trail.revision to walk.id
        if (trackerStoodFor != standFor) {
            trackerStoodFor = standFor
            scrubDistanceState.value = trail.trackerStart(walk)
        }
        if (inputs.ownsMap) placePin(trail.profile.coordinateAt(scrubDistanceState.value)) else releasePin()
    }

    private fun placePin(coordinate: GeoCoordinate?) {
        if (coordinate == null) return
        pin.move(
            MapRouteHighlight(
                hikeId = hikeId,
                coordinate = coordinate,
                tintHex = latestTintHex.ifBlank { RouteTint.DEFAULT_HEX }
            )
        )
    }

    private fun releasePin() {
        pin.clear()
    }

    private data class PinInputs(val ownsMap: Boolean, val trail: WalkSummaryTrail?, val walk: HikeWalk?)

    companion object {
        const val ASSISTED_HIKE_ID = "hikeId"
        const val ASSISTED_WALK_ID = "walkId"
        private const val STOP_TIMEOUT_MILLIS = 5_000L
        private const val SUMMARY_CLAIM_DEPTH = 2
    }
}
