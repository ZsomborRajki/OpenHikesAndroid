package app.openhikes.widget

import app.openhikes.core.model.DistanceUnit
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
        assertThat(publisher.published).containsExactly("1|en-US|METRIC")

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

        settings.setDistanceUnit(DistanceUnit.IMPERIAL)
        runCurrent()
        publisher.languageTags = "de-DE"
        previews.onConfigurationChanged()
        runCurrent()
        // An update of the app, which may draw the widget differently, with the language unchanged.
        publisher.versionCode = 2
        previews().start()
        runCurrent()

        assertThat(publisher.published).containsExactly(
            "1|en-US|METRIC",
            "1|en-US|IMPERIAL",
            "1|de-DE|IMPERIAL",
            "2|de-DE|IMPERIAL"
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
        assertThat(publisher.published).containsExactly("1|en-US|METRIC")

        publisher.launcherKnowsWidget = false
        publisher.languageTags = "fr-FR"
        previews.onConfigurationChanged()
        runCurrent()
        assertThat(publisher.attempts).isEqualTo(2)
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

        override fun pictureKey(unit: DistanceUnit): String = "$versionCode|$languageTags|${unit.name}"

        override suspend fun publishedKey(): String? = publishedKey

        override suspend fun savePublishedKey(key: String) {
            publishedKey = key
            published += key
        }

        override suspend fun publish(): Boolean {
            attempts += 1
            if (!refuses) hasPicture = true
            return !refuses
        }
    }
}
