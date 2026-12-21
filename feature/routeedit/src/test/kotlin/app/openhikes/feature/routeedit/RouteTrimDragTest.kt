package app.openhikes.feature.routeedit

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.FakeRouteStretchRouter
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A finger on a trim handle moves the range on every frame. The figures are written anew; the
 * handles and the frame between them only move, so nothing else of the screen runs.
 */
@RunWith(RobolectricTestRunner::class)
class RouteTrimDragTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var editRuns: ComposableRunWatch? = null

    @After
    fun tearDown() {
        editRuns?.close()
    }

    @Test
    fun draggingAHandleRunsTheFiguresAndNotTheChartOrTheScreen() {
        val viewModel = showEditRoute()
        val handle = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_END)
        // The first moves pass the touch slop, turn Save on and take the drive's offer away.
        handle.performTouchInput {
            down(center)
            repeat(FIRST_MOVES) { moveBy(ONE_MOVE) }
        }
        composeRule.waitForIdle()
        val leftBefore = handleLeft()
        val spokenBefore = handleValue()
        val metersBefore = viewModel.rangeState.value.endMeters

        val edit = ComposableRunWatch.open(ROUTE_EDIT_PACKAGE).also { watch -> editRuns = watch }
        handle.performTouchInput { moveBy(ONE_MOVE) }
        composeRule.waitForIdle()
        edit.close()

        assertThat(viewModel.rangeState.value.endMeters).isLessThan(metersBefore)
        assertThat(handleLeft()).isLessThan(leftBefore)
        assertThat(handleValue()).isNotEqualTo(spokenBefore)
        val ran = edit.runs.map { run ->
            run.removePrefix(ROUTE_EDIT_PACKAGE).substringBefore(" (").substringBefore('.')
        }
        assertThat(ran.toSet()).containsExactly("RouteTrimFiguresStrip", "StatFigureColumn")
        handle.performTouchInput { up() }
    }

    private fun handleLeft(): Float =
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_END).fetchSemanticsNode().positionInRoot.x

    private fun handleValue(): String? = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_END)
        .fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun showEditRoute(): RouteEditViewModel {
        val hike = walkThenDriveHike()
        val viewModel = RouteEditViewModel(
            rawHikeId = hike.id.value,
            hikeRepository = FakeHikeRepository(listOf(hike)),
            userSettingsRepository = FakeUserSettingsRepository(),
            trailWalkController = FakeTrailWalkController(),
            routeStretchRouter = FakeRouteStretchRouter(),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeEditOverlayState = RouteEditOverlayState(),
            defaultDispatcher = Dispatchers.Main
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteEditRoute(hikeId = hike.id, onBack = {}, onDone = {}, viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()
        return viewModel
    }

    private fun walkThenDriveHike(): Hike {
        val parsed = GpxParser.parseAll(TestFixtures.thumseeWalkThenDriveGpxBytes()) as GpxParseResult.Success
        val track = parsed.value.first()
        return Hike(
            id = HikeId("h-drag"),
            title = track.name.orEmpty(),
            distanceMeters = track.distanceMeters,
            dateEpochMillis = track.startTimeEpochMillis ?: 0L,
            route = track.route
        )
    }

    private companion object {
        const val ROUTE_EDIT_PACKAGE = "app.openhikes.feature.routeedit."
        const val FIRST_MOVES = 4
        val ONE_MOVE = Offset(-20f, 0f)
    }
}
