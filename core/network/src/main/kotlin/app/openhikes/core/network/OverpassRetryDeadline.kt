package app.openhikes.core.network

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.RetryAfterParser
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Process-wide cooldown shared by all Overpass callers (places and curated trails) so a `429` or
 * `504` from `overpass-api.de` pauses every Overpass request together.
 */
@Singleton
class OverpassRetryDeadline @Inject constructor(private val clock: OpenHikesClock) {
    private val blockedUntilEpochMillis = AtomicLong(0L)

    fun isCoolingDown(): Boolean = clock.nowEpochMillis() < blockedUntilEpochMillis.get()

    fun recordRateLimit(retryAfterHeader: String? = null, statusCode: Int = RetryAfterParser.HTTP_TOO_MANY_REQUESTS) {
        val now = clock.nowEpochMillis()
        val parsed = RetryAfterParser.parseDelayMillis(
            statusCode = statusCode,
            headerValue = retryAfterHeader,
            nowEpochMillis = now
        )
        val deadline = now + (parsed ?: DEFAULT_COOLDOWN_MILLIS)
        blockedUntilEpochMillis.accumulateAndGet(deadline, ::maxOf)
    }

    companion object {
        private const val DEFAULT_COOLDOWN_MILLIS = 60_000L
    }
}
