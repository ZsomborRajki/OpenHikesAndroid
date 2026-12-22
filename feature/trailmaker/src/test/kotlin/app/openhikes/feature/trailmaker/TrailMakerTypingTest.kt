package app.openhikes.feature.trailmaker

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelStore
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.model.TrailStopSearchResult
import app.openhikes.core.model.TrailWaypoint
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailDraftRepository
import app.openhikes.core.testing.android.FakeTrailGraphCoverage
import app.openhikes.core.testing.android.FakeTrailStopGround
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Typing in one of Trail Maker's two windows runs that window alone, never the Trail Maker behind it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerTypingTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    @get:Rule
    val composeRule = createComposeRule(effectContext = testDispatcher)

    private val hikeRepository = FakeHikeRepository()
    private val viewModels = ViewModelStore()
    private var runs: ComposableRunWatch? = null

    @After
    fun tearDown() {
        runs?.close()
        viewModels.clear()
    }

    @Test
    fun typingTheTrailNameRunsOnlyItsQuestion() = runTest(testDispatcher) {
        val viewModel = trailMakerWithTwoStops()
        host(viewModel)
        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        composeRule.waitForIdle()

        val typed = runsWhileTyping(OpenHikesTestTags.TRAIL_DRAFT_NAME, "Ridge")

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME).assertTextContains("Ridge")
        assertThat(typed.filter { run -> "NameTrailOverlayContent" in run }).isNotEmpty()
        assertThat(typed.outside("TrailMakerDialogs.kt")).isEmpty()

        // The screen behind did not run for any letter, and Save still keeps the name as typed last.
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE).performClick()
        advanceUntilIdle()
        assertThat(hikeRepository.hikes.first().map { it.title }).containsExactly("Ridge")
    }

    @Test
    fun typingAStopSearchRunsOnlyTheSearch() = runTest(testDispatcher) {
        val viewModel = trailMakerWithTwoStops()
        host(viewModel)
        viewModel.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.NewStop))
        composeRule.waitForIdle()

        val typed = runsWhileTyping(OpenHikesTestTags.TRAIL_STOP_SEARCH_FIELD, "Lists")

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_STOP_SEARCH_FIELD).assertTextContains("Lists")
        assertThat(typed.filter { run -> "TrailStopSearchCard" in run }).isNotEmpty()
        assertThat(typed.outside("TrailMakerSheets.kt")).isEmpty()

        composeRule.onNodeWithText("Listsee").performClick()
        advanceUntilIdle()
        assertThat(viewModel.stopSearch.value).isNull()
        assertThat(viewModel.uiState.value.rows.map { it.name }).contains("Listsee")
    }

    @Test
    fun savingKeepsLettersTheFieldHasNotReportedYet() = runTest(testDispatcher) {
        val viewModel = trailMakerWithTwoStops()
        host(viewModel)
        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        composeRule.waitForIdle()
        val typeText = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME)
            .fetchSemanticsNode()
            .config[SemanticsActions.InsertTextAtCursor]
        val save = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE)
            .fetchSemanticsNode()
            .config[SemanticsActions.OnClick]

        // In one call on the main thread, so the field has no moment to report between the two.
        composeRule.runOnUiThread {
            typeText.action?.invoke(AnnotatedString("Ridge"))
            save.action?.invoke()
        }
        settle()

        assertThat(hikeRepository.hikes.first().map { it.title }).containsExactly("Ridge")
    }

    /** Types [text] a letter at a time, as a hiker does, and says which of the feature's composables ran. */
    private fun TestScope.runsWhileTyping(fieldTag: String, text: String): List<String> {
        val watch = ComposableRunWatch.open(FEATURE_PACKAGE).also { runs = it }
        text.forEach { letter ->
            composeRule.onNodeWithTag(fieldTag).performTextInput(letter.toString())
            settle()
        }
        watch.close()
        return watch.runs
    }

    /** What ran beside the window in [windowFile] and the text its field holds. */
    private fun List<String>.outside(windowFile: String): List<String> =
        filterNot { run -> windowFile in run || "ReportingTextState.kt" in run }

    /** The field reports its text once Compose is idle, and only then can the search it starts run. */
    private fun TestScope.settle() {
        composeRule.waitForIdle()
        advanceUntilIdle()
        composeRule.waitForIdle()
    }

    private fun host(viewModel: TrailMakerViewModel) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerRoute(onBack = {}, onSaved = {}, viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()
    }

    private fun TestScope.trailMakerWithTwoStops(): TrailMakerViewModel {
        val stops = listOf(
            TrailWaypoint.at(coordinate = GeoCoordinate(47.7210, 12.8300), name = "Thumsee Spring", id = "wp-1"),
            TrailWaypoint.at(coordinate = GeoCoordinate(47.7280, 12.8320), name = "Kaitl", id = "wp-2")
        )
        val found = TrailStopSearchResult(
            id = "s1",
            name = "Listsee",
            subtitle = "",
            coordinate = GeoCoordinate(47.73, 12.84)
        )
        val viewModel = TrailMakerViewModel(
            trailDraftRepository = FakeTrailDraftRepository(initialDraft = StoredTrailDraft(waypoints = stops)),
            hikeRepository = hikeRepository,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = FakeTrailLegRouter(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(
                // Only the whole word finds it, so an answer to an earlier letter cannot pass for the last one.
                searchAnswer = { query ->
                    if (query == "Lists") {
                        TrailStopSearchAnswer.Found(listOf(found))
                    } else {
                        TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)
                    }
                }
            ),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = TrailDraftOverlayState(),
            draftWriteCoordinator = TrailDraftWriteCoordinator(this),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )
        viewModels.put("trail-maker", viewModel)
        advanceUntilIdle()
        return viewModel
    }

    private companion object {
        const val FEATURE_PACKAGE = "app.openhikes.feature.trailmaker"
    }
}
