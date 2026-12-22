package app.openhikes.wear.record

import android.app.Application
import android.os.VibrationAttributes
import android.os.VibratorManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.VibratorWristTapper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class VibratorRecordingWristTapperTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val vibrator =
        shadowOf(checkNotNull(application.getSystemService(VibratorManager::class.java)).defaultVibrator)
    private val clock = TestClock(WatchRecordingFixtures.START_MILLIS)
    private val junctions = VibratorWristTapper(application, HikeClock(clock))
    private val tapper = VibratorRecordingWristTapper(application, junctions)
    private val ahead = JunctionCue(junctionIndex = 0, maneuver = JunctionManeuver.TURN_LEFT, metersAhead = 80.0)

    @Test
    fun everyChangeIsOneShortTapThatFollowsTheTouchFeedbackSetting() {
        vibrator.setHasVibrator(true)

        val millis = RecordingTap.entries.associateWith { tap ->
            tapper.tap(tap)
            assertWithMessage("$tap").that(vibrator.isVibrating).isTrue()
            assertWithMessage("$tap").that(vibrator.pattern.asList()).hasSize(1)
            assertWithMessage("$tap").that(vibrator.vibrationAttributesFromLastVibration)
                .isEqualTo(VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
            vibrator.pattern.single()
        }

        assertThat(millis.values.max()).isAtMost(200L)
        // A hike that records now and one that stands still are told apart without a look.
        assertThat(millis[RecordingTap.RESUMED]).isEqualTo(millis[RecordingTap.STARTED])
        assertThat(millis[RecordingTap.STOPPED]).isEqualTo(millis[RecordingTap.PAUSED])
        assertThat(millis.getValue(RecordingTap.PAUSED)).isAtLeast(2 * millis.getValue(RecordingTap.RESUMED))
    }

    @Test
    fun aJunctionWarningIsNeverASingleTap() {
        vibrator.setHasVibrator(true)

        junctions.tap(ahead)

        // Off and on, twice or more.
        assertThat(vibrator.pattern.size).isAtLeast(4)
    }

    @Test
    fun aJunctionWarningIsNeitherCutShortNorGivenOneMorePulse() {
        vibrator.setHasVibrator(true)
        for (cue in listOf(ahead, ahead.copy(metersAhead = 0.0))) {
            junctions.tap(cue)
            val warning = vibrator.pattern.toList()

            clock.advanceBy(Duration.ofMillis(warning.sum() + 100L))
            tapper.tap(RecordingTap.PAUSED)
            assertThat(vibrator.pattern.toList()).isEqualTo(warning)

            clock.advanceBy(Duration.ofSeconds(1))
            tapper.tap(RecordingTap.PAUSED)
            assertThat(vibrator.pattern.toList()).hasSize(1)

            // The warning itself never waits.
            junctions.tap(cue)
            assertThat(vibrator.pattern.toList()).isEqualTo(warning)
            clock.advanceBy(Duration.ofSeconds(5))
        }
    }

    @Test
    fun aWatchWithoutAVibratorIsLeftAlone() {
        vibrator.setHasVibrator(false)

        tapper.tap(RecordingTap.STARTED)

        assertThat(vibrator.isVibrating).isFalse()
    }
}
