package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.PrecipitationUnit
import app.openhikes.core.model.PressureUnit
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.text.Bidi
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WeatherReadingFormatterTest {
    private val words = ResourceFormatterWords(RuntimeEnvironment.getApplication())

    @Test
    fun temperatureNarrowAndSpokenAlwaysAgreeOnSameRoundedIntegerInMetricAndImperial() {
        // 12.4 °C -> 12° / "12 degrees Celsius"; 12.4 °C = 54.32 °F -> 54° / "54 degrees Fahrenheit"
        assertThat(WeatherReadingFormatter.formatTemperatureNarrow(12.4, TemperatureUnit.CELSIUS, Locale.US))
            .isEqualTo("12°")
        assertThat(WeatherReadingFormatter.formatTemperatureSpoken(12.4, TemperatureUnit.CELSIUS, Locale.US))
            .isEqualTo("12 degrees Celsius")
        assertThat(WeatherReadingFormatter.formatTemperatureNarrow(12.4, TemperatureUnit.FAHRENHEIT, Locale.US))
            .isEqualTo("54°")
        assertThat(WeatherReadingFormatter.formatTemperatureSpoken(12.4, TemperatureUnit.FAHRENHEIT, Locale.US))
            .isEqualTo("54 degrees Fahrenheit")
        assertThat(WeatherReadingFormatter.formatTemperatureSpoken(1.0, TemperatureUnit.CELSIUS, Locale.US))
            .isEqualTo("1 degree Celsius")
    }

    @Test
    fun windDirectionBearingAndSpokenSentenceHandleGustPresenceAndAbsence() {
        assertThat(WeatherReadingFormatter.windDirection(0.0, words)).isEqualTo("N")
        assertThat(WeatherReadingFormatter.windDirection(315.0, words)).isEqualTo("NW")
        assertThat(WeatherReadingFormatter.windDirection(359.0, words)).isEqualTo("N")
        assertThat(WeatherReadingFormatter.windDirection(Double.NaN, words)).isNull()
        assertThat(WeatherReadingFormatter.windBearing(315.0, words, Locale.US)).isEqualTo("315° NW")

        val gusting = WeatherWind(speedMetersPerSecond = 3.89, directionDegrees = 315.0, gustMetersPerSecond = 6.11)
        assertThat(WeatherReadingFormatter.formatWindSpoken(gusting, DistanceUnit.METRIC, words, Locale.US))
            .isEqualTo("14 km/h NW, gusting 22 km/h")

        val calm = WeatherWind(speedMetersPerSecond = 2.0, directionDegrees = 90.0, gustMetersPerSecond = null)
        assertThat(WeatherReadingFormatter.formatWindSpoken(calm, DistanceUnit.IMPERIAL, words, Locale.US))
            .isEqualTo("4 mph E")

        val speedOnly = WeatherWind(speedMetersPerSecond = 0.0, directionDegrees = null, gustMetersPerSecond = null)
        assertThat(WeatherReadingFormatter.formatWindSpoken(speedOnly, DistanceUnit.METRIC, words, Locale.US))
            .isEqualTo("0 km/h")

        val gustOnly = WeatherWind(speedMetersPerSecond = null, directionDegrees = null, gustMetersPerSecond = 6.11)
        assertThat(WeatherReadingFormatter.formatWindSpoken(gustOnly, DistanceUnit.METRIC, words, Locale.US))
            .isEqualTo("Gusts 22 km/h")

        assertThat(WeatherReadingFormatter.formatWindSpoken(WeatherWind(), DistanceUnit.METRIC, words, Locale.US))
            .isNull()
        assertThat(WeatherReadingFormatter.formatWindSpoken(null, DistanceUnit.METRIC, words, Locale.US)).isNull()
    }

    @Test
    fun pressureVisibilityPrecipitationUvAndChanceFloorFormatByUnit() {
        assertThat(WeatherReadingFormatter.formatPressure(1013.2, PressureUnit.HECTOPASCALS, Locale.US))
            .isEqualTo("1,013 hPa")
        assertThat(WeatherReadingFormatter.formatPressure(1013.2, PressureUnit.INCHES_OF_MERCURY, Locale.US))
            .isEqualTo("29.92 inHg")
        assertThat(WeatherReadingFormatter.formatVisibility(10_000.0, DistanceUnit.METRIC, Locale.US))
            .isEqualTo("10 km")
        assertThat(WeatherReadingFormatter.formatVisibility(10_000.0, DistanceUnit.IMPERIAL, Locale.US))
            .isEqualTo("6.2 mi")
        assertThat(WeatherReadingFormatter.formatPrecipitation(2.5, PrecipitationUnit.MILLIMETERS_PER_HOUR, Locale.US))
            .isEqualTo("2.5 mm/h")
        assertThat(WeatherReadingFormatter.formatPrecipitation(25.4, PrecipitationUnit.INCHES_PER_HOUR, Locale.US))
            .isEqualTo("1 in/h")
        val moderate = WeatherUvIndex(3, WeatherUvCategory.MODERATE)
        assertThat(WeatherReadingFormatter.formatUvIndex(moderate, words, Locale.US))
            .isEqualTo("3 Moderate")
        assertThat(WeatherReadingFormatter.formatPrecipitationChance(0.04, Locale.US)).isNull()
        assertThat(WeatherReadingFormatter.formatPrecipitationChance(null, Locale.US)).isNull()
        assertThat(WeatherReadingFormatter.formatPrecipitationChance(0.05, Locale.US)).isEqualTo("5%")
        assertThat(WeatherReadingFormatter.formatPressure(null, PressureUnit.HECTOPASCALS, Locale.US)).isEqualTo("—")
        assertThat(WeatherReadingFormatter.formatVisibility(null, DistanceUnit.METRIC, Locale.US)).isEqualTo("—")
        assertThat(WeatherReadingFormatter.formatPrecipitation(null, PrecipitationUnit.MILLIMETERS_PER_HOUR, Locale.US))
            .isEqualTo("—")
        assertThat(WeatherReadingFormatter.formatPercentage(null, Locale.US)).isEqualTo("—")
    }

    @Test
    fun remainingLightFloorsDownToWholeMinutesAndAgeUsesAtMostTwoUnits() {
        // 39 min 30 sec (2,370 s) must floor to "39 min", never round up to "40 min".
        assertThat(WeatherReadingFormatter.formatRemainingLight(2_370L, Locale.US)).isEqualTo("39 min")
        assertThat(WeatherReadingFormatter.formatRemainingLight(2L * 3_600L + 40L * 60L + 59L, Locale.US))
            .isEqualTo("2 hr 40 min")
        assertThat(WeatherReadingFormatter.formatRemainingLight(3_600L, Locale.US)).isEqualTo("1 hr")

        assertThat(WeatherReadingFormatter.formatAge(42L, Locale.US)).isEqualTo("42 seconds")
        assertThat(WeatherReadingFormatter.formatAge(900L, Locale.US)).isEqualTo("15 minutes")
        assertThat(WeatherReadingFormatter.formatAge(2L * 3_600L + 10L * 60L + 30L, Locale.US))
            .isEqualTo("2 hours, 10 minutes")
    }

    /**
     * A right-to-left paragraph (a right-to-left language, or Android's forced right-to-left
     * layout) draws every reading in the order it is written, in every shipped language, below zero
     * as above it, and keeps the locale's own minus sign.
     */
    @Test
    fun aNarrowTemperatureReadsInItsOwnOrderInARightToLeftLayoutInEveryShippedLanguage() {
        val readings = listOf(-30.0, -12.0, -0.6, 0.0, 12.0, 40.0).flatMap { celsius ->
            TemperatureUnit.entries.map { unit -> celsius to unit }
        }
        for (language in LocaleUnits.SHIPPED_LANGUAGES) {
            val locale = Locale.forLanguageTag(language)
            for ((celsius, unit) in readings) {
                val narrow = WeatherReadingFormatter.formatTemperatureNarrow(celsius, unit, locale)
                val written = narrow.filterNot { it in DIRECTIONAL_ISOLATES }
                assertWithMessage("$language, $celsius °C in $unit: $narrow")
                    .that(drawnRightToLeft(narrow))
                    .isEqualTo(written)
                val rounded = checkNotNull(unit.roundedDegrees(celsius))
                val number = LocaleUnits.of(locale).integer.format(rounded.toLong()).toString()
                // The locale's own figure and sign, only set apart, and nothing added at or above zero.
                assertThat(written).isEqualTo("$number°")
                assertThat(narrow != written).isEqualTo(rounded < 0)
            }
        }
        // Croatian writes a true minus sign, and keeps it.
        val croatian = Locale.forLanguageTag("hr")
        assertThat(WeatherReadingFormatter.formatTemperatureNarrow(-12.0, TemperatureUnit.CELSIUS, croatian))
            .isEqualTo("\u2066\u221212°\u2069")
        // What the isolate prevents: the sign drawn after the figure.
        assertThat(drawnRightToLeft("-12°")).isEqualTo("12°-")
    }

    @Test
    fun forecastClockUsesForecastTimeZoneRatherThanReaderTimeZone() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val berlin = ZoneId.of("Europe/Berlin")
        // Friday 00:00 in Tokyo is Thursday 17:00 in Berlin.
        val tokyoFridayStart = ZonedDateTime.of(2025, 6, 20, 0, 0, 0, 0, tokyo).toInstant().toEpochMilli()
        val clock = WeatherForecastClock(forecastZoneId = tokyo, locale = Locale.US, readerZoneId = berlin)

        assertThat(clock.formatWeekday(tokyoFridayStart, isToday = false)).isEqualTo("Fri")
        assertThat(clock.formatSpokenWeekday(tokyoFridayStart, isToday = false)).isEqualTo("Friday")
        assertThat(clock.formatWeekday(tokyoFridayStart, isToday = true)).isEqualTo("Today")
    }

    @Test
    @Config(qualifiers = "de")
    fun wordsCompassPointsAndUnitsFollowTheAppLanguage() {
        val german = Locale.GERMANY
        val germanWords = ResourceFormatterWords(RuntimeEnvironment.getApplication())
        assertThat(WeatherReadingFormatter.windDirection(90.0, germanWords)).isEqualTo("O")
        val gusting = WeatherWind(speedMetersPerSecond = 3.89, directionDegrees = 67.5, gustMetersPerSecond = 6.11)
        assertThat(WeatherReadingFormatter.formatWindSpoken(gusting, DistanceUnit.METRIC, germanWords, german))
            .isEqualTo("14 km/h ONO, Böen bis 22 km/h")
        assertThat(
            WeatherReadingFormatter.formatUvIndex(WeatherUvIndex(8, WeatherUvCategory.VERY_HIGH), germanWords, german)
        ).isEqualTo("8 Sehr hoch")
        assertThat(WeatherReadingFormatter.formatTemperatureSpoken(12.4, TemperatureUnit.CELSIUS, german))
            .isEqualTo("12 Grad Celsius")
        assertThat(WeatherReadingFormatter.formatAge(2L * 3_600L + 10L * 60L, german))
            .isEqualTo("2 Stunden, 10 Minuten")

        val russian = Locale.forLanguageTag("ru")
        assertThat(WeatherReadingFormatter.formatRemainingLight(2L * 3_600L + 40L * 60L, russian))
            .isEqualTo("2 ч 40 мин")
        assertThat(WeatherReadingFormatter.windSpeedParts(3.89, DistanceUnit.METRIC, russian))
            .isEqualTo(WindSpeedParts(figure = "14", unit = "км/ч"))
    }

    /** [text] in the order a right-to-left paragraph draws it, left to right, without its isolates. */
    private fun drawnRightToLeft(text: String): String {
        val bidi = Bidi(text, Bidi.DIRECTION_RIGHT_TO_LEFT)
        val levels = ByteArray(text.length) { bidi.getLevelAt(it).toByte() }
        val chars: Array<Any> = text.toList().toTypedArray()
        Bidi.reorderVisually(levels, 0, chars, 0, text.length)
        return chars.map { it as Char }.filterNot { it in DIRECTIONAL_ISOLATES }.joinToString(separator = "")
    }

    private companion object {
        val DIRECTIONAL_ISOLATES = '\u2066'..'\u2069'
    }
}
