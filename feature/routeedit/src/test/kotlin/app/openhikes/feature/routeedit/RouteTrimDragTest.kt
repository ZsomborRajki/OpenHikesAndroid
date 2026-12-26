package app.openhikes.feature.routeedit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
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
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.FakeRouteStretchRouter
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.RecordingHapticFeedback
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * A finger on a trim handle moves the range on every frame. The figures are written anew; the
 * handles and the frame between them only move, so nothing else of the screen runs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real pixels, so the drawn frame can be found.
class RouteTrimDragTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val feedback = RecordingHapticFeedback()
    private var editRuns: ComposableRunWatch? = null
    private var generation by mutableIntStateOf(0)
    private lateinit var view: View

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
        val frameBefore = frameEdgePastHandle()
        val metersBefore = viewModel.rangeState.value.endMeters

        val edit = ComposableRunWatch.open(ROUTE_EDIT_PACKAGE).also { watch -> editRuns = watch }
        handle.performTouchInput { moveBy(ONE_MOVE) }
        composeRule.waitForIdle()
        edit.close()

        assertThat(viewModel.rangeState.value.endMeters).isLessThan(metersBefore)
        assertThat(handleLeft()).isLessThan(leftBefore)
        assertThat(handleValue()).isNotEqualTo(spokenBefore)
        assertShowsRange(viewModel, frameBefore)
        val ran = edit.runs.map { run ->
            run.removePrefix(ROUTE_EDIT_PACKAGE).substringBefore(" (").substringBefore('.')
        }
        assertThat(ran.toSet()).containsExactly("RouteTrimFiguresStrip", "StatFigureColumn")
        handle.performTouchInput { up() }
    }

    @Test
    fun theHandleShowsTheRangeAfterReleaseAnAccessibilityStepAndRecreation() {
        val viewModel = showEditRoute()
        val handle = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_END)
        handle.performTouchInput {
            down(center)
            repeat(FIRST_MOVES) { moveBy(ONE_MOVE) }
        }
        composeRule.waitForIdle()
        val leftDragged = handleLeft()
        // Measured here because the card's round corner cuts the frame off where the handle rests.
        val frameDragged = frameEdgePastHandle()

        handle.performTouchInput {
            moveBy(ONE_MOVE)
            up()
        }
        composeRule.waitForIdle()
        assertThat(feedback.types).containsExactly(HapticFeedbackType.ContextClick)
        val leftReleased = handleLeft()
        assertThat(leftReleased).isLessThan(leftDragged)
        assertShowsRange(viewModel, frameDragged)

        // The actions are read anew each time, as TalkBack does after the node changes.
        repeat(ACCESSIBILITY_STEPS) {
            stepBackward()
        }
        val leftStepped = handleLeft()
        assertThat(leftStepped).isLessThan(leftReleased)
        assertShowsRange(viewModel, frameDragged)

        generation += 1
        composeRule.waitForIdle()
        assertThat(feedback.types)
            .containsExactlyElementsIn(List(1 + ACCESSIBILITY_STEPS) { HapticFeedbackType.ContextClick })
        assertThat(handleLeft()).isEqualTo(leftStepped)
        assertShowsRange(viewModel, frameDragged)

        // The handle that came back drags from where it stands.
        handle.performTouchInput {
            down(center)
            repeat(FIRST_MOVES) { moveBy(ONE_MOVE) }
            up()
        }
        composeRule.waitForIdle()
        assertThat(feedback.types).hasSize(2 + ACCESSIBILITY_STEPS)
        assertThat(handleLeft()).isLessThan(leftStepped)
        assertShowsRange(viewModel, frameDragged)
    }

    private fun assertShowsRange(viewModel: RouteEditViewModel, frameEdgePastHandle: Int) {
        val meters = viewModel.rangeState.value.endMeters
        assertThat(handleValue()).isEqualTo(HikeMetricsFormatter.formatDistance(meters, DistanceUnit.METRIC))
        // Rounding the handle to whole pixels can move the two apart by one.
        assertThat(frameEdgePastHandle().toDouble()).isWithin(1.0).of(frameEdgePastHandle.toDouble())
    }

    /** How far the frame's colored top edge reaches past the end handle's left side, in pixels. */
    private fun frameEdgePastHandle(): Int {
        val handle = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_END).fetchSemanticsNode()
        val left = handle.positionInRoot.x.roundToInt()
        val top = handle.positionInRoot.y.roundToInt()
        val picture = composeRule.runOnIdle {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        // Above the icon the handle is plain, in the color the frame is drawn in.
        val accent = picture.getPixel(left + handle.size.width / 2, top + handle.size.height / 4)
        val edge = (picture.width - 1 downTo 0).first { x -> picture.getPixel(x, top + 1) == accent }
        return edge - left
    }

    private fun stepBackward() {
        val actions = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_END)
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        composeRule.runOnUiThread { actions.last().action() }
        composeRule.waitForIdle()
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
                view = LocalView.current
                CompositionLocalProvider(LocalHapticFeedback provides feedback) {
                    key(generation) {
                        RouteEditRoute(hikeId = hike.id, onBack = {}, onDone = {}, viewModel = viewModel)
                    }
                }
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
        const val ACCESSIBILITY_STEPS = 5
        val ONE_MOVE = Offset(-20f, 0f)
    }
}
