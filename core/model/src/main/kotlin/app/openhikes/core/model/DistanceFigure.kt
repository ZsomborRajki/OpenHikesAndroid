package app.openhikes.core.model

/** The value and precision the phone and watch use for a distance, drawn or spoken. */
@ConsistentCopyVisibility
data class DistanceFigure private constructor(val value: Double, val length: Length, val fractionDigits: Int) {
    enum class Length { METERS, KILOMETERS, FEET, MILES }

    companion object {
        private const val METERS_PER_KILOMETER = 1_000.0
        private const val METERS_PER_MILE = 1_609.344
        private const val FEET_PER_METER = 3.280839895
        private const val SHORT_DISTANCE_FEET_THRESHOLD = 528.0
        private const val WHOLE_MAJOR_UNIT_THRESHOLD = 100.0

        fun from(meters: Double, unit: DistanceUnit): DistanceFigure {
            val safeMeters = meters.coerceAtLeast(0.0)
            return when (unit) {
                DistanceUnit.METRIC -> if (safeMeters >= METERS_PER_KILOMETER) {
                    major(safeMeters / METERS_PER_KILOMETER, Length.KILOMETERS)
                } else {
                    DistanceFigure(safeMeters, Length.METERS, 0)
                }

                DistanceUnit.IMPERIAL -> {
                    val feet = safeMeters * FEET_PER_METER
                    if (feet < SHORT_DISTANCE_FEET_THRESHOLD) {
                        DistanceFigure(feet, Length.FEET, 0)
                    } else {
                        major(safeMeters / METERS_PER_MILE, Length.MILES)
                    }
                }
            }
        }

        private fun major(value: Double, length: Length): DistanceFigure =
            DistanceFigure(value, length, if (value >= WHOLE_MAJOR_UNIT_THRESHOLD) 0 else 1)
    }
}
