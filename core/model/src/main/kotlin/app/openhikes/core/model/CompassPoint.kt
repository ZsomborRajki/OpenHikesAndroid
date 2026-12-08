package app.openhikes.core.model

/**
 * The eight directions the top of a turned map can face, for saying in words what the compass
 * needle shows.
 */
enum class CompassPoint {
    NORTH,
    NORTHEAST,
    EAST,
    SOUTHEAST,
    SOUTH,
    SOUTHWEST,
    WEST,
    NORTHWEST;

    companion object {
        private const val FULL_TURN_DEGREES = 360.0
        private const val POINT_DEGREES = FULL_TURN_DEGREES / 8

        /**
         * The point nearest [bearingDegrees], measured clockwise from north the way a map camera's
         * bearing is. Any angle works, negative or past a full turn.
         */
        fun facing(bearingDegrees: Double): CompassPoint {
            if (!bearingDegrees.isFinite()) return NORTH
            val wrapped = ((bearingDegrees % FULL_TURN_DEGREES) + FULL_TURN_DEGREES) % FULL_TURN_DEGREES
            val index = ((wrapped + POINT_DEGREES / 2) / POINT_DEGREES).toInt() % entries.size
            return entries[index]
        }
    }
}
