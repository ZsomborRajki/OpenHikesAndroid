package app.openhikes.wear.complication

import android.app.Application
import android.app.PendingIntent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.TimeRange
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchGlance
import app.openhikes.core.model.WatchGlancePhase
import app.openhikes.wear.ui.MainActivity
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Instant
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class HikeComplicationDataTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val builder = HikeComplicationData(context)

    private val recording = WatchGlance.Recording(
        isOnPhone = false,
        phase = WatchGlancePhase.RECORDING,
        elapsedMillis = 65 * MINUTE + 59_000L,
        distanceMeters = 5_430.0,
        distanceUnit = DistanceUnit.METRIC,
        validForMillis = 30 * MINUTE
    )
    private val paused = recording.copy(phase = WatchGlancePhase.PAUSED)
    private val following = WatchGlance.Following("hike-1", 3_200.0, 0.45, DistanceUnit.METRIC)
    private val waiting = WatchGlance.Waiting(isUnsaved = false, distanceMeters = 5_430.0)

    private fun shown(type: ComplicationType, glance: WatchGlance, at: Instant = NOW): ComplicationData {
        val timeline = builder.timeline(type, glance, NOW)
        return timeline.timelineEntries
            .filter { at >= it.validity.start && at < it.validity.end }
            .map { it.complicationData }
            .singleOrNull() ?: timeline.defaultComplicationData
    }

    private fun ComplicationText?.at(instant: Instant): String =
        checkNotNull(this).getTextAt(context.resources, instant).toString()

    @Test
    fun aRecordingHikesClockIsCountedByTheFaceInWholeMinutesOver() {
        val data = shown(ComplicationType.LONG_TEXT, recording) as LongTextComplicationData

        assertThat(data.title.at(NOW)).isEqualTo("On watch")
        assertThat(data.text.at(NOW)).isEqualTo("5.4\u00A0km · 1:05")
        assertThat(data.text.at(NOW.plusMillis(1_000L))).isEqualTo("5.4\u00A0km · 1:06")
        assertThat(data.text.at(NOW.plusMillis(20 * MINUTE))).isEqualTo("5.4\u00A0km · 1:25")
        assertThat(data.contentDescription.at(NOW))
            .isEqualTo("Recording on this watch, 5.4 kilometers, Time hiking 1:05")
    }

    @Test
    fun aHikeJustBegunHasNoMinutesYet() {
        val data = shown(ComplicationType.LONG_TEXT, recording.copy(elapsedMillis = 0L)) as LongTextComplicationData

        assertThat(data.text.at(NOW)).isEqualTo("5.4\u00A0km · 0:00")
    }

    @Test
    fun aWatchWhoseClockIsNotSetYetStillShowsTheHike() {
        val timeline = builder.timeline(ComplicationType.LONG_TEXT, recording, Instant.EPOCH.plusMillis(MINUTE))

        assertThat(timeline.timelineEntries).hasSize(1)
    }

    @Test
    fun aPausedHikesClockStandsStill() {
        val data = shown(ComplicationType.LONG_TEXT, paused) as LongTextComplicationData

        assertThat(data.text.at(NOW)).isEqualTo("5.4\u00A0km · 1:05")
        assertThat(data.text.at(NOW.plusMillis(20 * MINUTE))).isEqualTo("5.4\u00A0km · 1:05")
    }

    @Test
    fun aFollowFillsTheRingWithWhatIsWalkedAndSaysWhatIsLeft() {
        val data = shown(ComplicationType.RANGED_VALUE, following) as RangedValueComplicationData

        assertThat(listOf(data.min, data.value, data.max)).containsExactly(0f, 45f, 100f).inOrder()
        assertThat(data.valueType).isEqualTo(RangedValueComplicationData.TYPE_PERCENTAGE)
        assertThat(data.text.at(NOW)).isEqualTo("3.2\u00A0km")
        assertThat(data.contentDescription.at(NOW))
            .isEqualTo("Following, 3.2 kilometers left, 45% of the trail walked")
    }

    /** A face may draw a percentage in words: a recording is not 0% of anything. */
    @Test
    fun withoutATrailTheRingIsEmptyAndNoPercentage() {
        for (glance in listOf(WatchGlance.Idle, recording, paused, waiting)) {
            val data = shown(ComplicationType.RANGED_VALUE, glance) as RangedValueComplicationData
            assertWithMessage("$glance").that(data.value).isEqualTo(0f)
            assertWithMessage("$glance").that(data.valueType).isEqualTo(RangedValueComplicationData.TYPE_UNDEFINED)
        }
    }

    @Test
    fun aHikeUnderWayGivesWayToTheWayIntoTheAppWhenItsTimeIsUp() {
        for (type in TYPES) {
            for (glance in listOf(recording, paused, following)) {
                val end = NOW.plusMillis(checkNotNull(glance.validForMillis))

                assertThat(spoken(type, glance, end.minusMillis(1))).isNotEqualTo("OpenHikes")
                assertWithMessage("$type of $glance").that(spoken(type, glance, end)).isEqualTo("OpenHikes")
            }
            // A face whose clock is a moment behind this one's still shows the hike.
            assertThat(spoken(type, recording, NOW.minusMillis(500))).isNotEqualTo("OpenHikes")
            assertThat(spoken(type, waiting, NOW.plusMillis(24 * 60 * MINUTE))).contains("Hike interrupted")
        }
    }

    @Test
    fun everyShapeOfEveryStateHasAnIconForTheDimmedFaceToo() {
        for (type in TYPES) {
            for (glance in states()) {
                val data = shown(type, glance)
                val icon = checkNotNull(data.icon())
                assertWithMessage("$type of $glance").that(data.type).isEqualTo(type)
                assertWithMessage("$type of $glance").that(icon.ambientImage).isEqualTo(icon.image)
            }
        }
    }

    @Test
    fun aTapOnlyOpensTheMatchingScreen() {
        val screens = mapOf(
            WatchGlance.Idle to null,
            recording to MainActivity.EXTRA_OPEN_RECORD,
            recording.copy(isOnPhone = true) to MainActivity.EXTRA_OPEN_PHONE,
            following to MainActivity.EXTRA_OPEN_FOLLOW,
            waiting to MainActivity.EXTRA_OPEN_RECORD
        )
        for (type in TYPES) {
            // All of them alive at once: none may turn into another.
            val taps = screens.keys.associateWith { checkNotNull(shown(type, it).tapAction) }
            for ((glance, tap) in taps) {
                assertOpens(tap, screens[glance], "$type of $glance")
            }
        }
    }

    private fun assertOpens(tap: PendingIntent, screen: String?, message: String) {
        val intent = shadowOf(tap).savedIntent
        assertWithMessage(message).that(tap.isActivity).isTrue()
        assertWithMessage(message).that(tap.isImmutable).isTrue()
        assertWithMessage(message).that(intent.component?.className).isEqualTo(MainActivity::class.java.name)
        assertWithMessage(message).that(intent.action).isNull()
        assertWithMessage(message).that(intent.extras?.keySet().orEmpty()).isEqualTo(setOfNotNull(screen))
        if (screen != null) assertWithMessage(message).that(intent.getBooleanExtra(screen, false)).isTrue()
    }

    @Test
    fun previewsStandStillInEveryShape() {
        val short = builder.preview(ComplicationType.SHORT_TEXT, DistanceUnit.METRIC) as ShortTextComplicationData
        val long = builder.preview(ComplicationType.LONG_TEXT, DistanceUnit.IMPERIAL) as LongTextComplicationData
        val ranged = builder.preview(ComplicationType.RANGED_VALUE, DistanceUnit.METRIC) as RangedValueComplicationData

        assertThat(short.text.at(NOW)).isEqualTo("5.4\u00A0km")
        assertThat(long.text.at(NOW)).isEqualTo("3.4\u00A0mi · 1:05")
        assertThat(long.text.at(NOW.plusMillis(20 * MINUTE))).isEqualTo("3.4\u00A0mi · 1:05")
        assertThat(ranged.value).isEqualTo(60f)
        for (preview in listOf(short, long, ranged)) {
            assertThat(preview.validTimeRange).isEqualTo(TimeRange.ALWAYS)
        }
        assertThat(builder.preview(ComplicationType.SMALL_IMAGE, DistanceUnit.METRIC)).isNull()
    }

    private fun states() = listOf(WatchGlance.Idle, recording, paused, following, waiting)

    private fun spoken(type: ComplicationType, glance: WatchGlance, at: Instant): String =
        when (val data = shown(type, glance, at)) {
            is ShortTextComplicationData -> data.contentDescription.at(at)
            is LongTextComplicationData -> data.contentDescription.at(at)
            is RangedValueComplicationData -> data.contentDescription.at(at)
            else -> error("$type")
        }

    private fun ComplicationData.icon(): MonochromaticImage? = when (this) {
        is ShortTextComplicationData -> monochromaticImage
        is LongTextComplicationData -> monochromaticImage
        is RangedValueComplicationData -> monochromaticImage
        else -> null
    }

    private companion object {
        const val MINUTE = 60_000L
        val NOW: Instant = Instant.parse("2026-06-15T08:00:00Z")
        val TYPES = listOf(ComplicationType.SHORT_TEXT, ComplicationType.LONG_TEXT, ComplicationType.RANGED_VALUE)
    }
}
