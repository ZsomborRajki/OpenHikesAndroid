package app.openhikes.feature.settings

import app.openhikes.core.model.MotionSensorsDisclosure
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** When the Settings row explains and asks for the motion sensors, and when it opens system settings. */
class MotionSensorsAskTest {
    @Test
    fun notNowOnTheRecordingScreenStillLetsSettingsExplainAndAsk() {
        // Not Now on the recording screen records an ask, but Android's prompt never went up and
        // Android gives no rationale: the row must still explain and ask, not jump to system settings.
        assertThat(MotionSensorsAsk.onTap(isGranted = false)).isEqualTo(MotionSensorsAsk.Tap.DISCLOSE)
        val mayNotShow = MotionSensorsAsk.promptMayNotShow(askedBefore = true, rationaleBefore = false)

        // The prompt shows and the hiker allows: nothing more.
        assertThat(MotionSensorsAsk.opensSystemSettingsAfterPrompt(true, mayNotShow, rationaleAfter = false)).isFalse()
        // The prompt shows and the hiker declines: Android now gives a rationale, and nothing opens.
        assertThat(MotionSensorsAsk.opensSystemSettingsAfterPrompt(false, mayNotShow, rationaleAfter = true)).isFalse()
    }

    @Test
    fun anAskAndroidRefusesWithoutAPromptOpensSystemSettings() {
        // Declined twice before: Android refuses at once and still gives no rationale.
        val mayNotShow = MotionSensorsAsk.promptMayNotShow(askedBefore = true, rationaleBefore = false)

        assertThat(MotionSensorsAsk.opensSystemSettingsAfterPrompt(false, mayNotShow, rationaleAfter = false)).isTrue()
    }

    @Test
    fun aDeclineTheHikerJustGaveOpensNothing() {
        // Never asked: the first decline is the hiker's answer.
        val firstAsk = MotionSensorsAsk.promptMayNotShow(askedBefore = false, rationaleBefore = false)
        assertThat(MotionSensorsAsk.opensSystemSettingsAfterPrompt(false, firstAsk, rationaleAfter = true)).isFalse()

        // Declined once: the prompt shows again, and a second decline leaves no rationale but is an answer too.
        val secondAsk = MotionSensorsAsk.promptMayNotShow(askedBefore = true, rationaleBefore = true)
        assertThat(MotionSensorsAsk.opensSystemSettingsAfterPrompt(false, secondAsk, rationaleAfter = false)).isFalse()
    }

    @Test
    fun allowedAccessIsWithdrawnInSystemSettings() {
        assertThat(MotionSensorsAsk.onTap(isGranted = true)).isEqualTo(MotionSensorsAsk.Tap.OPEN_SYSTEM_SETTINGS)
    }

    @Test
    fun accessAllowedAfterAnEarlierExplanationShowsTheExplanationAsItIsNow() {
        // Allowed when the explanation named Auto-Pause alone: the counts are not yet used to
        // tell paths apart, and the row explains that use before anything else.
        assertThat(MotionSensorsAsk.onTap(isGranted = true, acceptedVersion = 0))
            .isEqualTo(MotionSensorsAsk.Tap.DISCLOSE)
        assertThat(MotionSensorsAsk.onTap(isGranted = true, acceptedVersion = MotionSensorsDisclosure.CURRENT_VERSION))
            .isEqualTo(MotionSensorsAsk.Tap.OPEN_SYSTEM_SETTINGS)
        assertThat(MotionSensorsAsk.onTap(isGranted = false, acceptedVersion = MotionSensorsDisclosure.CURRENT_VERSION))
            .isEqualTo(MotionSensorsAsk.Tap.DISCLOSE)
    }
}
