package app.openhikes.core.model

import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/** Android's two independent preferences. For example, the UK uses miles and Celsius. */
@Serializable
data class RegionalUnits(
    val distance: DistanceUnit = DistanceUnit.METRIC,
    val temperature: TemperatureUnit = TemperatureUnit.CELSIUS
)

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
