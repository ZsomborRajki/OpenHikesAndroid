package app.openhikes.feature.trailmaker

import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailDraftDrawing
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailStroke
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
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The tip about the gray lines is used up by tapping one, and not by opening a drawing again. */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerRestoredTipViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val start = GeoCoordinate(47.7200, 12.8200)
    private val corner = GeoCoordinate(47.7280, 12.8200)
    private val end = GeoCoordinate(47.7280, 12.8320)
    private val overlayState = TrailDraftOverlayState()
    private val tips = FakeFirstRunTipsRepository(
        initialEnabled = true,
        initialRetiredTips = setOf(FirstRunTip.MAKER_MAP_STOPS)
    )

    @Test
    fun aRestoredLineDrawnByHandLeavesTheTipUntilAGrayLineIsTapped() = runTest(testDispatcher) {
        val drawing = TrailDraftEngine()
        TrailDraftDrawing(drawing).hold(TrailStroke(listOf(start, corner, end), 30.0))
        val stored = FakeTrailDraftRepository(drawing.toStoredDraft())
        assertThat(stored.currentStoredDraft.chosenLegs).hasSize(1)

        // The router's own way is offered in gray beside the drawn one.
        val maker = createViewModel(stored)
        advanceUntilIdle()

        assertThat(tips.usedTips).isEmpty()
        assertThat(maker.uiState.value.activeTip).isEqualTo(FirstRunTip.MAKER_ROUTE_CHOICE)

        requireNotNull(overlayState.interactionHandler).onChooseAlternative(legIndex = 0, alternativeIndex = 0)
        advanceUntilIdle()

        assertThat(tips.usedTips).containsExactly(FirstRunTip.MAKER_ROUTE_CHOICE)
        assertThat(maker.uiState.value.activeTip).isNull()
    }

    private fun createViewModel(drafts: FakeTrailDraftRepository) = TrailMakerViewModel(
        trailDraftRepository = drafts,
        hikeRepository = FakeHikeRepository(),
        userSettingsRepository = FakeUserSettingsRepository(),
        firstRunTipsRepository = tips,
        trailLegRouter = FakeTrailLegRouter(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        trailGraphCoverage = FakeTrailGraphCoverage(),
        routeElevationSource = FakeRouteElevationSource(isAvailable = false),
        stopPlaceSearchSource = FakeStopPlaceSearchSource(),
        trailStopGround = FakeTrailStopGround(),
        stopWords = EnglishTrailStopWords,
        locationFeed = FakeLocationFeed(),
        clock = TestClock(1_780_000_000_000L),
        mapClaimCoordinator = MapClaimCoordinator(),
        trailDraftOverlayState = overlayState,
        draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
        placeSources = dormantPlaceSources(),
        defaultDispatcher = testDispatcher
    )
}
