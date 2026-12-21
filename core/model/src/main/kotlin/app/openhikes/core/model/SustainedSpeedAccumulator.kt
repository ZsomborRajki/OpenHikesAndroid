package app.openhikes.core.model

import kotlin.math.max
import kotlin.math.min

/**
 * Measures each window end to end so zigzags from GPS noise do not add to its speed. A single fix
 * can be an endpoint of two adjacent windows, so the slowest of three must support the result.
 */
internal class SustainedSpeedAccumulator {
    private data class Sample(
        val timestampMillis: Long,
        val coordinate: GeoCoordinate,
        val windowSpeed: Double?,
        val pairSpeed: Double?
    )

    // Keep only the last window's fixes. Each fix caches the results of one and two windows
    // ending there, so they are available when it anchors the next window.
    private val window = ArrayDeque<Sample>()
    private var fastest = 0.0

    val metersPerSecond: Double?
        get() = fastest.takeIf { it > 0.0 }

    fun record(point: RouteCoordinate) {
        // These flags describe the incoming leg. The point can still anchor the next measured leg.
        if (point.isPauseBoundary || point.isInferred) window.clear()

        val timestamp = point.timestampEpochMillis ?: return
        val coordinate = point.coordinate
        val latest = window.lastOrNull()
        if (latest != null) {
            if (timestamp <= latest.timestampMillis) return
            val seconds = elapsedMillis(latest.timestampMillis, timestamp).toDouble() / MILLIS_PER_SECOND
            val meters = RouteGeometry.distanceMeters(latest.coordinate, coordinate)
            // A fast leg can be hidden by a turn inside a window. Apply the ceiling to each leg.
            if (meters > MovementThresholds.MAXIMUM_ON_FOOT_SPEED_MPS * seconds) window.clear()
        }

        trim(timestamp)
        val anchor = window.firstOrNull()
        val speed = anchor?.let { windowSpeed(it, timestamp, coordinate) }
        val pairSpeed = anchor?.windowSpeed?.let { before -> speed?.let { min(before, it) } }
        val priorPair = anchor?.pairSpeed
        if (speed != null && priorPair != null) fastest = max(fastest, min(speed, priorPair))
        window.addLast(Sample(timestamp, coordinate, speed, pairSpeed))
    }

    private fun trim(timestamp: Long) {
        // Keep the latest fix at least a full interval behind this one.
        while (window.size > 1 && elapsedMillis(window[1].timestampMillis, timestamp) >= WINDOW_MILLIS) {
            window.removeFirst()
        }
    }

    private fun windowSpeed(anchor: Sample, timestamp: Long, coordinate: GeoCoordinate): Double? {
        val span = elapsedMillis(anchor.timestampMillis, timestamp)
        if (span < WINDOW_MILLIS) return null
        return RouteGeometry.distanceMeters(anchor.coordinate, coordinate) / (span.toDouble() / MILLIS_PER_SECOND)
    }

    // Ordered timestamps have a nonnegative difference that can exceed Long.MAX_VALUE.
    private fun elapsedMillis(start: Long, end: Long): ULong = (end - start).toULong()

    private companion object {
        const val WINDOW_MILLIS = 30_000uL
        const val MILLIS_PER_SECOND = 1_000.0
    }
}
