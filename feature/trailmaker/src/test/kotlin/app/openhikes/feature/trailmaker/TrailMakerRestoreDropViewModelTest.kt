package app.openhikes.feature.trailmaker

import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.StoredTrailDraft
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
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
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

/**
 * The map takes a long press as soon as Trail Maker opens. A pin dropped while the stored drawing is
 * still being read opens its card once the drawing is back, over the drawing as it was stored.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerRestoreDropViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val overlayState = TrailDraftOverlayState()

    private val start = TrailWaypoint.at(GeoCoordinate(47.7180, 12.8300), name = "Thumsee", id = "a")
    private val end = TrailWaypoint.at(GeoCoordinate(47.7220, 12.8300), name = "Viewpoint", id = "b")

    @Test
    fun pinDroppedWhileTheDrawingIsReadOpensItsCardOnceTheDrawingIsBack() = runTest(testDispatcher) {
        val draft = FakeTrailDraftRepository(initialDraft = StoredTrailDraft(waypoints = listOf(start, end)))
        val gate = CompletableDeferred<Unit>()
        draft.loadGate = gate
        val vm = createViewModel(draft)
        advanceUntilIdle()
        assertThat(vm.uiState.value.isRestoring).isTrue()
        // The map lays its long-press surface only over a drawing it has, so one is shown, empty.
        val shownWhileRestoring = requireNotNull(overlayState.overlay.value)
        assertThat(shownWhileRestoring.pins).isEmpty()
        assertThat(shownWhileRestoring.legs).isEmpty()

        val dropped = GeoCoordinate(47.7250, 12.8310)
        requireNotNull(overlayState.interactionHandler).onDropPin(dropped, legEnds = null)
        advanceUntilIdle()
        assertThat(vm.uiState.value.placeCard).isNull()

        gate.complete(Unit)
        advanceUntilIdle()

        val card = requireNotNull(vm.uiState.value.placeCard)
        assertThat(card.isDroppedPin).isTrue()
        assertThat(card.coordinate).isEqualTo(dropped)
        assertThat(overlayState.overlay.value?.pins?.map { it.coordinate })
            .containsExactly(start.coordinate, end.coordinate)
            .inOrder()

        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.pins?.map { it.coordinate })
            .containsExactly(start.coordinate, end.coordinate, dropped)
            .inOrder()
    }

    private fun createViewModel(draft: FakeTrailDraftRepository): TrailMakerViewModel = TrailMakerViewModel(
        trailDraftRepository = draft,
        hikeRepository = FakeHikeRepository(),
        userSettingsRepository = FakeUserSettingsRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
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
