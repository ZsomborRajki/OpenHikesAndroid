package app.openhikes.core.network

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.RetryAfterParser
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Process-wide wait shared by all Overpass callers (places and curated trails) so a quota refusal
 * (`429`), overloaded gateway (`503`/`504`), or busy/aborted Overpass query (`200` with `remark`)
 * pauses every Overpass request together under one consistent policy.
 */
@Singleton
class OverpassRetryDeadline @Inject constructor(private val clock: OpenHikesClock) {
    /** By [OpenHikesClock.monotonicMillis], so a clock set back never prolongs the wait. */
    private val blockedUntilMillis = AtomicLong(Long.MIN_VALUE)

    fun isCoolingDown(): Boolean = clock.monotonicMillis() < blockedUntilMillis.get()

    /**
     * Records a wait after an explicit quota refusal (`429` or a rate-limit `200` remark).
     * Honors a valid bounded `Retry-After` header when present; otherwise applies
     * [DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS]. Never shortens an existing longer deadline.
     */
    fun recordRateLimit(retryAfterHeader: String? = null) {
        recordWait(
            retryAfterHeader = retryAfterHeader,
            defaultCooldownMillis = DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS
        )
    }

    /**
     * Records a wait after a busy or aborted Overpass response (`503`, `504`, or a timeout/busy/
     * runtime-abort `200` remark). Honors a valid bounded `Retry-After` header when present;
     * otherwise applies the shorter [DEFAULT_BUSY_COOLDOWN_MILLIS]. Never shortens an existing
     * longer deadline.
     */
    fun recordBusy(retryAfterHeader: String? = null) {
        recordWait(
            retryAfterHeader = retryAfterHeader,
            defaultCooldownMillis = DEFAULT_BUSY_COOLDOWN_MILLIS
        )
    }

    private fun recordWait(retryAfterHeader: String?, defaultCooldownMillis: Long) {
        val parsed = RetryAfterParser.parseHeaderDelayMillis(
            headerValue = retryAfterHeader,
            nowEpochMillis = clock.nowEpochMillis()
        )
        val deadline = clock.monotonicMillis() + (parsed ?: defaultCooldownMillis)
        blockedUntilMillis.accumulateAndGet(deadline, ::maxOf)
    }

    companion object {
        const val DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS = 60_000L
        const val DEFAULT_BUSY_COOLDOWN_MILLIS = 15_000L
    }
}
