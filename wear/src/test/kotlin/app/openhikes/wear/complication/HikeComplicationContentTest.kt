package app.openhikes.wear.complication

import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchGlance
import app.openhikes.core.model.WatchGlancePhase
import app.openhikes.wear.R
import app.openhikes.wear.ui.MainActivity
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class HikeComplicationContentTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val resources: Resources = context.resources

    private fun recording(isOnPhone: Boolean, phase: WatchGlancePhase, meters: Double = 5_430.0) =
        WatchGlance.Recording(
            isOnPhone = isOnPhone,
            phase = phase,
            elapsedMillis = 3_900_000L,
            distanceMeters = meters,
            distanceUnit = DistanceUnit.METRIC,
            validForMillis = 1L
        )

    @Test
    fun nothingUnderWayIsAWayIntoTheApp() {
        assertThat(HikeComplicationContent.from(resources, WatchGlance.Idle)).isEqualTo(
            HikeComplicationContent(
                icon = R.drawable.ic_complication_hike_24,
                short = "Hike",
                title = "OpenHikes",
                text = "Tap to record a hike",
                spoken = "OpenHikes",
                opens = null
            )
        )
    }

    @Test
    fun theWatchsHikeShowsItsDistanceAndState() {
        val running = HikeComplicationContent.from(resources, recording(false, WatchGlancePhase.RECORDING))
        assertThat(running).isEqualTo(
            HikeComplicationContent(
                icon = R.drawable.ic_complication_recording_24,
                short = "5.4\u00A0km",
                title = "On watch",
                text = "5.4\u00A0km",
                spoken = "Recording on this watch, 5.4 kilometers",
                opens = MainActivity.EXTRA_OPEN_RECORD,
                clock = HikeComplicationContent.Clock(3_900_000L, isRunning = true)
            )
        )

        val paused = HikeComplicationContent.from(resources, recording(false, WatchGlancePhase.PAUSED))
        assertThat(paused).isEqualTo(
            running.copy(
                icon = R.drawable.ic_complication_paused_24,
                title = "Watch paused",
                spoken = "Paused on this watch, 5.4 kilometers",
                clock = HikeComplicationContent.Clock(3_900_000L, isRunning = false)
            )
        )

        val autoPaused = HikeComplicationContent.from(resources, recording(false, WatchGlancePhase.AUTO_PAUSED))
        assertThat(autoPaused)
            .isEqualTo(paused.copy(title = "Auto-paused", spoken = "Auto-paused, On this watch, 5.4 kilometers"))
    }

    @Test
    fun thePhonesHikeSaysItIsThePhonesAndOpensItsScreen() {
        val running = HikeComplicationContent.from(resources, recording(true, WatchGlancePhase.RECORDING))
        assertThat(running.title).isEqualTo("On phone")
        assertThat(running.spoken).isEqualTo("Recording on your phone, 5.4 kilometers")
        assertThat(running.opens).isEqualTo(MainActivity.EXTRA_OPEN_PHONE)

        val paused = HikeComplicationContent.from(resources, recording(true, WatchGlancePhase.PAUSED))
        assertThat(paused.title).isEqualTo("Phone paused")
        assertThat(paused.spoken).isEqualTo("Paused on your phone, 5.4 kilometers")
        assertThat(paused.icon).isEqualTo(R.drawable.ic_complication_paused_24)
    }

    @Test
    fun aFollowedTrailShowsWhatIsLeftAndHowMuchIsWalked() {
        assertThat(
            HikeComplicationContent.from(resources, WatchGlance.Following("hike-1", 3_200.0, 0.45, DistanceUnit.METRIC))
        ).isEqualTo(
            HikeComplicationContent(
                icon = R.drawable.ic_complication_following_24,
                short = "3.2\u00A0km",
                title = "Following",
                text = "3.2\u00A0km left · 45%",
                spoken = "Following, 3.2 kilometers left, 45% of the trail walked",
                opens = MainActivity.EXTRA_OPEN_FOLLOW,
                percentWalked = 45f
            )
        )
    }

    @Test
    fun aHikeThatWaitsSaysWhyAndOpensTheScreenThatSettlesIt() {
        val interrupted = HikeComplicationContent.from(resources, WatchGlance.Waiting(false, 5_430.0))
        assertThat(interrupted).isEqualTo(
            HikeComplicationContent(
                icon = R.drawable.ic_complication_waiting_24,
                short = "5.4\u00A0km",
                title = "OpenHikes",
                text = "Hike interrupted",
                spoken = "OpenHikes, Hike interrupted, 5.4 kilometers",
                opens = MainActivity.EXTRA_OPEN_RECORD
            )
        )
        assertThat(HikeComplicationContent.from(resources, WatchGlance.Waiting(true, 5_430.0)).text)
            .isEqualTo("Hike not saved")

        val unreadable = HikeComplicationContent.from(resources, WatchGlance.Waiting(isUnsaved = false))
        assertThat(unreadable.short).isEqualTo("Hike")
        assertThat(unreadable.spoken).isEqualTo("OpenHikes, Hike interrupted")
    }

    /** Short text has room for seven characters, whatever the language calls a kilometer. */
    @Test
    fun theShortTextFitsInEveryLanguageAtEveryDistance() {
        for (tag in LANGUAGES) {
            val resources = resources(tag)
            val glances = listOf(WatchGlance.Idle, WatchGlance.Waiting(isUnsaved = false)) +
                METERS.flatMap { meters ->
                    DistanceUnit.entries.flatMap { unit ->
                        listOf(
                            recording(false, WatchGlancePhase.RECORDING, meters).copy(distanceUnit = unit),
                            WatchGlance.Following("hike-1", meters, 0.5, unit)
                        )
                    }
                }
            for (glance in glances) {
                val short = HikeComplicationContent.from(resources, glance).short
                assertWithMessage("$tag: “$short” for $glance").that(short.length).isIn(1..7)
            }
        }
    }

    @Test
    fun aLongUnitCostsADistanceItsDecimalNotItsUnit() {
        val greek = resources("el")
        fun short(meters: Double) =
            HikeComplicationContent.from(greek, recording(false, WatchGlancePhase.RECORDING, meters)).short

        assertThat(short(5_430.0)).isEqualTo("5,4\u00A0χλμ")
        assertThat(short(54_300.0)).isEqualTo("54\u00A0χλμ")
        assertThat(short(1_234_000.0)).isEqualTo("1234χλμ")
    }

    private fun resources(tag: String): Resources {
        val configuration = Configuration(resources.configuration)
        configuration.setLocales(LocaleList(Locale.forLanguageTag(tag)))
        return context.createConfigurationContext(configuration).resources
    }

    private companion object {
        val METERS = listOf(0.0, 160.0, 999.0, 9_940.0, 54_300.0, 99_900.0, 123_000.0, 1_234_000.0)
        val LANGUAGES = listOf(
            "en", "cs", "de", "el", "es", "fr", "hr", "hu", "it", "ja",
            "nl", "pl", "pt-BR", "pt-PT", "ro", "ru", "sv", "tr", "uk"
        )
    }
}
