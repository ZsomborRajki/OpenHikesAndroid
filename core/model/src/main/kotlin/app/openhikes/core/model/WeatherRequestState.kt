package app.openhikes.core.model

import kotlin.math.max
import kotlin.math.min

/**
 * Refresh freshness, movement throttling, staleness, and failure backoff durations.
 */
data class WeatherPollingPolicy(
    val freshnessSeconds: Long,
    val minimumRequestSeconds: Long,
    val retryDelaySeconds: List<Long>
) {
    val freshnessMillis: Long
        get() = freshnessSeconds * MILLIS_PER_SECOND

    val minimumRequestMillis: Long
        get() = minimumRequestSeconds * MILLIS_PER_SECOND

    /**
     * Two freshness intervals: one missed scheduled refresh plus the retry backoff ladder before
     * the badge dims to indicate the reading is no longer current.
     */
    val stalenessSeconds: Long
        get() = freshnessSeconds * STALENESS_MULTIPLIER

    val stalenessMillis: Long
        get() = stalenessSeconds * MILLIS_PER_SECOND

    fun retryDelayMillis(afterFailureCount: Int): Long {
        if (retryDelaySeconds.isEmpty()) return freshnessMillis
        val idx = min(max(afterFailureCount - 1, 0), retryDelaySeconds.lastIndex)
        return retryDelaySeconds[idx] * MILLIS_PER_SECOND
    }

    companion object {
        private const val MILLIS_PER_SECOND = 1_000L
        private const val STALENESS_MULTIPLIER = 2L
        private const val STANDARD_FRESHNESS_SECONDS = 15L * 60L
        private const val STANDARD_MIN_REQUEST_SECONDS = 60L
        private const val RETRY_STEP_1_SECONDS = 5L
        private const val RETRY_STEP_2_SECONDS = 30L
        private const val RETRY_STEP_3_SECONDS = 2L * 60L
        private const val RETRY_STEP_4_SECONDS = 15L * 60L

        val Standard = WeatherPollingPolicy(
            freshnessSeconds = STANDARD_FRESHNESS_SECONDS,
            minimumRequestSeconds = STANDARD_MIN_REQUEST_SECONDS,
            retryDelaySeconds = listOf(
                RETRY_STEP_1_SECONDS,
                RETRY_STEP_2_SECONDS,
                RETRY_STEP_3_SECONDS,
                RETRY_STEP_4_SECONDS
            )
        )
    }
}

/**
 * Why a weather fetch is being considered, determining which freshness floor applies.
 */
enum class WeatherRequestReason {
    ASKED,
    EXPIRY,
    FOCUS,
    MOVEMENT
}

/**
 * Per-subject freshness, backoff, owed-movement, and bounded LRU memory governing when weather
 * requests may be issued.
 *
 * A forecast that arrives while its warning check fails counts as a success here, and the warnings
 * alone are owed again on the ladder of a failed forecast ([recordWarningCheck]), until they are
 * answered or the next forecast asks for both.
 *
 * It lives as long as the process, so every time here is the clock's monotonic one, never the wall
 * clock: one set back would hold the next request off until it had caught up. The age of a reading,
 * which is kept across a restart, is [WeatherSnapshot]'s to tell.
 */
class WeatherRequestState {
    private data class Entry(
        var lastSuccessMillis: Long? = null,
        var failureCount: Int = 0,
        var nextAttemptMillis: Long? = null,
        var owesMovement: Boolean = false,
        var failedWarningChecks: Int = 0,
        var nextWarningCheckMillis: Long? = null
    )

    private val entries = LinkedHashMap<String, Entry>()

    /**
     * Returns whether a request for [key] should go out at [nowMillis], recording an owed
     * movement when a [WeatherRequestReason.MOVEMENT] request is deferred by the floor or an
     * in-flight request.
     */
    fun shouldRequest(
        key: String,
        reason: WeatherRequestReason,
        nowMillis: Long,
        policy: WeatherPollingPolicy = WeatherPollingPolicy.Standard,
        isAsking: Boolean = false
    ): Boolean {
        val willRequest = isDue(entries[key], reason, nowMillis, policy) && !isAsking
        update(key) { entry ->
            if (willRequest) {
                entry.owesMovement = false
                entry.nextWarningCheckMillis = null
            } else if (reason == WeatherRequestReason.MOVEMENT) {
                entry.owesMovement = true
            }
        }
        return willRequest
    }

    fun recordSuccess(key: String, nowMillis: Long, keepingInFront: String? = null) {
        update(key, keepingInFront = keepingInFront) { entry ->
            entry.lastSuccessMillis = nowMillis
            entry.failureCount = 0
            entry.nextAttemptMillis = null
            entry.nextWarningCheckMillis = null
        }
    }

    /**
     * Records what became of the warning check of the forecast [recordSuccess] was last told of, or
     * of a later one of its warnings alone. A place with no authority to ask [isAnswered] as well.
     */
    fun recordWarningCheck(
        key: String,
        isAnswered: Boolean,
        nowMillis: Long,
        policy: WeatherPollingPolicy = WeatherPollingPolicy.Standard
    ) {
        val entry = entries[key] ?: return
        entry.failedWarningChecks = if (isAnswered) 0 else entry.failedWarningChecks + 1
        entry.nextWarningCheckMillis =
            if (isAnswered) null else nowMillis + policy.retryDelayMillis(entry.failedWarningChecks)
    }

    /** Whether the warnings alone are to be asked for now; the caller that is told so does ask. */
    fun shouldRecheckWarnings(key: String, nowMillis: Long): Boolean {
        val entry = entries[key] ?: return false
        val isDue = entry.nextWarningCheckMillis?.let { nowMillis >= it } == true
        if (isDue) entry.nextWarningCheckMillis = null
        return isDue
    }

    /** When the warnings alone of [key] are next to be asked for, or `null` while none are owed. */
    fun nextWarningCheckMillis(key: String): Long? = entries[key]?.nextWarningCheckMillis

    fun recordFailure(
        key: String,
        nowMillis: Long,
        policy: WeatherPollingPolicy = WeatherPollingPolicy.Standard,
        keepingInFront: String? = null
    ) {
        update(key, keepingInFront = keepingInFront) { entry ->
            entry.lastSuccessMillis = null
            entry.failureCount += 1
            entry.nextAttemptMillis = nowMillis + policy.retryDelayMillis(entry.failureCount)
        }
    }

    /**
     * Clears backoff for [key] when a hiker explicitly taps Retry on an unavailable weather sheet.
     */
    fun clearBackoff(key: String) {
        val entry = entries[key] ?: return
        entry.failureCount = 0
        entry.nextAttemptMillis = null
    }

    /**
     * Returns whether the most recent request attempt for [key] failed without a subsequent
     * success or manual backoff clear.
     */
    fun hasPendingFailure(key: String): Boolean = (entries[key]?.failureCount ?: 0) > 0

    /**
     * Non-mutating query for when [key] next becomes eligible for refresh without touching LRU order.
     */
    fun nextEligibleMillis(key: String, policy: WeatherPollingPolicy = WeatherPollingPolicy.Standard): Long? {
        val entry = entries[key]
        val lastSuccess = entry?.lastSuccessMillis
        val interval = if (entry?.owesMovement == true) policy.minimumRequestMillis else policy.freshnessMillis
        return when {
            entry == null -> null
            entry.nextAttemptMillis != null -> entry.nextAttemptMillis
            lastSuccess != null -> lastSuccess + interval
            else -> null
        }
    }

    private fun isDue(
        entry: Entry?,
        reason: WeatherRequestReason,
        nowMillis: Long,
        policy: WeatherPollingPolicy
    ): Boolean {
        val nextAttempt = entry?.nextAttemptMillis
        val lastSuccess = entry?.lastSuccessMillis
        return when {
            entry == null -> true
            nextAttempt != null -> nowMillis >= nextAttempt
            lastSuccess == null -> true
            else -> nowMillis - lastSuccess >= minimumIntervalMillis(reason, entry, policy)
        }
    }

    private fun minimumIntervalMillis(reason: WeatherRequestReason, entry: Entry, policy: WeatherPollingPolicy): Long {
        if (entry.owesMovement) return policy.minimumRequestMillis
        return when (reason) {
            WeatherRequestReason.FOCUS, WeatherRequestReason.EXPIRY -> policy.freshnessMillis
            WeatherRequestReason.MOVEMENT, WeatherRequestReason.ASKED -> policy.minimumRequestMillis
        }
    }

    private fun update(key: String, keepingInFront: String? = null, change: (Entry) -> Unit) {
        val entry = entries.getOrPut(key) { Entry() }
        change(entry)
        entries.touchWeatherRecency(key, keepingInFront = keepingInFront, limit = TRACKED_SUBJECT_LIMIT)
    }

    companion object {
        const val TRACKED_SUBJECT_LIMIT = 8
    }
}

/**
 * Moves [key] to the most-recently-used tail of a [LinkedHashMap] (or just behind [keepingInFront]
 * when that is another active entry) and evicts the oldest entries above [limit].
 */
fun <V> LinkedHashMap<String, V>.touchWeatherRecency(key: String, keepingInFront: String?, limit: Int) {
    val value = remove(key) ?: return
    val preserveFront = keepingInFront != null && keepingInFront != key && containsKey(keepingInFront)
    if (preserveFront) {
        val frontValue = remove(keepingInFront)
        put(key, value)
        if (frontValue != null) {
            put(keepingInFront, frontValue)
        }
    } else {
        put(key, value)
    }
    while (size > limit) {
        val oldestKey = keys.firstOrNull() ?: break
        remove(oldestKey)
    }
}
