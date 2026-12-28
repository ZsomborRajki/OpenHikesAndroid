package app.openhikes.feature.trailmaker

import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailStopPlacementHint
import app.openhikes.core.model.TrailStopRole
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
import app.openhikes.core.ui.haptics.InteractionHaptic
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

@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerPlacementViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val overlayState = TrailDraftOverlayState()
    private val claims = MapClaimCoordinator()
    private val drafts = FakeTrailDraftRepository()

    private fun createViewModel(): TrailMakerViewModel = TrailMakerViewModel(
        trailDraftRepository = drafts,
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
        mapClaimCoordinator = claims,
        trailDraftOverlayState = overlayState,
        draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
        placeSources = dormantPlaceSources(),
        defaultDispatcher = testDispatcher
    )

    @Test
    fun liftingAfterReopeningTheSameDraftCannotWriteTheOldDrag() = runTest(testDispatcher) {
        val first = createViewModel()
        advanceUntilIdle()
        val oldHandler = requireNotNull(overlayState.interactionHandler)
        oldHandler.onDropPin(GeoCoordinate(47.7200, 12.8200), legEnds = null)
        first.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(oldHandler.onBeginPinDrag(0)).isTrue()
        oldHandler.onMovePinDrag(GeoCoordinate(47.7240, 12.8260))

        createViewModel()
        advanceUntilIdle()
        val stored = drafts.currentStoredDraft
        val writes = drafts.saveCount
        oldHandler.onEndPinDrag()
        advanceUntilIdle()

        assertThat(drafts.saveCount).isEqualTo(writes)
        assertThat(drafts.currentStoredDraft).isEqualTo(stored)
        assertThat(oldHandler.onBeginPinDrag(0)).isFalse()
    }

    @Test
    fun cancellingAPinDragAfterReopeningTrailMakerLeavesTheNewDraftOnTheMap() = runTest(testDispatcher) {
        val first = createViewModel()
        advanceUntilIdle()
        val oldHandler = requireNotNull(overlayState.interactionHandler)
        oldHandler.onDropPin(GeoCoordinate(47.7200, 12.8200), legEnds = null)
        first.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(oldHandler.onBeginPinDrag(0)).isTrue()
        oldHandler.onMovePinDrag(GeoCoordinate(47.7240, 12.8260))

        createViewModel()
        advanceUntilIdle()
        val current = requireNotNull(overlayState.interactionHandler)
        val draft = requireNotNull(overlayState.overlay.value)

        oldHandler.onCancelPinDrag()
        assertThat(overlayState.overlay.value).isSameInstanceAs(draft)
        ViewModelStore().apply { put("first", first) }.clear()
        assertThat(overlayState.overlay.value).isSameInstanceAs(draft)
        assertThat(overlayState.interactionHandler).isSameInstanceAs(current)
        assertThat(claims.activeClaim.value).isNotNull()
    }

    @Test
    fun mapEditsAnswerOnlyWhenAcceptedAndAPinDragIsSilentBetweenPickupAndAMove() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        val handler = requireNotNull(overlayState.interactionHandler)
        vm.haptics.test {
            handler.onTapStopPin("gone")
            handler.onChooseAlternative(0, 0)
            assertThat(handler.onBeginPinDrag(0)).isFalse()
            advanceUntilIdle()
            expectNoEvents()

            handler.onDropPin(GeoCoordinate(47.00, 12.0), legEnds = null)
            assertThat(awaitItem()).isEqualTo(InteractionHaptic.PIN_DROPPED)
            vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
            assertThat(awaitItem()).isEqualTo(InteractionHaptic.TARGET_HIT)
            vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
            advanceUntilIdle()
            expectNoEvents()

            assertThat(handler.onBeginPinDrag(0)).isTrue()
            assertThat(awaitItem()).isEqualTo(InteractionHaptic.TARGET_HIT)
            handler.onEndPinDrag()
            advanceUntilIdle()
            expectNoEvents()
            assertThat(handler.onBeginPinDrag(0)).isTrue()
            assertThat(awaitItem()).isEqualTo(InteractionHaptic.TARGET_HIT)
            handler.onMovePinDrag(GeoCoordinate(47.01, 12.0))
            handler.onMovePinDrag(GeoCoordinate(47.02, 12.0))
            advanceUntilIdle()
            expectNoEvents()
            handler.onEndPinDrag()
            assertThat(awaitItem()).isEqualTo(InteractionHaptic.MOVED)
        }
    }

    @Test
    fun distantDropPreviewsNewEndAndAppendsWhileDismissalLeavesDraftUnchanged() = runTest(testDispatcher) {
        val a = GeoCoordinate(47.00, 12.0)
        val b = GeoCoordinate(47.01, 12.0)
        val c = GeoCoordinate(47.02, 12.0)
        val vm = createViewModel()
        advanceUntilIdle()
        val handler = requireNotNull(overlayState.interactionHandler)

        handler.onDropPin(a, legEnds = null)
        assertThat(vm.uiState.value.placeCard?.placementHint).isNull()
        assertThat(overlayState.overlay.value?.previewCoordinates).isEmpty()
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)

        handler.onDropPin(b, legEnds = null)
        assertThat(vm.uiState.value.placeCard?.placementHint).isNull()
        assertThat(overlayState.overlay.value?.previewCoordinates).containsExactly(a, b).inOrder()
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        handler.onDropPin(c, legEnds = null)
        assertThat(vm.uiState.value.placeCard?.placementHint)
            .isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = false))
        assertThat(overlayState.overlay.value?.previewCoordinates).containsExactly(b, c).inOrder()

        vm.onAction(TrailMakerAction.ClosePlaceCard)
        assertThat(vm.uiState.value.placeCard).isNull()
        assertThat(overlayState.overlay.value?.previewCoordinates).isEmpty()
        assertThat(overlayState.overlay.value?.pins?.map { it.coordinate }).containsExactly(a, b).inOrder()

        handler.onTapDroppedPin()
        assertThat(vm.uiState.value.placeCard?.placementHint)
            .isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = false))
        assertThat(overlayState.overlay.value?.previewCoordinates).containsExactly(b, c).inOrder()

        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.previewCoordinates).isEmpty()
        assertThat(overlayState.overlay.value?.pins?.map { it.coordinate }).containsExactly(a, b, c).inOrder()
    }

    @Test
    fun legHitOpenStartAndStaleLegReferenceDriveConsistentCardPreviewAndEdit() = runTest(testDispatcher) {
        val a = GeoCoordinate(47.00, 12.0)
        val b = GeoCoordinate(47.01, 12.0)
        val c = GeoCoordinate(47.02, 12.0)
        val mid = GeoCoordinate(47.005, 12.0)
        val vm = createViewModel()
        advanceUntilIdle()
        val handler = requireNotNull(overlayState.interactionHandler)

        // Open start: deleting Start leaves [B]; dropping A previews [A, B] and fills Start.
        handler.onDropPin(a, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        handler.onDropPin(b, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        val firstId = requireNotNull(vm.uiState.value.rows.first().waypointId)
        vm.onAction(TrailMakerAction.DeleteStop(firstId))
        assertThat(vm.uiState.value.rows.first().isOpen).isTrue()

        handler.onDropPin(a, legEnds = null)
        assertThat(vm.uiState.value.placeCard?.placementHint).isNull()
        assertThat(overlayState.overlay.value?.previewCoordinates).containsExactly(a, b).inOrder()
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.pins?.map { it.coordinate }).containsExactly(a, b).inOrder()

        // Leg hit splits [A, B] into [A, mid, B].
        val abLeg = requireNotNull(overlayState.overlay.value?.legs?.single()?.ends)
        handler.onDropPin(mid, legEnds = abLeg)
        assertThat(vm.uiState.value.placeCard?.placementHint)
            .isEqualTo(TrailStopPlacementHint.Between(TrailStopRole.Start, TrailStopRole.End))
        assertThat(overlayState.overlay.value?.previewCoordinates).containsExactly(a, mid, b).inOrder()
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.pins?.map { it.coordinate }).containsExactly(a, mid, b).inOrder()

        // Stale leg reference: drop C on (mid, B), close card, delete mid, reopen C -> appends [A, B, C].
        val midBLeg = overlayState.overlay.value!!.legs[1].ends
        handler.onDropPin(c, legEnds = midBLeg)
        assertThat(vm.uiState.value.placeCard?.placementHint)
            .isEqualTo(TrailStopPlacementHint.Between(TrailStopRole.Stop(1), TrailStopRole.End))
        vm.onAction(TrailMakerAction.ClosePlaceCard)
        val midId = requireNotNull(vm.uiState.value.rows[1].waypointId)
        vm.onAction(TrailMakerAction.DeleteStop(midId))
        advanceUntilIdle()

        handler.onTapDroppedPin()
        assertThat(vm.uiState.value.placeCard?.placementHint)
            .isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = false))
        assertThat(overlayState.overlay.value?.previewCoordinates).containsExactly(b, c).inOrder()
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.pins?.map { it.coordinate }).containsExactly(a, b, c).inOrder()
    }
}
