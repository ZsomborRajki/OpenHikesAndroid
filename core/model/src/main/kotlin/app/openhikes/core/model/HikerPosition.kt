package app.openhikes.core.model

import kotlin.math.abs

/**
 * Where the hiker is standing right now, for the map's live location dot.
 *
 * Unlike a recorded [LocationFix] this is display-only: it never enters a track, so it may come
 * from a coarse provider and carries only what the dot draws.
 *
 * @property accuracyMeters horizontal error radius, or `null` when the provider reports none.
 * @property headingDegrees direction the hiker faces or travels, clockwise from true north in
 *   `[0, 360)`, or `null` when neither a compass nor a trusted course is available.
 */
data class HikerPosition(
    val coordinate: GeoCoordinate,
    val accuracyMeters: Double? = null,
    val headingDegrees: Double? = null
) {
    companion object {
        private const val FULL_TURN_DEGREES = 360.0
        private const val HALF_TURN_DEGREES = 180.0

        /**
         * Wraps any finite angle into `[0, 360)`; non-finite input yields `null`.
         */
        fun normalizeHeading(degrees: Double): Double? {
            if (!degrees.isFinite()) return null
            val wrapped = degrees % FULL_TURN_DEGREES
            return if (wrapped < 0.0) wrapped + FULL_TURN_DEGREES else wrapped
        }

        /**
         * Smallest absolute turn between two headings, in `[0, 180]`.
         */
        fun headingDelta(first: Double, second: Double): Double {
            val raw = abs(first - second) % FULL_TURN_DEGREES
            return if (raw > HALF_TURN_DEGREES) FULL_TURN_DEGREES - raw else raw
        }
    }
}
