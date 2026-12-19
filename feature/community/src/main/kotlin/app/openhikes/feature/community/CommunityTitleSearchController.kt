package app.openhikes.feature.community

import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CommunityTitleRequest
import app.openhikes.core.model.CuratedTrailSource
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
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
 * - Editing the query synchronously clears stale matches and cancels any in-flight work. All state
 *   transitions (generation checks, invalidation, and result publication) are serialized under
 *   [stateLock] so worker publication can never overwrite a newer query or `clear()`.
 */
class CommunityTitleSearchController(
    private val curatedTrailSource: CuratedTrailSource,
    private val areaProvider: () -> CommunitySearchArea?,
    private val scope: CoroutineScope,
    private val quietPeriodMillis: Long = DEFAULT_QUIET_PERIOD_MILLIS
) {
    private val stateLock = Any()
    private val matchingListingsFlow = MutableStateFlow<List<CommunityListing>>(emptyList())
    private val isSearchingFlow = MutableStateFlow(false)

    private var generation: Long = 0L
    private var currentTitleQuery: String = ""
    private var requestedTitle: CommunityTitleRequest? = null
    private var searchJob: Job? = null

    val matchingListings: StateFlow<List<CommunityListing>> = matchingListingsFlow.asStateFlow()
    val isSearching: StateFlow<Boolean> = isSearchingFlow.asStateFlow()

    /**
     * Synchronously invalidates standing matches and cancels in-flight work when the normalized
     * query changes.
     */
    fun prepare(query: String) {
        val normalized = normalizedTitle(query)
        val jobToCancel = synchronized(stateLock) {
            invalidateLockedIfChanged(normalized)
        }
        jobToCancel?.cancel()
    }

    /**
     * Schedules a title search after [delayMillis] of typing quiet time.
     */
    fun schedule(query: String, delayMillis: Long = quietPeriodMillis) {
        val trimmed = query.trim()
        val normalized = normalizedTitle(query)
        val initialArea = if (trimmed.isNotEmpty()) areaProvider() else null
        val plan = synchronized(stateLock) {
            val changedJob = invalidateLockedIfChanged(normalized)
            val initialRequest = CommunityTitleRequest(title = currentTitleQuery, area = initialArea)
            if (trimmed.isEmpty() || requestedTitle == initialRequest) {
                SchedulePlan(jobToCancel = changedJob, token = null, expectedTitle = currentTitleQuery)
            } else {
                val token = ++generation
                val jobToCancel = searchJob ?: changedJob
                searchJob = null
                SchedulePlan(jobToCancel = jobToCancel, token = token, expectedTitle = currentTitleQuery)
            }
        }
        plan.jobToCancel?.cancel()
        val token = plan.token ?: return
        val job = scope.launch {
            if (delayMillis > 0L) delay(delayMillis)
            val latestArea = areaProvider()
            val latestRequest = synchronized(stateLock) {
                val candidate = CommunityTitleRequest(title = plan.expectedTitle, area = latestArea)
                val stillCurrent = generation == token &&
                    currentTitleQuery == plan.expectedTitle &&
                    requestedTitle != candidate
                if (stillCurrent) {
                    requestedTitle = candidate
                    isSearchingFlow.value = true
                    candidate
                } else {
                    null
                }
            }
            if (latestRequest != null) {
                executeSearch(trimmed = trimmed, request = latestRequest, token = token)
            }
        }
        assignJobOrCancel(token = token, job = job)
    }

    /**
     * Runs a title search immediately (flushing any pending debounce). Reuses an already-complete
     * answer when both the normalized words and the map's title search area are unchanged.
     */
    fun searchNow(query: String) {
        val trimmed = query.trim()
        val normalized = normalizedTitle(query)
        val area = if (trimmed.isNotEmpty()) areaProvider() else null
        val plan = synchronized(stateLock) {
            val changedJob = invalidateLockedIfChanged(normalized)
            val request = CommunityTitleRequest(title = currentTitleQuery, area = area)
            if (trimmed.isEmpty() || requestedTitle == request) {
                ImmediatePlan(jobToCancel = changedJob, token = null, request = null)
            } else {
                val token = ++generation
                val jobToCancel = searchJob ?: changedJob
                searchJob = null
                requestedTitle = request
                isSearchingFlow.value = true
                ImmediatePlan(jobToCancel = jobToCancel, token = token, request = request)
            }
        }
        plan.jobToCancel?.cancel()
        val token = plan.token ?: return
        val request = plan.request ?: return
        val job = scope.launch {
            executeSearch(trimmed = trimmed, request = request, token = token)
        }
        assignJobOrCancel(token = token, job = job)
    }

    fun clear() {
        prepare("")
    }

    fun listingById(listingId: String): CommunityListing? =
        matchingListingsFlow.value.firstOrNull { it.id == listingId }

    /** Removes a listed-only match whose relation Overpass confirmed has no drawable line. */
    fun dropListedOnly(listingId: String) {
        synchronized(stateLock) {
            val current = matchingListingsFlow.value
            if (current.any { it.id == listingId && !it.hasRoute }) {
                matchingListingsFlow.value = current.filterNot { it.id == listingId && !it.hasRoute }
            }
        }
    }

    private fun invalidateLockedIfChanged(normalized: String): Job? = if (normalized == currentTitleQuery) {
        null
    } else {
        currentTitleQuery = normalized
        requestedTitle = null
        generation += 1L
        val oldJob = searchJob
        searchJob = null
        isSearchingFlow.value = false
        matchingListingsFlow.value = emptyList()
        oldJob
    }

    private fun assignJobOrCancel(token: Long, job: Job) {
        val stale = synchronized(stateLock) {
            if (generation == token) {
                searchJob = job
                false
            } else {
                true
            }
        }
        if (stale) {
            job.cancel()
        }
    }

    private suspend fun executeSearch(trimmed: String, request: CommunityTitleRequest, token: Long) {
        try {
            val answer = curatedTrailSource.trailsMatching(
                query = trimmed,
                area = request.area,
                limit = RESULT_LIMIT
            )
            val listings = answer.trails.map { it.toListing() }
            synchronized(stateLock) {
                if (generation == token && currentTitleQuery == request.title) {
                    matchingListingsFlow.value = listings
                    if (answer.isMissingSquares) {
                        requestedTitle = null
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            resetRequestedTitleIfCurrent(token = token, request = request)
            throw cancelled
        } catch (_: Throwable) {
            resetRequestedTitleIfCurrent(token = token, request = request)
        } finally {
            val activeJob = currentCoroutineContext()[Job]
            synchronized(stateLock) {
                if (generation == token) {
                    isSearchingFlow.value = false
                    if (searchJob === activeJob) {
                        searchJob = null
                    }
                }
            }
        }
    }

    private fun resetRequestedTitleIfCurrent(token: Long, request: CommunityTitleRequest) {
        synchronized(stateLock) {
            if (generation == token && requestedTitle == request) {
                requestedTitle = null
            }
        }
    }

    private data class SchedulePlan(val jobToCancel: Job?, val token: Long?, val expectedTitle: String)

    private data class ImmediatePlan(val jobToCancel: Job?, val token: Long?, val request: CommunityTitleRequest?)

    companion object {
        const val DEFAULT_QUIET_PERIOD_MILLIS = 300L
        const val RESULT_LIMIT = 25

        fun normalizedTitle(query: String): String = query.trim().lowercase(Locale.ROOT)
    }
}
