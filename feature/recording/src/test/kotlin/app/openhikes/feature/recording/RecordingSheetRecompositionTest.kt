package app.openhikes.feature.recording

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingEnergyReason
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RecordingTrailContext
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The recording sheet is up for hours with a fix every few seconds, and stays behind the question
 * Stop asks. Each change runs the parts that show it and leaves the rest of the sheet alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class RecordingSheetRecompositionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var uiState by mutableStateOf(
        RecordingUiState(session = RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "walk"))
    )
    private val stats = MutableStateFlow(
        RecordingStatsSnapshot(
            distanceMeters = 800.0,
            recordedDurationSeconds = 600.0,
            pointCount = 40,
            currentTrail = RecordingTrailContext(name = "Thumsee Ridge Path")
        )
    )
    private var elapsedSeconds = 610.2
    private var watch: ComposableRunWatch? = null

    @After
    fun tearDown() {
        watch?.close()
    }

    @Test
    fun typingTheHikesNameRunsTheQuestionAndNotTheSheetBehindIt() {
        uiState = uiState.copy(stopDialogStep = RecordingStopStep.ASK_NAME, stopNameDraft = "Morning Hike")
        showRecordingScreen()

        val ran = runsDuring(APP_PACKAGE) {
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD).performTextReplacement("Ridge")
        }

        assertThat(uiState.stopNameDraft).isEqualTo("Ridge")
        assertThat(ran).contains("RecordingStopSaveDialog")
        assertThat(ran).containsNoneOf("RecordingHeaderBar", "SheetHeader", "SheetActionChip")
        assertThat(ran).containsNoneOf("RecordingSheetList", "addRecordingCoreItems.<anonymous>")
    }

    @Test
    fun standingStillShowsItsNoticeAndLeavesTheHeadersChipsAlone() {
        showRecordingScreen()

        val ran = runsDuring(APP_PACKAGE) {
            val resting = RecordingEnergyProfile.Precise.copy(reason = RecordingEnergyReason.STATIONARY)
            uiState = uiState.copy(session = uiState.session.copy(energyProfile = resting))
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_CONDITIONS_NOTICE).assertExists()
        assertThat(ran).contains("RecordingConditionsNotice")
        assertThat(ran).containsNoneOf("SheetContextActionRow", "SheetActionChip")
    }

    @Test
    fun aFixOnTheSameTrailLeavesTheTrailLineAlone() {
        showRecordingScreen()

        val onSameTrail = runsDuring(RECORDING_PACKAGE) {
            stats.value = stats.value.copy(distanceMeters = 812.0, pointCount = 41)
        }
        val onAnotherTrail = runsDuring(RECORDING_PACKAGE) {
            stats.value = stats.value.copy(currentTrail = RecordingTrailContext(name = "Lake Path"))
        }

        assertThat(onSameTrail).contains("RecordingPointBadge")
        assertThat(onSameTrail.filter { it.startsWith("RecordingTrail") }).isEmpty()
        assertThat(onAnotherTrail).contains("RecordingTrailLine")
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_CURRENT_TRAIL)
            .assertContentDescriptionContains("Lake Path", substring = true)
    }

    @Test
    fun theDurationRunsWhenItsMinuteTurnsAndNotOnEveryTick() {
        showRecordingScreen()

        val withinTheMinute = runsDuring(RECORDING_PACKAGE) { tickAt(seconds = 612.4) }
        val intoTheNext = runsDuring(RECORDING_PACKAGE) { tickAt(seconds = 672.4) }

        assertThat(withinTheMinute).isEmpty()
        assertThat(intoTheNext).containsExactly(DURATION_CELL, "MetricCell")
        composeRule.onNodeWithText("11m").assertExists()
    }

    private fun tickAt(seconds: Double) {
        elapsedSeconds = seconds
        composeRule.mainClock.advanceTimeBy(TICK_MILLIS)
    }

    private fun showRecordingScreen() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = uiState,
                    statsFlow = stats,
                    elapsedSecondsProvider = { elapsedSeconds },
                    onBack = {},
                    onAction = { action ->
                        if (action is RecordingAction.StopNameChanged) {
                            uiState = uiState.copy(stopNameDraft = action.value)
                        }
                    }
                )
            }
        }
        composeRule.waitForIdle()
    }

    /** The names of the composables under [packagePrefix] that ran while [change] settled. */
    private fun runsDuring(packagePrefix: String, change: () -> Unit): List<String> {
        val open = ComposableRunWatch.open(packagePrefix).also { watch = it }
        change()
        composeRule.waitForIdle()
        open.close()
        return open.runs.map { run -> run.substringBefore(" (").replace(PACKAGE_PATH, "") }
    }

    private companion object {
        const val APP_PACKAGE = "app.openhikes."
        const val RECORDING_PACKAGE = "app.openhikes.feature.recording."
        const val DURATION_CELL = "RecordingDurationMetricCell"
        const val TICK_MILLIS = 1_100L
        val PACKAGE_PATH = Regex("^([a-z]+\\.)+")
    }
}
