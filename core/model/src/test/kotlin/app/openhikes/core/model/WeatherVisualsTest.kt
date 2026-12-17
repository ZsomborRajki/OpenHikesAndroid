package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.pow
import org.junit.Test

class WeatherVisualsTest {
    @Test
    fun temperatureSpanEnforcesMinimumWidthAndClampsOutOfRangeValues() {
        val flat = WeatherTemperatureSpan.create(10.0, 10.0)
        assertThat(flat.upperCelsius - flat.lowerCelsius).isWithin(1e-6).of(WeatherTemperatureSpan.NARROWEST)
        assertThat(flat.fraction(10.0)).isWithin(1e-6).of(0.5)
        assertThat(flat.fraction(-50.0)).isWithin(1e-6).of(0.0)
        assertThat(flat.fraction(80.0)).isWithin(1e-6).of(1.0)

        val stops = WeatherTemperatureColor.stops(WeatherTemperatureSpan.create(4.0, 20.0))
        assertThat(stops.first().location).isWithin(1e-6).of(0.0)
        assertThat(stops.last().location).isWithin(1e-6).of(1.0)
        assertThat(stops.size).isGreaterThan(2)
    }

    @Test
    fun sunPathComputesNoonHorizonAndDaylightStatus() {
        val sunrise = 6L * 3_600_000L
        val sunset = 20L * 3_600_000L
        val path = WeatherSunPath.create(sunrise, sunset)!!

        assertThat(path.noonEpochMillis).isEqualTo(13L * 3_600_000L)
        assertThat(path.height(path.noonEpochMillis)).isWithin(1e-6).of(1.0)
        assertThat(path.height(sunrise)).isWithin(1e-6).of(path.horizon)
        assertThat(path.height(sunset)).isWithin(1e-6).of(path.horizon)
        assertThat(path.isUp(sunrise)).isTrue()
        assertThat(path.isUp(sunset)).isFalse()
        assertThat(WeatherSunPath.create(sunset, sunrise)).isNull()
    }

    @Test
    fun unknownIconUsesNeutralUnknownSkyBackdrop() {
        val snapshot = WeatherSnapshot(
            icon = null,
            temperatureCelsius = 12.4,
            conditionCode = null,
            isDaylight = null,
            capturedAtEpochMillis = 1_750_000_000_000L,
            conditions = WeatherConditions()
        )
        assertThat(WeatherSky.fromSnapshot(snapshot, asOfEpochMillis = 1_750_000_000_000L))
            .isEqualTo(WeatherSky.Unknown)
    }

    @Test
    fun everyWeatherSkyBackdropAndPanelMeetsWcagContrastForText() {
        val white = WeatherTint(1.0, 1.0, 1.0)
        val rainCyan = WeatherTint.fromHex(WeatherSky.RAIN_CHANCE_TINT_HEX)!!

        for (cover in WeatherSkyCover.entries) {
            for (isDay in listOf(true, false)) {
                val sky = WeatherSky(cover, isDay)
                val zenith = WeatherTint.fromHex(sky.backdrop.zenithHex)!!
                val horizon = WeatherTint.fromHex(sky.backdrop.horizonHex)!!
                val panelTint = WeatherTint.fromHex(sky.panel.tintHex)!!

                // White body text on bare sky must exceed WCAG AA (4.5:1) at both zenith and horizon.
                assertThat(contrastRatio(white, zenith)).isAtLeast(4.5)
                assertThat(contrastRatio(white, horizon)).isAtLeast(4.5)

                // Composite panel surface over both ends of the sky gradient.
                for (bg in listOf(zenith, horizon)) {
                    val panelBg = bg.mixed(panelTint, sky.panel.opacity)
                    val quietText = panelBg.mixed(white, WeatherSky.QUIET_TEXT_OPACITY)
                    assertThat(contrastRatio(white, panelBg)).isAtLeast(4.5)
                    assertThat(contrastRatio(quietText, panelBg)).isAtLeast(4.5)
                    assertThat(contrastRatio(rainCyan, panelBg)).isAtLeast(4.5)
                }
            }
        }
    }

    private fun contrastRatio(foreground: WeatherTint, background: WeatherTint): Double {
        val l1 = relativeLuminance(foreground)
        val l2 = relativeLuminance(background)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(tint: WeatherTint): Double {
        fun linear(c: Double): Double = if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linear(tint.red) + 0.7152 * linear(tint.green) + 0.0722 * linear(tint.blue)
    }
}
