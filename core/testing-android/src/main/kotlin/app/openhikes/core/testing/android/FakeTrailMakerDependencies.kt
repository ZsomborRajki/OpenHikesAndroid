package app.openhikes.core.testing.android

import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.data.TrailDraftLoadResult
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailGraphCoverage
import app.openhikes.core.data.TrailStopGround
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailStopRecent
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.model.TrailStopTrail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory [TrailDraftRepository] fake for deterministic Trail Maker tests.
 */
class FakeTrailDraftRepository(
    initialDraft: StoredTrailDraft = StoredTrailDraft.Empty,
    initialRecents: List<TrailStopRecent> = emptyList()
) : TrailDraftRepository {
    private var storedDraft: StoredTrailDraft = initialDraft
    private val recentsFlow = MutableStateFlow(initialRecents)

    val currentStoredDraft: StoredTrailDraft
        get() = storedDraft

    var saveCount: Int = 0
        private set

    /** While set, every draft write and clear is refused with this error and nothing is stored. */
    var writeFailure: Throwable? = null

    /** While set, [loadDraft] returns this result instead of reading [storedDraft]. */
    var loadResultOverride: TrailDraftLoadResult? = null

    override val recentStops: Flow<List<TrailStopRecent>> = recentsFlow.asStateFlow()

    /** While set, [loadDraft] waits for it, so a test can act while the draft is still being read. */
    var loadGate: CompletableDeferred<Unit>? = null

    override suspend fun loadDraft(): TrailDraftLoadResult {
        loadGate?.await()
        loadResultOverride?.let { return it }
        return if (storedDraft.isEmpty) TrailDraftLoadResult.Empty else TrailDraftLoadResult.Loaded(storedDraft)
    }

    override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> {
        writeFailure?.let { return Result.failure(it) }
        saveCount += 1
        storedDraft = if (draft.isEmpty) StoredTrailDraft.Empty else draft
        return Result.success(Unit)
    }

    override suspend fun clearDraft(): Result<Unit> {
        writeFailure?.let { return Result.failure(it) }
        storedDraft = StoredTrailDraft.Empty
        return Result.success(Unit)
    }

    override suspend fun recordRecentStop(recent: TrailStopRecent) {
        if (recent.name.isBlank()) return
        recentsFlow.update { current ->
            val filtered = current.filterNot { it.isSamePlaceAs(recent) }
            (listOf(recent) + filtered).take(TrailStopRecent.LIMIT)
        }
    }

    override suspend fun removeRecentStop(id: String) {
        recentsFlow.update { current -> current.filterNot { it.id == id } }
    }
}

/**
 * Deterministic [StopPlaceSearchSource] fake for Trail Maker search & reverse-geocoding tests.
 */
class FakeStopPlaceSearchSource(
    var searchAnswer: suspend (String) -> TrailStopSearchAnswer = {
        TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)
    },
    var reverseNameProvider: (GeoCoordinate) -> String? = { null },
    var reverseAddressProvider: (GeoCoordinate) -> String? = { null }
) : StopPlaceSearchSource {
    /** Every search asked for, in order, with the map area it was to look in first. */
    val searchesAsked = mutableListOf<Pair<String, CommunityMapRegion?>>()

    override suspend fun search(query: String, biasRegion: CommunityMapRegion?): TrailStopSearchAnswer {
        searchesAsked += query to biasRegion
        return searchAnswer(query)
    }

    /** Every coordinate a stop name was asked for, in order. */
    val reverseNamesAsked = mutableListOf<GeoCoordinate>()

    override suspend fun reverseName(coordinate: GeoCoordinate): String? {
        reverseNamesAsked += coordinate
        return reverseNameProvider(coordinate)
    }

    override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = reverseAddressProvider(coordinate)
}

/**
 * Deterministic [TrailStopGround] fake: each answer is a suspending lambda, so a test can hold one
 * back (a graph still downloading) and count what was asked. Unavailable by default, like a UI test.
 */
class FakeTrailStopGround(
    override val isAvailable: Boolean = false,
    var placeNameProvider: suspend (GeoCoordinate) -> String? = { null },
    var trailProvider: suspend (GeoCoordinate) -> TrailStopTrail = { TrailStopTrail.Unnamed },
    var heightProvider: suspend (GeoCoordinate) -> Double? = { null }
) : TrailStopGround {
    var along: suspend (List<RouteCoordinate>) -> List<TrailPlaceRow> = { emptyList() }

    override suspend fun placesAlong(route: List<RouteCoordinate>): List<TrailPlaceRow> = along(route)

    val placeNamesAsked = mutableListOf<GeoCoordinate>()
    val trailsAsked = mutableListOf<GeoCoordinate>()
    val heightsAsked = mutableListOf<GeoCoordinate>()

    override suspend fun placeName(near: GeoCoordinate): String? {
        placeNamesAsked += near
        return placeNameProvider(near)
    }

    override suspend fun trail(at: GeoCoordinate): TrailStopTrail {
        trailsAsked += at
        return trailProvider(at)
    }

    override suspend fun height(at: GeoCoordinate): Double? {
        heightsAsked += at
        return heightProvider(at)
    }
}

/**
 * [TrailGraphCoverage] fake: a test installs, updates, or removes an area with [install] and
 * [remove], naming the legs whose ground it holds, and the revision moves on as it does when the
 * real archives are reopened. [gate], when set, holds every coverage read until it completes.
 */
class FakeTrailGraphCoverage(initialRevision: Long = 0L) : TrailGraphCoverage {
    private val revisionFlow = MutableStateFlow(initialRevision)
    private val holdsSince = LinkedHashMap<TrailLegEnds, Long>()

    override val revisions: StateFlow<Long> = revisionFlow.asStateFlow()

    /** Every leg asked about, in order, with the revision it was asked about since. */
    val asked: MutableList<Pair<TrailLegEnds, Long>> = mutableListOf()

    var gate: CompletableDeferred<Unit>? = null

    /** An area finishes downloading, or is replaced by an update, holding the ground of [legs]. */
    fun install(vararg legs: TrailLegEnds) {
        val next = revisionFlow.value + 1L
        for (leg in legs) holdsSince[leg] = next
        revisionFlow.value = next
    }

    /** An area is removed: nothing is gained, and the revision moves on. */
    fun remove(vararg legs: TrailLegEnds) {
        for (leg in legs) holdsSince.remove(leg)
        revisionFlow.update { it + 1L }
    }

    override suspend fun gainedAlong(ends: TrailLegEnds, sinceRevision: Long): Boolean {
        asked += ends to sinceRevision
        gate?.await()
        return (holdsSince[ends] ?: Long.MIN_VALUE) > sinceRevision
    }
}
