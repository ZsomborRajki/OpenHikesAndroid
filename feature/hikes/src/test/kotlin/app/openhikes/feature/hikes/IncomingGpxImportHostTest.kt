package app.openhikes.feature.hikes

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LeftOutPhotos
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class IncomingGpxImportHostTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val repository = FakeHikeRepository()
    private val viewModelStore = ViewModelStore()
    private val opened = mutableListOf<HikeId>()

    @After
    fun tearDown() = viewModelStore.clear()

    @Test
    fun aSlowFileSaysItIsBeingReadAndStopMakesWayForTheNext() {
        repository.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        repository.importGatesByUri[SLOW_URI] = CompletableDeferred()
        val viewModel = showHost()

        composeRule.runOnIdle {
            viewModel.onIncomingGpx(SLOW_URI)
            viewModel.onIncomingGpx(LOOP_URI)
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_PROGRESS_NOTICE).assertDoesNotExist()
        ShadowLooper.idleMainLooper(SLOW_FILE_MILLIS, TimeUnit.MILLISECONDS)

        composeRule.onNodeWithText("Importing GPX…").assertIsDisplayed()
        // One file is one announcement, so TalkBack makes it.
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_PROGRESS_NOTICE)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_PROGRESS_STOP).performClick()

        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_PROGRESS_NOTICE).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_FAILURE_DIALOG).assertDoesNotExist()
        assertThat(opened).hasSize(1)
    }

    @Test
    fun twoFilesThatFailForTheSameReasonAreToldApartByName() {
        repository.registerUriPayload(LOOP_URI, "<gpx><trk>".encodeToByteArray(), "Day 1.gpx")
        repository.registerUriPayload(SLOW_URI, "<gpx><trk>".encodeToByteArray(), "Day 2.gpx")
        val viewModel = showHost()

        composeRule.runOnIdle {
            viewModel.onIncomingGpx(LOOP_URI)
            viewModel.onIncomingGpx(SLOW_URI)
        }

        composeRule.onNodeWithText("Day 1.gpx: $UNREADABLE").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_FAILURE_DISMISS).performClick()
        composeRule.onNodeWithText("Day 2.gpx: $UNREADABLE").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_FAILURE_DISMISS).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_FAILURE_DIALOG).assertDoesNotExist()
    }

    @Test
    fun theNextReportOpensAtItsTopHoweverFarTheLastOneWasScrolled() {
        // Taller than any window, however narrow Robolectric makes the letters.
        val names = listOf("photo\n".repeat(100))
        val counts = longArrayOf(1, 1, 1, 0, 0, 0, 2, 1, 1, 0, 0, 0)
        val photos = listOf(1L, 2L).associateWith { LeftOutPhotos(count = 3, fileNames = names) }
        val saved = mapOf(
            "incoming_gpx_pending_reports" to counts,
            "incoming_gpx_pending_unopened_photos" to Json.encodeToString(photos)
        )
        showHost(SavedStateHandle(saved))
        fun scrolled() = composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE)
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE).performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        assertThat(scrolled()).isGreaterThan(0f)
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_DISMISS).performClick()

        assertThat(scrolled()).isEqualTo(0f)
    }

    @Test
    fun eachBatchSummaryOpensInANewDialogEvenWhenTheCountsMatch() {
        val summary = Json.encodeToString(GpxImportBatchSummary(importedHikeCount = 2))
        val saved = """[{"token":1,"summary":$summary},{"token":2,"summary":$summary}]"""
        showHost(SavedStateHandle(mapOf("incoming_gpx_pending_summaries" to saved)))
        val dialog = composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_SUMMARY_DIALOG)
        val dismiss = composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_SUMMARY_DISMISS)
        val firstId = dialog.assertIsDisplayed().fetchSemanticsNode().id
        dismiss.performClick()
        assertThat(dialog.assertIsDisplayed().fetchSemanticsNode().id).isNotEqualTo(firstId)
        dismiss.performClick()
        dialog.assertDoesNotExist()
    }

    private fun showHost(savedState: SavedStateHandle = SavedStateHandle()): IncomingGpxImportViewModel {
        val viewModel = IncomingGpxImportViewModel(
            hikeRepository = repository,
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapFocusGate = MapFocusGate(),
            landings = GpxImportLandings(),
            savedState = savedState
        )
        viewModelStore.put("incoming", viewModel)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                IncomingGpxImportHost(onOpenHike = opened::add, viewModel = viewModel)
            }
        }
        return viewModel
    }

    private companion object {
        const val LOOP_URI = "content://com.android.externalstorage.documents/document/primary%3AThumsee.gpx"
        const val SLOW_URI = "content://com.example.cloud.documents/document/7"
        const val UNREADABLE =
            "This file couldn’t be read. Check that it’s a .gpx file or a hike shared with its photos."
    }
}
