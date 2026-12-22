package app.openhikes.core.data

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.PrecipitationUnit
import app.openhikes.core.model.PressureUnit
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TemperatureUnit
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.Locale
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36])
class RegionalUnitsSourceTest {
    private val usUnits = RegionalUnits(
        distance = DistanceUnit.IMPERIAL,
        temperature = TemperatureUnit.FAHRENHEIT,
        pressure = PressureUnit.INCHES_OF_MERCURY,
        precipitation = PrecipitationUnit.INCHES_PER_HOUR
    )

    @Test
    @Config(qualifiers = "en-rUS")
    fun aRunningObserverFollowsThePhoneRegionEvenWithADifferentAppLanguage() = runTest {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val germanApp = app.createConfigurationContext(Configuration().apply { setLocale(Locale.GERMANY) })
        val source = RegionalUnitsSource(germanApp, backgroundScope, StandardTestDispatcher(testScheduler))

        source.changes.test {
            assertThat(awaitItem()).isEqualTo(usUnits)

            RuntimeEnvironment.setQualifiers("en-rGB")
            app.sendBroadcast(Intent(Intent.ACTION_LOCALE_CHANGED))
            ShadowLooper.idleMainLooper()
            assertThat(awaitItem()).isEqualTo(RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.CELSIUS))

            RuntimeEnvironment.setQualifiers("en-rCA")
            app.sendBroadcast(Intent(Intent.ACTION_LOCALE_CHANGED))
            ShadowLooper.idleMainLooper()
            assertThat(awaitItem()).isEqualTo(RegionalUnits(DistanceUnit.METRIC, TemperatureUnit.CELSIUS))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun roadDistanceFollowsRegionIndependentlyOfLanguage() {
        assertUnit("en-US", DistanceUnit.IMPERIAL)
        assertUnit("es-US", DistanceUnit.IMPERIAL)
        assertUnit("en-GB", DistanceUnit.IMPERIAL)
        assertUnit("en-CA", DistanceUnit.METRIC)
        assertUnit("en-AU", DistanceUnit.METRIC)
        assertUnit("hu-HU", DistanceUnit.METRIC)
        assertUnit("en-LR", DistanceUnit.METRIC)
        assertUnit("my-MM", DistanceUnit.METRIC)
    }

    @Test
    fun anExplicitMeasurementOrRegionPreferenceWinsOverTheDefault() {
        assertUnit("en-US-u-ms-metric", DistanceUnit.METRIC)
        assertUnit("en-GB-u-ms-metric", DistanceUnit.METRIC)
        assertUnit("de-DE-u-ms-ussystem", DistanceUnit.IMPERIAL)
        assertUnit("fr-FR-u-ms-uksystem", DistanceUnit.IMPERIAL)
        assertUnit("en-US-u-rg-dezzzz", DistanceUnit.METRIC)
        assertUnit("fr-FR-u-rg-uszzzz", DistanceUnit.IMPERIAL)
    }

    @Test
    fun temperatureCanDifferFromRoadUnits() {
        assertWithMessage("United Kingdom").that(regionalUnits(Locale.UK))
            .isEqualTo(RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.CELSIUS))
        assertWithMessage("United States").that(regionalUnits(Locale.US))
            .isEqualTo(usUnits)
        assertWithMessage("Fahrenheit in Germany").that(regionalUnits(Locale.forLanguageTag("de-DE-u-mu-fahrenhe")))
            .isEqualTo(RegionalUnits(DistanceUnit.METRIC, TemperatureUnit.FAHRENHEIT))
        assertWithMessage("Celsius with miles").that(regionalUnits(Locale.forLanguageTag("en-US-u-mu-celsius")))
            .isEqualTo(usUnits.copy(temperature = TemperatureUnit.CELSIUS))
    }

    @Test
    fun barometricPressureAndRainfallFollowRegionIndependentlyOfRoadMiles() {
        assertThat(regionalUnits(Locale.forLanguageTag("fr-FR-u-rg-gbzzzz")))
            .isEqualTo(RegionalUnits(distance = DistanceUnit.IMPERIAL))
        assertThat(regionalUnits(Locale.forLanguageTag("fr-FR-u-rg-uszzzz"))).isEqualTo(usUnits)
    }

    private fun assertUnit(tag: String, expected: DistanceUnit) {
        assertWithMessage(tag).that(regionalUnits(Locale.forLanguageTag(tag)).distance).isEqualTo(expected)
    }
}
