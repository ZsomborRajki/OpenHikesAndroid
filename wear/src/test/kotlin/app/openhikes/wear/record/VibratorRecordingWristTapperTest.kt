package app.openhikes.wear.record

import android.app.Application
import android.os.VibrationAttributes
import android.os.VibratorManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.wear.follow.VibratorWristTapper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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
    private val tapper = VibratorRecordingWristTapper(application)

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
        val ahead = JunctionCue(junctionIndex = 0, maneuver = JunctionManeuver.TURN_LEFT, metersAhead = 80.0)

        VibratorWristTapper(application).tap(ahead)

        // Off and on, twice or more.
        assertThat(vibrator.pattern.size).isAtLeast(4)
    }

    @Test
    fun aWatchWithoutAVibratorIsLeftAlone() {
        vibrator.setHasVibrator(false)

        tapper.tap(RecordingTap.STARTED)

        assertThat(vibrator.isVibrating).isFalse()
    }
}
