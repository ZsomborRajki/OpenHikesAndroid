package app.openhikes.widget

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrailStatsWidgetPreviewsTest {
    private val publisher = FakePicturePublisher()
    private val settings = FakeUserSettingsRepository()

    @Test
    fun aLauncherWithNoPictureGetsOneAtStartAndTheSamePictureIsNotPublishedTwice() = runTest {
        val previews = previews()

        previews.start()
        runCurrent()
        assertThat(publisher.published).containsExactly("1|en-US|METRIC|CELSIUS")

        // The next start of the app, with the launcher holding the picture just published.
        previews().start()
        runCurrent()
        previews.onConfigurationChanged()
        runCurrent()
        assertThat(publisher.published).hasSize(1)
    }

    @Test
    fun aChangeOfUnitsLanguageOrBuildPublishesThePictureAgain() = runTest {
        val previews = previews()
        previews.start()
        runCurrent()

        settings.changeRegionalUnits(RegionalUnits(distance = DistanceUnit.IMPERIAL))
        runCurrent()
        settings.changeRegionalUnits(RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.FAHRENHEIT))
        runCurrent()
        publisher.languageTags = "de-DE"
        previews.onConfigurationChanged()
        runCurrent()
        // An update of the app, which may draw the widget differently, with the language unchanged.
        publisher.versionCode = 2
        previews().start()
        runCurrent()

        assertThat(publisher.published).containsExactly(
            "1|en-US|METRIC|CELSIUS",
            "1|en-US|IMPERIAL|CELSIUS",
            "1|en-US|IMPERIAL|FAHRENHEIT",
            "1|de-DE|IMPERIAL|FAHRENHEIT",
            "2|de-DE|IMPERIAL|FAHRENHEIT"
        ).inOrder()
    }

    @Test
    fun aRefusedPublishIsTriedAgainAtTheNextChangeAndNoLauncherMeansNoTry() = runTest {
        publisher.refuses = true
        val previews = previews()
        previews.start()
        runCurrent()
        assertThat(publisher.attempts).isEqualTo(1)
        assertThat(publisher.publishedKey).isNull()

        publisher.refuses = false
        previews.onConfigurationChanged()
        runCurrent()
        assertThat(publisher.published).containsExactly("1|en-US|METRIC|CELSIUS")

        publisher.launcherKnowsWidget = false
        publisher.languageTags = "fr-FR"
        previews.onConfigurationChanged()
        runCurrent()
        assertThat(publisher.attempts).isEqualTo(2)
    }

    @Test
    fun theJobHoldingThePictureIsKeptWaitingFromStartAndPutsALostPictureBack() = runTest {
        val previews = previews()
        previews.start()
        runCurrent()
        assertThat(publisher.holds).isEqualTo(1)
        assertThat(publisher.published).containsExactly("1|en-US|METRIC|CELSIUS")

        // The daily check with the picture in place publishes nothing.
        previews.refresh()
        assertThat(publisher.attempts).isEqualTo(1)

        // Android dropped the picture (an update of the app); the check puts it back.
        publisher.losePicture()
        previews.refresh()
        assertThat(publisher.attempts).isEqualTo(2)

        // A check in a process started for the job alone, before the start's collector read the unit.
        publisher.losePicture()
        previews().refresh()
        assertThat(publisher.attempts).isEqualTo(3)
    }

    private fun TestScope.previews() = TrailStatsWidgetPreviews(
        publisher = publisher,
        userSettingsRepository = settings,
        applicationScope = backgroundScope,
        ioDispatcher = StandardTestDispatcher(testScheduler)
    )

    /** A launcher that keeps the last picture it took, and the note of what that picture was. */
    private class FakePicturePublisher : TrailStatsWidgetPreviews.PicturePublisher {
        var versionCode = 1
        var languageTags = "en-US"
        var refuses = false
        var launcherKnowsWidget = true
        var publishedKey: String? = null
        var attempts = 0
        val published = mutableListOf<String>()
        private var hasPicture = false

        override fun launcherHasPicture(): Boolean? = hasPicture.takeIf { launcherKnowsWidget }

        override fun pictureKey(units: RegionalUnits): String =
            "$versionCode|$languageTags|${units.distance.name}|${units.temperature.name}"

        override suspend fun publishedKey(): String? = publishedKey

        override suspend fun savePublishedKey(key: String) {
            publishedKey = key
            published += key
        }

        var holds = 0

        override suspend fun publish(): Boolean {
            attempts += 1
            if (!refuses) hasPicture = true
            return !refuses
        }

        override fun holdPicture() {
            holds += 1
        }

        fun losePicture() {
            hasPicture = false
        }
    }
}
