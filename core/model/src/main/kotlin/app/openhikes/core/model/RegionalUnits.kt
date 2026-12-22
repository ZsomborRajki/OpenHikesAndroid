package app.openhikes.core.model

import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/** Regional display units. For example, the UK uses miles, Celsius and millimeters of rain. */
@Serializable
data class RegionalUnits(
    val distance: DistanceUnit = DistanceUnit.METRIC,
    val temperature: TemperatureUnit = TemperatureUnit.CELSIUS,
    val pressure: PressureUnit = PressureUnit.HECTOPASCALS,
    val precipitation: PrecipitationUnit = PrecipitationUnit.MILLIMETERS_PER_HOUR
)

enum class PressureUnit {
    HECTOPASCALS,
    INCHES_OF_MERCURY
}

enum class PrecipitationUnit {
    MILLIMETERS_PER_HOUR,
    INCHES_PER_HOUR
}

/** The badge, the forecast, TalkBack and the widget all round the same converted reading. */
enum class TemperatureUnit {
    CELSIUS,
    FAHRENHEIT;

    fun roundedDegrees(celsius: Double?): Int? {
        if (celsius == null || !celsius.isFinite()) return null
        return when (this) {
            CELSIUS -> celsius
            FAHRENHEIT -> celsius * FAHRENHEIT_SCALE + FAHRENHEIT_OFFSET
        }.roundToInt()
    }
}

private const val FAHRENHEIT_SCALE = 9.0 / 5.0
private const val FAHRENHEIT_OFFSET = 32.0
