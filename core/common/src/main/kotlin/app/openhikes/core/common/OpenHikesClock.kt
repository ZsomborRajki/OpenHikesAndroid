package app.openhikes.core.common

import app.openhikes.core.model.HikeClockMark
import java.time.Instant

/**
 * Injectable time source so domain and recording rules never read wall clocks directly.
 *
 * What a hike under way is timed by is its [HikeClock], never this wall clock itself.
 */
interface OpenHikesClock {
    fun now(): Instant

    fun nowEpochMillis(): Long = now().toEpochMilli()

    fun monotonicMillis(): Long = now().toEpochMilli()

    /** Which start of the device this is; [monotonicMillis] compares only within one. */
    fun bootCount(): Int = 0

    /** This moment, to write beside a hike under way; see [HikeClock.hold]. */
    fun mark(): HikeClockMark = nowEpochMillis().let { now ->
        HikeClockMark(
            epochMillis = now,
            elapsedRealtimeMillis = monotonicMillis(),
            wallEpochMillis = now,
            bootCount = bootCount()
        )
    }
}

/**
 * Production clock reading the system UTC instant and monotonic nano-time. The phone and the watch
 * give it `SystemClock.elapsedRealtime`, the clock Android stamps location fixes and sensor
 * readings with, and Android's own count of the device's starts.
 */
class SystemOpenHikesClock(
    private val monotonicMillisProvider: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
    bootCountProvider: () -> Int = { 0 }
) : OpenHikesClock {
    private val bootCount: Int by lazy(bootCountProvider)

    override fun now(): Instant = Instant.now()

    override fun monotonicMillis(): Long = monotonicMillisProvider()

    override fun bootCount(): Int = bootCount

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
