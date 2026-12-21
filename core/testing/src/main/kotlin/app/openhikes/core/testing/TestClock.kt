package app.openhikes.core.testing

import app.openhikes.core.common.OpenHikesClock
import java.time.Duration
import java.time.Instant

/**
 * Deterministic [OpenHikesClock] for unit and scenario tests.
 */
class TestClock(initialInstant: Instant = DEFAULT_START_INSTANT) : OpenHikesClock {
    constructor(initialEpochMillis: Long) : this(Instant.ofEpochMilli(initialEpochMillis))

    @Volatile
    private var currentInstant: Instant = initialInstant

    @Volatile
    private var currentMonotonicMillis: Long = initialInstant.toEpochMilli()

    @Volatile
    private var currentBootCount: Int = 1

    override fun now(): Instant = currentInstant

    override fun monotonicMillis(): Long = currentMonotonicMillis

    override fun bootCount(): Int = currentBootCount

    /** Sets the wall clock alone, as the hiker or the network does; no time passes. */
    fun set(instant: Instant) {
        currentInstant = instant
    }

    fun advanceBy(duration: Duration) {
        currentInstant = currentInstant.plus(duration)
        currentMonotonicMillis += duration.toMillis()
    }

    fun advanceMonotonicBy(duration: Duration) {
        currentMonotonicMillis += duration.toMillis()
    }

    /** Restarts the device, off for [offFor] of wall-clock time: elapsed realtime starts again from [upFor]. */
    fun reboot(offFor: Duration = Duration.ofMinutes(1), upFor: Duration = Duration.ofSeconds(30)) {
        currentInstant = currentInstant.plus(offFor).plus(upFor)
        currentMonotonicMillis = upFor.toMillis()
        currentBootCount += 1
    }

    companion object {
        val DEFAULT_START_INSTANT: Instant = Instant.parse("2026-06-15T08:00:00Z")
    }
}
