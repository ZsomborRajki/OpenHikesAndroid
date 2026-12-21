package app.openhikes.feature.trailmaker

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.StoredTrailDraft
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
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

    private var runs: ComposableRunWatch? = null

    @After
    fun tearDown() {
        runs?.close()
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
        assertThat(typed.filterNot { run -> "TrailMakerDialogs.kt" in run }).isEmpty()
    }

    @Test
    fun typingAStopSearchRunsOnlyTheSearch() = runTest(testDispatcher) {
        val viewModel = trailMakerWithTwoStops()
        host(viewModel)
        viewModel.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.NewStop))
        composeRule.waitForIdle()

        val typed = runsWhileTyping(OpenHikesTestTags.TRAIL_STOP_SEARCH_FIELD, "Lists")

        composeRule.onNodeWithText("Listsee").assertIsDisplayed()
        assertThat(typed.filter { run -> "TrailStopSearchCard" in run }).isNotEmpty()
        assertThat(typed.filterNot { run -> "TrailMakerSheets.kt" in run }).isEmpty()
    }

    /** Types [text] a letter at a time, as a hiker does, and says which of the feature's composables ran. */
    private fun TestScope.runsWhileTyping(fieldTag: String, text: String): List<String> {
        val watch = ComposableRunWatch.open(FEATURE_PACKAGE).also { runs = it }
        text.forEach { letter ->
            composeRule.onNodeWithTag(fieldTag).performTextInput(letter.toString())
            advanceUntilIdle()
            composeRule.waitForIdle()
        }
        watch.close()
        return watch.runs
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
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = FakeTrailLegRouter(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(searchResults = { Result.success(listOf(found)) }),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = TrailDraftOverlayState(),
            draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        return viewModel
    }

    private companion object {
        const val FEATURE_PACKAGE = "app.openhikes.feature.trailmaker"
    }
}
