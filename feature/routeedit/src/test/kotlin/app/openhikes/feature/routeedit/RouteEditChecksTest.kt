package app.openhikes.feature.routeedit

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteTrimSpan
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.toTrailRuns
import app.openhikes.core.testing.FakeRouteStretchRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RouteEditChecksTest {
    private val fixtureJson = Json { ignoreUnknownKeys = true }
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule(order = 0)
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun focusAndChooseGpsUpdatesOverlaySavesAndClearsNotice() = runTest(testDispatcher) {
        val (hike, rawRoute, edit) = matchedHikeFixture()
        val hikeRepository = FakeHikeRepository(listOf(hike))
        hikeRepository.seedRawRouteForTest(hike.id, rawRoute)
        hikeRepository.seedRouteEditForTest(hike.id, edit)
        val mapClaimCoordinator = MapClaimCoordinator()
        val overlayState = RouteEditOverlayState()
        val viewModel = RouteEditViewModel(
            rawHikeId = hike.id.value,
            hikeRepository = hikeRepository,
            userSettingsRepository = FakeUserSettingsRepository(),
            trailWalkController = FakeTrailWalkController(),
            routeStretchRouter = FakeRouteStretchRouter(),
            mapClaimCoordinator = mapClaimCoordinator,
            routeEditOverlayState = overlayState,
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()

        val initial = viewModel.uiState.value
        assertThat(initial.checks).hasSize(1)
        assertThat(initial.isOwedALook).isTrue()
        assertThat(initial.hasChanges).isFalse()

        val checkId = initial.checks.single().check.id
        viewModel.onAction(RouteEditAction.FocusCheck(checkId))
        assertThat(viewModel.uiState.value.checks.single().isFocused).isTrue()
        assertThat(overlayState.overlay.value?.focusedCheckSegments).isNotEmpty()
        assertThat(mapClaimCoordinator.pendingCameraCommand.value).isInstanceOf(MapCameraCommand.FitBounds::class.java)

        viewModel.onAction(RouteEditAction.ChooseCheck(checkId, RouteCheck.Choice.Gps))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.hasChanges).isTrue()
        assertThat(viewModel.uiState.value.checks.single().check.choice).isEqualTo(RouteCheck.Choice.Gps)

        viewModel.onSave()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.saveCompleted).isTrue()
        val saved = hikeRepository.observeHike(hike.id).first()!!
        assertThat(saved.routeEdit?.isOwedALook).isFalse()
        assertThat(saved.route.map { it.coordinate }).isEqualTo(TestFixtures.REVIEWABLE_TRACE)
    }

    @Test
    fun aHandleMovedWhileACheckIsLookedAtLeavesItsStretchAsItWas() = runTest(testDispatcher) {
        val pastThePath = List(6) { GeoCoordinate(latitude = 47.7190 + it * 0.0002, longitude = 12.83180) }
        val (hike, rawRoute, edit) = matchedHikeFixture(TestFixtures.REVIEWABLE_TRACE + pastThePath)
        val hikeRepository = FakeHikeRepository(listOf(hike))
        hikeRepository.seedRawRouteForTest(hike.id, rawRoute)
        hikeRepository.seedRouteEditForTest(hike.id, edit)
        val overlayState = RouteEditOverlayState()
        val viewModel = createEditViewModel(hike.id, hikeRepository, overlayState)
        advanceUntilIdle()
        viewModel.onAction(RouteEditAction.FocusCheck(viewModel.uiState.value.checks.first().check.id))
        val focused = requireNotNull(overlayState.overlay.value)
        assertThat(focused.focusedCheckSegments).isNotEmpty()

        viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = 20.0))

        val moved = requireNotNull(overlayState.overlay.value)
        assertThat(moved.kept).isNotEqualTo(focused.kept)
        assertThat(moved.focusedCheckSegments).isSameInstanceAs(focused.focusedCheckSegments)
    }

    @Test
    fun looksGoodMarksChecksLookedWithoutChangingRoute() = runTest(testDispatcher) {
        val (hike, rawRoute, edit) = matchedHikeFixture()
        val hikeRepository = FakeHikeRepository(listOf(hike))
        hikeRepository.seedRawRouteForTest(hike.id, rawRoute)
        hikeRepository.seedRouteEditForTest(hike.id, edit)
        val viewModel = RouteEditViewModel(
            rawHikeId = hike.id.value,
            hikeRepository = hikeRepository,
            userSettingsRepository = FakeUserSettingsRepository(),
            trailWalkController = FakeTrailWalkController(),
            routeStretchRouter = FakeRouteStretchRouter(),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeEditOverlayState = RouteEditOverlayState(),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()

        val revision = viewModel.uiState.value.sourcesRevision
        viewModel.onConfirmChecks(revision)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.saveCompleted).isTrue()
        val saved = hikeRepository.observeHike(hike.id).first()!!
        assertThat(saved.routeEdit?.isOwedALook).isFalse()
        assertThat(saved.route).isEqualTo(hike.route)
    }

    @Test
    fun routeChecksCardRendersChoicesAndLooksGoodButton() {
        val (hike, rawRoute, edit) = matchedHikeFixture()
        val check = edit.assembly!!.checks.single()
        val chosen = mutableListOf<RouteCheck.Choice>()
        var focusedId: Int? = null
        var confirmedRevision: Int? = null

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteEditScreen(
                    uiState = RouteEditUiState(
                        hikeId = hike.id,
                        isLoading = false,
                        profile = app.openhikes.core.model.RouteProfile.from(hike.route),
                        checks = listOf(
                            RouteCheckDisplayItem(
                                check = check,
                                availableChoices = check.availableChoices,
                                choiceMeters = mapOf(
                                    RouteCheck.Choice.Matched to 44.0,
                                    RouteCheck.Choice.Gps to 44.5
                                ),
                                isFocused = false
                            )
                        ),
                        isOwedALook = true,
                        sourcesRevision = 3
                    ),
                    onBack = {},
                    onSave = {},
                    onConfirmRevert = {},
                    onConfirmChecks = { confirmedRevision = it },
                    onAction = { action ->
                        when (action) {
                            is RouteEditAction.FocusCheck -> focusedId = action.checkId
                            is RouteEditAction.ChooseCheck -> chosen.add(action.choice)
                            else -> Unit
                        }
                    }
                )
            }
        }

        val list = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_EDIT_SCREEN)
        list.performScrollToKey("checks")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_CHECKS_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_CHECK_SHOW)
            .assertContentDescriptionEquals("Show section 1 on map")
            .performClick()
        assertThat(focusedId).isEqualTo(check.id)

        composeRule.onNodeWithTag(OpenHikesTestTags.REVIEW_CHOICE_GPS).performClick()
        assertThat(chosen).containsExactly(RouteCheck.Choice.Gps)

        list.performScrollToKey("looks_good")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_CHECKS_CONFIRM).performClick()
        assertThat(confirmedRevision).isEqualTo(3)
        assertThat(rawRoute).hasSize(3)
    }

    @Test
    fun pauseChecksToggleGpsBeforeAfterBothSidesSaveReopenAndRevert() = runTest(testDispatcher) {
        val prepared = pausedMatchedFixture()
        val hike = Hike(
            id = HikeId("paused-matched-hike"),
            title = "Thumsee Ridge Path",
            distanceMeters = prepared.distanceMeters,
            durationSeconds = prepared.recordedSeconds,
            dateEpochMillis = prepared.startedAtEpochMillis,
            route = prepared.route,
            routeEdit = RouteEdit(assembly = prepared.assembly)
        )
        val hikeRepository = FakeHikeRepository(listOf(hike))
        hikeRepository.seedRawRouteForTest(hike.id, prepared.rawRoute)
        hikeRepository.seedRouteEditForTest(hike.id, RouteEdit(assembly = prepared.assembly))
        val overlayState = RouteEditOverlayState()
        val firstVisit = createEditViewModel(hike.id, hikeRepository, overlayState)
        advanceUntilIdle()

        verifyAllPauseGpsToggles(firstVisit, overlayState)
        firstVisit.onAction(RouteEditAction.ChooseCheck(checkId = 0, choice = RouteCheck.Choice.Matched))
        advanceUntilIdle()
        firstVisit.onSave()
        advanceUntilIdle()
        assertThat(firstVisit.uiState.value.saveCompleted).isTrue()

        verifyReopenedSavedPauseHike(hike.id, hikeRepository, overlayState, prepared)
        verifyRevertedAndReopenedPauseHike(hike.id, hikeRepository, overlayState, prepared)
    }

    private fun TestScope.verifyAllPauseGpsToggles(viewModel: RouteEditViewModel, overlayState: RouteEditOverlayState) {
        assertThat(viewModel.uiState.value.checks).hasSize(2)
        viewModel.onAction(RouteEditAction.ChooseCheck(checkId = 0, choice = RouteCheck.Choice.Gps))
        advanceAndAssertPauseOverlay(viewModel, overlayState, listOf(12.8318, 12.8318, 12.8317, 12.8317))

        viewModel.onAction(RouteEditAction.ChooseCheck(checkId = 1, choice = RouteCheck.Choice.Gps))
        advanceAndAssertPauseOverlay(viewModel, overlayState, listOf(12.8318, 12.8318, 12.8318, 12.8318))

        viewModel.onAction(RouteEditAction.ChooseCheck(checkId = 0, choice = RouteCheck.Choice.Matched))
        viewModel.onAction(RouteEditAction.FocusCheck(checkId = 1))
        advanceAndAssertPauseOverlay(viewModel, overlayState, listOf(12.8317, 12.8317, 12.8318, 12.8318))
    }

    private fun TestScope.advanceAndAssertPauseOverlay(
        viewModel: RouteEditViewModel,
        overlayState: RouteEditOverlayState,
        expectedWalkedLongitudes: List<Double>
    ) {
        testScheduler.advanceUntilIdle()
        val overlay = requireNotNull(overlayState.overlay.value)
        assertThat(overlay.line.trailRuns.walkedRuns).hasSize(2)
        assertThat(overlay.line.trailRuns.pausedStretches).hasSize(1)
        assertThat(overlay.line.coordinates.map { it.longitude }).isEqualTo(expectedWalkedLongitudes)
        assertThat(overlay.kept).isEqualTo(RouteTrimSpan(firstIndex = 0, lastIndex = 3))
        assertThat(viewModel.rangeState.value.displayedDistanceMeters).isWithin(0.05).of(22.24)
    }

    private suspend fun TestScope.verifyReopenedSavedPauseHike(
        hikeId: HikeId,
        hikeRepository: FakeHikeRepository,
        overlayState: RouteEditOverlayState,
        prepared: PreparedRecording
    ) {
        val saved = hikeRepository.observeHike(hikeId).first()!!
        assertThat(saved.route.map { it.longitude }).containsExactly(12.8317, 12.8317, 12.8318, 12.8318).inOrder()
        assertThat(saved.route.map { it.timestampEpochMillis }).isEqualTo(
            prepared.rawRoute.map { it.timestampEpochMillis }
        )
        assertThat(saved.route.count { it.isPauseBoundary }).isEqualTo(1)
        assertThat(saved.route[2].isPauseBoundary).isTrue()
        assertThat(saved.route.toTrailRuns().walkedRuns).containsExactly(0..1, 2..3).inOrder()
        assertThat(saved.distanceMeters).isWithin(0.05).of(22.24)
        assertThat(RouteGeometry.routeLengthMeters(saved.route)).isWithin(0.05).of(22.24)

        val secondVisit = createEditViewModel(hikeId, hikeRepository, overlayState)
        testScheduler.advanceUntilIdle()
        assertThat(secondVisit.uiState.value.hasOriginal).isTrue()
        assertThat(secondVisit.uiState.value.isOwedALook).isFalse()
        assertThat(secondVisit.uiState.value.hasChanges).isFalse()
        assertThat(secondVisit.uiState.value.checks.map { it.check.choice })
            .containsExactly(RouteCheck.Choice.Matched, RouteCheck.Choice.Gps)
            .inOrder()
        assertThat(overlayState.overlay.value?.line?.coordinates?.map { it.longitude })
            .containsExactly(12.8317, 12.8317, 12.8318, 12.8318)
            .inOrder()

        secondVisit.onConfirmRevert()
        testScheduler.advanceUntilIdle()
        assertThat(secondVisit.uiState.value.saveCompleted).isTrue()
    }

    private suspend fun TestScope.verifyRevertedAndReopenedPauseHike(
        hikeId: HikeId,
        hikeRepository: FakeHikeRepository,
        overlayState: RouteEditOverlayState,
        prepared: PreparedRecording
    ) {
        val reverted = hikeRepository.observeHike(hikeId).first()!!
        assertThat(reverted.route).isEqualTo(prepared.route)
        assertThat(reverted.distanceMeters).isWithin(1e-6).of(prepared.distanceMeters)
        assertThat(reverted.routeEdit?.assembly?.isAsSaved).isTrue()
        assertThat(reverted.routeEdit?.isOwedALook).isFalse()

        val thirdVisit = createEditViewModel(hikeId, hikeRepository, overlayState)
        testScheduler.advanceUntilIdle()
        assertThat(thirdVisit.uiState.value.hasOriginal).isFalse()
        thirdVisit.onAction(RouteEditAction.ChooseCheck(checkId = 1, choice = RouteCheck.Choice.Gps))
        testScheduler.advanceUntilIdle()
        assertThat(overlayState.overlay.value?.line?.coordinates?.map { it.longitude })
            .containsExactly(12.8317, 12.8317, 12.8318, 12.8318)
            .inOrder()
    }

    private fun createEditViewModel(
        hikeId: HikeId,
        hikeRepository: FakeHikeRepository,
        overlayState: RouteEditOverlayState
    ): RouteEditViewModel = RouteEditViewModel(
        rawHikeId = hikeId.value,
        hikeRepository = hikeRepository,
        userSettingsRepository = FakeUserSettingsRepository(),
        trailWalkController = FakeTrailWalkController(),
        routeStretchRouter = FakeRouteStretchRouter(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeEditOverlayState = overlayState,
        defaultDispatcher = testDispatcher
    )

    private fun pausedMatchedFixture(): PreparedRecording {
        val graph = fixtureJson.decodeFromString(TrailGraph.serializer(), TestFixtures.thumseeRidgePathGraphJson())
        val baseMillis = 1_780_000_000_000L
        val points = listOf(
            RecordingPoint(47.71840, 12.83180, baseMillis, 5.0, 540.0),
            RecordingPoint(47.71850, 12.83180, baseMillis + 10_000L, 5.0, 542.0),
            RecordingPoint(
                latitude = 47.71875,
                longitude = 12.83180,
                timestampEpochMillis = baseMillis + 120_000L,
                horizontalAccuracyMeters = 5.0,
                elevationMeters = 546.0,
                flags = RecordingPointFlags.RESUMED
            ),
            RecordingPoint(47.71885, 12.83180, baseMillis + 130_000L, 5.0, 548.0)
        )
        return (
            RecordingPreparation.prepareForSave(
                points = points,
                startedAtEpochMillis = baseMillis,
                graph = graph
            ) as RecordingPreparationResult.Success
            ).prepared
    }

    private fun matchedHikeFixture(
        trace: List<GeoCoordinate> = TestFixtures.REVIEWABLE_TRACE
    ): Triple<Hike, List<app.openhikes.core.model.RouteCoordinate>, RouteEdit> {
        val graph = fixtureJson.decodeFromString(
            TrailGraph.serializer(),
            TestFixtures.thumseeRidgePathGraphJson()
        )
        val baseMillis = 1_780_000_000_000L
        val points = trace.mapIndexed { idx, coord ->
            RecordingPoint(
                latitude = coord.latitude,
                longitude = coord.longitude,
                timestampEpochMillis = baseMillis + idx * 10_000L,
                horizontalAccuracyMeters = 5.0,
                elevationMeters = 540.0 + idx * 2.0
            )
        }
        val prepared = (
            RecordingPreparation.prepareForSave(
                points = points,
                startedAtEpochMillis = baseMillis,
                graph = graph
            ) as RecordingPreparationResult.Success
            ).prepared
        val edit = RouteEdit(assembly = prepared.assembly)
        val hike = Hike(
            id = HikeId("matched-hike"),
            title = "Thumsee Ridge Path",
            distanceMeters = prepared.distanceMeters,
            dateEpochMillis = baseMillis,
            route = prepared.route,
            routeEdit = edit
        )
        return Triple(hike, prepared.rawRoute, edit)
    }
}
