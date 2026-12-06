package app.openhikes.feature.community

import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CommunityTitleRequest
import app.openhikes.core.model.CuratedTrailSource
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Coordinates debounced and immediate OpenStreetMap trail-name searches around the latest settled
 * map viewport, whether or not the *Community* tab is open.
 *
 * Requests are deduplicated by [CommunityTitleRequest] (`normalizedTitle` + 25–50 km search circle):
 * - Same words over the same map reuse the standing complete answer.
 * - Same words over a moved map ask again around the new valley.
 * - Answers that missed a trail square (`isMissingSquares = true`) or failed forget [requestedTitle]
 *   so refocusing or resubmitting the same words retries cleanly.
 * - Editing the query synchronously clears stale matches and cancels any in-flight work.
 */
class CommunityTitleSearchController(
    private val curatedTrailSource: CuratedTrailSource,
    private val areaProvider: () -> CommunitySearchArea?,
    private val scope: CoroutineScope,
    private val quietPeriodMillis: Long = DEFAULT_QUIET_PERIOD_MILLIS
) {
    private val matchingListingsFlow = MutableStateFlow<List<CommunityListing>>(emptyList())
    private val isSearchingFlow = MutableStateFlow(false)
    private val generation = AtomicLong(0L)

    @Volatile
    private var currentTitleQuery: String = ""

    @Volatile
    private var requestedTitle: CommunityTitleRequest? = null

    @Volatile
    private var searchJob: Job? = null

    val matchingListings: StateFlow<List<CommunityListing>> = matchingListingsFlow.asStateFlow()
    val isSearching: StateFlow<Boolean> = isSearchingFlow.asStateFlow()

    /**
     * Synchronously invalidates standing matches and cancels in-flight work when the normalized
     * query changes.
     */
    fun prepare(query: String) {
        val normalized = normalizedTitle(query)
        if (normalized == currentTitleQuery) return
        currentTitleQuery = normalized
        requestedTitle = null
        generation.incrementAndGet()
        searchJob?.cancel()
        searchJob = null
        isSearchingFlow.value = false
        matchingListingsFlow.value = emptyList()
    }

    /**
     * Schedules a title search after [delayMillis] of typing quiet time.
     */
    fun schedule(query: String, delayMillis: Long = quietPeriodMillis) {
        prepare(query)
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        val initialRequest = CommunityTitleRequest(title = currentTitleQuery, area = areaProvider())
        if (requestedTitle == initialRequest) return
        val expectedTitle = currentTitleQuery
        val token = generation.incrementAndGet()
        searchJob?.cancel()
        searchJob = scope.launch {
            if (delayMillis > 0L) delay(delayMillis)
            if (generation.get() != token || currentTitleQuery != expectedTitle) return@launch
            val latestRequest = CommunityTitleRequest(title = expectedTitle, area = areaProvider())
            if (requestedTitle == latestRequest) return@launch
            executeSearch(trimmed = trimmed, request = latestRequest, token = token)
        }
    }

    /**
     * Runs a title search immediately (flushing any pending debounce). Reuses an already-complete
     * answer when both the normalized words and the map's title search area are unchanged.
     */
    fun searchNow(query: String) {
        prepare(query)
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        val request = CommunityTitleRequest(title = currentTitleQuery, area = areaProvider())
        if (requestedTitle == request) return
        val token = generation.incrementAndGet()
        searchJob?.cancel()
        searchJob = scope.launch {
            executeSearch(trimmed = trimmed, request = request, token = token)
        }
    }

    fun clear() {
        prepare("")
    }

    fun listingById(listingId: String): CommunityListing? =
        matchingListingsFlow.value.firstOrNull { it.id == listingId }

    private suspend fun executeSearch(trimmed: String, request: CommunityTitleRequest, token: Long) {
        requestedTitle = request
        isSearchingFlow.value = true
        try {
            val answer = curatedTrailSource.trailsMatching(
                query = trimmed,
                area = request.area,
                limit = RESULT_LIMIT
            )
            if (generation.get() != token || currentTitleQuery != request.title) return
            matchingListingsFlow.value = answer.trails.map { it.toListing() }
            if (answer.isMissingSquares) {
                requestedTitle = null
            }
        } catch (cancelled: CancellationException) {
            if (generation.get() == token && requestedTitle == request) {
                requestedTitle = null
            }
            throw cancelled
        } catch (_: Throwable) {
            if (generation.get() == token && requestedTitle == request) {
                requestedTitle = null
            }
        } finally {
            if (generation.get() == token) {
                isSearchingFlow.value = false
            }
        }
    }

    companion object {
        const val DEFAULT_QUIET_PERIOD_MILLIS = 300L
        const val RESULT_LIMIT = 25

        fun normalizedTitle(query: String): String = query.trim().lowercase(Locale.ROOT)
    }
}
