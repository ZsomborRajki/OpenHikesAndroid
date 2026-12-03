package app.openhikes.feature.routeedit

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.TrailGraph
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

        var done = false
        viewModel.onSave { done = true }
        advanceUntilIdle()

        assertThat(done).isTrue()
        val saved = hikeRepository.observeHike(hike.id).first()!!
        assertThat(saved.routeEdit?.isOwedALook).isFalse()
        assertThat(saved.route.map { it.coordinate }).isEqualTo(TestFixtures.REVIEWABLE_TRACE)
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
        var done = false
        viewModel.onConfirmChecks(revision) { done = true }
        advanceUntilIdle()

        assertThat(done).isTrue()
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
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_CHECK_SHOW).performClick()
        assertThat(focusedId).isEqualTo(check.id)

        composeRule.onNodeWithTag(OpenHikesTestTags.REVIEW_CHOICE_GPS).performClick()
        assertThat(chosen).containsExactly(RouteCheck.Choice.Gps)

        list.performScrollToKey("looks_good")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_CHECKS_CONFIRM).performClick()
        assertThat(confirmedRevision).isEqualTo(3)
        assertThat(rawRoute).hasSize(3)
    }

    private fun matchedHikeFixture(): Triple<Hike, List<app.openhikes.core.model.RouteCoordinate>, RouteEdit> {
        val graph = fixtureJson.decodeFromString(
            TrailGraph.serializer(),
            TestFixtures.thumseeRidgePathGraphJson()
        )
        val baseMillis = 1_780_000_000_000L
        val points = TestFixtures.REVIEWABLE_TRACE.mapIndexed { idx, coord ->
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
