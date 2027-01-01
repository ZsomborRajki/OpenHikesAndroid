package app.openhikes.feature.hikes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.links.SharedHikeText
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.SharedHikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPlacePin
import app.openhikes.core.map.MapRouteOverlay
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.TrailPlacesClaim
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.toMapRouteOverlay
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeMapRoute
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.Mercator
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.SharedHikeAddOutcome
import app.openhikes.core.model.SharedHikeKind
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.model.SharedHikeLoad
import app.openhikes.core.model.SharedHikePlace
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.UserSettings
import app.openhikes.core.ui.navigation.SharedHikeRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Why a shared hike is not on screen. Only an answer that may change by itself, or once the
 * hiker changes a setting, offers *Try Again*.
 */
enum class SharedHikeProblem(val canTryAgain: Boolean) {
    /** The phone has no connection; nothing was sent. */
    OFFLINE(canTryAgain = true),

    /** Data Saver holds back requests on this metered connection; nothing was sent. */
    DATA_SAVER(canTryAgain = true),

    /** No hike has this link: never had, or its sender stopped sharing it. */
    NOT_FOUND(canTryAgain = false),

    /** The hike was shared in a later version of the format than this app reads. */
    NEWER_VERSION(canTryAgain = false),

    /** An answer came, but not a document this app can read. */
    UNREADABLE(canTryAgain = false),

    /** No usable answer came back; the site may answer in a moment. */
    UNAVAILABLE(canTryAgain = true)
}

/**
 * What the screen shows of a shared hike: the sender's own figures where the document has them,
 * and only texts the reader already bounded, made safe to draw by [SharedHikeText]. [title] is
 * empty when nothing visible is left of it. [distanceMeters] falls back to the line's own length,
 * which never bridges a pause. A walk has a [durationSeconds], a trail an [estimatedSeconds].
 * [places] are in the sender's order, which is the order along the trail: measuring where up to 500
 * of them stand along a line of up to 150,000 points is too much work for a page only looked at.
 */
data class SharedHikeSummary(
    val title: String,
    val day: LocalDate,
    val distanceMeters: Double,
    val ascentMeters: Double?,
    val sharedBy: String?,
    val notes: String?,
    val durationSeconds: Double? = null,
    val estimatedSeconds: Double? = null,
    val places: List<TrailPlaceRow> = emptyList()
)

/** Where opening a shared hike's link is. */
sealed interface SharedHikePhase {
    data object Loading : SharedHikePhase

    data class Loaded(val summary: SharedHikeSummary) : SharedHikePhase

    data class Failed(val problem: SharedHikeProblem) : SharedHikePhase
}

/**
 * Immutable state of [SharedHikeScreen]. [savedCopyId] is the copy of this link's hike already in
 * My Hikes, which the main button then opens instead of adding the hike twice.
 */
data class SharedHikeUiState(
    val phase: SharedHikePhase = SharedHikePhase.Loading,
    val savedCopyId: HikeId? = null,
    val isAdding: Boolean = false,
    val addFailed: Boolean = false,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val pendingOpenHikeId: HikeId? = null,
    /**
     * What this launch made of the saved hikes, null until it has tried to open them. Until then
     * adding is not offered; on a launch that could not open them, whether this hike is one of them
     * is not known, and nothing can be added.
     */
    val library: LibraryStorageState? = null
) {
    val summary: SharedHikeSummary?
        get() = (phase as? SharedHikePhase.Loaded)?.summary
}

private data class SharedHikeContent(
    val phase: SharedHikePhase = SharedHikePhase.Loading,
    val hike: SharedHike? = null,
    val pins: List<MapPlacePin> = emptyList()
)

private data class SharedHikeAddState(
    val isAdding: Boolean = false,
    val addFailed: Boolean = false,
    val pendingOpenHikeId: HikeId? = null
)

/**
 * Scoped ViewModel for [SharedHikeRoute]: asks once for the hike behind the link, draws its line
 * and places on the map while the screen owns it, and adds it to My Hikes only on the hiker's tap.
 *
 * Opening the screen is the only thing that sends a request, and nothing is written by it: the
 * line and the pins are drawn through the screen's claims, which leave with the screen, so a
 * recording or a walk under way keeps its own line and takes the map back when the hiker goes back
 * to it. The pins keep to the hiker's *Pins* switch, as a saved hike's do. A link id that does not
 * parse (a key restored from a changed format) never reaches the network.
 */
@HiltViewModel(assistedFactory = SharedHikeViewModel.Factory::class)
class SharedHikeViewModel @AssistedInject constructor(
    @Assisted linkIdText: String,
    private val sharedHikeRepository: SharedHikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val trailPlacesOverlayState: TrailPlacesOverlayState,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    libraryStorage: LibraryStorage = LibraryStorage.Durable
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(linkIdText: String): SharedHikeViewModel
    }

    private val linkId: SharedHikeLinkId? = SharedHikeLinkId.parse(linkIdText)
    private val routeKey = SharedHikeRoute(linkIdText)
    private val previewHikeId = HikeId("$PREVIEW_ID_PREFIX$linkIdText")
    private val contentState = MutableStateFlow(SharedHikeContent())
    private val addState = MutableStateFlow(SharedHikeAddState())
    private var loadJob: Job? = null
    private var hasFramed = false

    private val savedCopyFlow = linkId?.let(sharedHikeRepository::observeSavedCopy)
        ?.catch { exception -> if (exception is IOException) emit(null) else throw exception }
        ?.onStart { emit(null) }
        ?: emptyFlow<HikeId?>().onStart { emit(null) }

    private val settingsFlow = userSettingsRepository.userSettings
        .catch { exception -> if (exception is IOException) emit(UserSettings()) else throw exception }

    private val distanceUnitFlow = settingsFlow
        .map { it.distanceUnit }
        .onStart { emit(DistanceUnit.METRIC) }
        .distinctUntilChanged()

    /** Kept as long as the screen is, so one the hiker comes back to does not ask again. */
    private val libraryState = flow<LibraryStorageState?> { emit(libraryStorage.open()) }
        .stateIn(scope = viewModelScope, started = SharingStarted.Eagerly, initialValue = null)

    val uiState: StateFlow<SharedHikeUiState> = combine(
        contentState,
        savedCopyFlow,
        addState,
        distanceUnitFlow,
        libraryState
    ) { content, savedCopyId, add, distanceUnit, library ->
        SharedHikeUiState(
            phase = content.phase,
            savedCopyId = savedCopyId,
            isAdding = add.isAdding,
            addFailed = add.addFailed,
            distanceUnit = distanceUnit,
            pendingOpenHikeId = add.pendingOpenHikeId,
            library = library
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = SharedHikeUiState()
    )

    init {
        mapClaimCoordinator.registerClaim(MapClaim(routeKey = routeKey, depth = INITIAL_CLAIM_DEPTH))
        viewModelScope.launch {
            combine(
                contentState.map { it.pins }.distinctUntilChanged(),
                settingsFlow.map { it.showsPlacePins }.distinctUntilChanged()
            ) { pins, showsPins -> if (showsPins) pins else emptyList() }.collect { pins ->
                trailPlacesOverlayState.setClaim(
                    TrailPlacesClaim(
                        routeKey = routeKey,
                        overlay = MapTrailPlacesOverlay(pins = pins, pinsAreButtons = false)
                    )
                )
            }
        }
        load()
    }

    /** Asks again, only after an answer that may change by itself or with a setting. */
    fun onTryAgain() {
        val phase = contentState.value.phase
        if (phase is SharedHikePhase.Failed && phase.problem.canTryAgain) load()
    }

    /**
     * The main button: opens the copy already in My Hikes, or adds this hike once. A second tap
     * while adding, or one before the hike has loaded or the library is known to be open, does nothing.
     */
    fun onAddOrOpen() {
        val savedCopyId = uiState.value.savedCopyId
        val id = linkId
        val hike = contentState.value.hike
        when {
            savedCopyId != null -> addState.update { it.copy(pendingOpenHikeId = savedCopyId) }
            libraryState.value != LibraryStorageState.DURABLE || addState.value.isAdding -> Unit
            id != null && hike != null -> add(id, hike)
        }
    }

    private fun add(id: SharedHikeLinkId, hike: SharedHike) {
        addState.update { it.copy(isAdding = true, addFailed = false) }
        viewModelScope.launch {
            val opened = when (val outcome = sharedHikeRepository.addToMyHikes(id, hike)) {
                is SharedHikeAddOutcome.Added -> outcome.hikeId
                is SharedHikeAddOutcome.AlreadyInMyHikes -> outcome.hikeId
                SharedHikeAddOutcome.Failed -> null
            }
            addState.update {
                it.copy(isAdding = false, addFailed = opened == null, pendingOpenHikeId = opened)
            }
        }
    }

    fun onConsumePendingOpenHike() {
        addState.update { it.copy(pendingOpenHikeId = null) }
    }

    private fun load() {
        val id = linkId
        if (id == null) {
            contentState.value = SharedHikeContent(phase = SharedHikePhase.Failed(SharedHikeProblem.NOT_FOUND))
            return
        }
        loadJob?.cancel()
        contentState.value = SharedHikeContent(phase = SharedHikePhase.Loading)
        loadJob = viewModelScope.launch {
            when (val load = sharedHikeRepository.load(id)) {
                is SharedHikeLoad.Loaded -> show(load.hike)
                SharedHikeLoad.NotFound -> fail(SharedHikeProblem.NOT_FOUND)
                SharedHikeLoad.Unreadable -> fail(SharedHikeProblem.UNREADABLE)
                SharedHikeLoad.NewerVersion -> fail(SharedHikeProblem.NEWER_VERSION)
                SharedHikeLoad.Offline -> fail(SharedHikeProblem.OFFLINE)
                SharedHikeLoad.DataSaver -> fail(SharedHikeProblem.DATA_SAVER)
                SharedHikeLoad.Unavailable -> fail(SharedHikeProblem.UNAVAILABLE)
            }
        }
    }

    private fun fail(problem: SharedHikeProblem) {
        contentState.value = SharedHikeContent(phase = SharedHikePhase.Failed(problem))
    }

    private suspend fun show(hike: SharedHike) {
        val prepared = withContext(defaultDispatcher) {
            val places = hike.places.mapIndexed { index, place -> row(index, place) }
            PreparedSharedHike(
                summary = SharedHikeSummary(
                    title = SharedHikeText.line(hike.title).orEmpty(),
                    day = hike.day,
                    distanceMeters = hike.figures.distanceMeters ?: RouteGeometry.routeLengthMeters(hike.route),
                    ascentMeters = hike.figures.ascentMeters,
                    sharedBy = SharedHikeText.line(hike.sharedBy),
                    notes = SharedHikeText.paragraphs(hike.notes),
                    durationSeconds = hike.figures.durationSeconds.takeIf { hike.kind == SharedHikeKind.WALK },
                    estimatedSeconds = hike.figures.estimatedSeconds.takeIf { hike.kind == SharedHikeKind.TRAIL },
                    places = places
                ),
                overlay = HikeMapRoute(
                    hikeId = previewHikeId,
                    route = hike.route,
                    tintHex = hike.tintHex,
                    routeBorderHex = RouteBorder.NONE_HEX,
                    routeWidthDp = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
                    linePattern = RouteLinePattern.Default
                ).toMapRouteOverlay(isSelected = true),
                bounds = GeoBoundingBox.from(hike.route.map { it.coordinate }),
                pins = pinsOf(places)
            )
        }
        contentState.value = SharedHikeContent(
            phase = SharedHikePhase.Loaded(prepared.summary),
            hike = hike,
            pins = prepared.pins
        )
        mapClaimCoordinator.registerClaim(
            MapClaim(routeKey = routeKey, depth = INITIAL_CLAIM_DEPTH, previewRoute = prepared.overlay)
        )
        val bounds = prepared.bounds
        if (bounds != null && !hasFramed) {
            hasFramed = true
            mapClaimCoordinator.requestCameraCommand(
                routeKey = routeKey,
                command = MapCameraCommand.FitBounds(id = mapClaimCoordinator.nextCommandId(), bounds = bounds)
            )
        }
    }

    /** A note is kept to one paragraph, so that its line breaks cannot stretch its row. */
    private fun row(index: Int, place: SharedHikePlace) = TrailPlaceRow(
        place = TrailPoint(
            id = "$index",
            hikeId = previewHikeId,
            coordinate = place.coordinate,
            name = SharedHikeText.line(place.name).orEmpty(),
            symbol = place.symbol?.rawValue,
            note = SharedHikeText.line(place.note).orEmpty()
        )
    )

    /** At most [MAXIMUM_PINS], spread along the trail; a place past the map's edge has no pin. */
    private fun pinsOf(places: List<TrailPlaceRow>): List<MapPlacePin> {
        val onMap = places.map { it.place }.filter {
            Mercator.isRepresentable(it.coordinate.latitude, it.coordinate.longitude)
        }
        val drawn = if (onMap.size <= MAXIMUM_PINS) {
            onMap
        } else {
            List(MAXIMUM_PINS) { index -> onMap[index * onMap.size / MAXIMUM_PINS] }
        }
        return drawn.map { place ->
            MapPlacePin(id = place.id, coordinate = place.coordinate, symbol = place.symbolKind, name = place.name)
        }
    }

    override fun onCleared() {
        loadJob?.cancel()
        trailPlacesOverlayState.clearClaim(routeKey)
        mapClaimCoordinator.releaseClaim(routeKey)
    }

    private class PreparedSharedHike(
        val summary: SharedHikeSummary,
        val overlay: MapRouteOverlay,
        val bounds: GeoBoundingBox?,
        val pins: List<MapPlacePin>
    )

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val INITIAL_CLAIM_DEPTH = 2

        /**
         * Every pin is placed again in each frame the map moves, and how many there are is up to
         * whoever made the link. The page lists all the places, and the saved copy draws them all.
         */
        const val MAXIMUM_PINS = 100

        /** The map line's own id, which no hike in the library can have. */
        const val PREVIEW_ID_PREFIX = "shared-link:"
    }
}
