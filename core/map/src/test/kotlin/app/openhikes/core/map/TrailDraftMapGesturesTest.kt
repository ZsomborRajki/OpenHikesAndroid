package app.openhikes.core.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailStroke
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailDraftMapGesturesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun drawingCommitsOnLiftAndALateSecondFingerCancelsTheWholeLine() {
        val strokes = mutableListOf<TrailStroke>()
        composeRule.setContent {
            TrailDrawingSurface(
                project = { GeoCoordinate(47.0 + it.y * 0.0001, 12.0 + it.x * 0.0001) },
                metersPerDp = { 2.0 },
                onStroke = { strokes.add(it) },
                modifier = Modifier.size(300.dp).testTag("drawing")
            )
        }
        val surface = composeRule.onNodeWithTag("drawing")
        surface.performTouchInput {
            down(Offset(10f, 20f))
            up()
            down(0, Offset(10f, 20f))
            moveBy(0, Offset(90f, 20f))
            down(1, Offset(60f, 100f))
            moveBy(1, Offset(40f, 20f))
            up(1)
            up(0)
            down(Offset(10f, 20f))
            moveBy(Offset(90f, 20f))
        }
        composeRule.runOnIdle { assertThat(strokes).isEmpty() }
        surface.performTouchInput {
            moveBy(Offset(0f, 60f))
            up()
        }
        composeRule.runOnIdle {
            assertThat(strokes.single().coordinates).hasSize(3)
            assertThat(strokes.single().reachMeters).isEqualTo(60.0)
        }
    }

    @Test
    fun longPressDropsPinWithNearestLegHitWhileShortTapAndPanDoNot() {
        val dropped = mutableListOf<Pair<GeoCoordinate, TrailLegEnds?>>()
        val legEnds = TrailLegEnds(GeoCoordinate(47.7200, 12.8200), GeoCoordinate(47.7200, 12.8300))
        val leg = MapTrailDraftLeg(
            id = "leg-0",
            ends = legEnds,
            coordinates = listOf(legEnds.start, legEnds.end),
            snap = TrailLegSnap.Snapped
        )
        val handler = RecordingDraftHandler(onDrop = { coord, hit -> dropped.add(coord to hit) })

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.size(300.dp)) {
                    TrailDraftLongPressDropSurface(
                        screenToCoordinate = { o ->
                            GeoCoordinate(47.7200 + (o.y - 150f) * 1e-5, 12.8200 + o.x * 3e-5)
                        },
                        metersPerDpAtLatitude = { 2.0 },
                        legsProvider = { listOf(leg) },
                        handlerProvider = { handler },
                        modifier = Modifier.testTag("drop-surface")
                    )
                }
            }
        }

        val surface = composeRule.onNodeWithTag("drop-surface")
        surface.performTouchInput {
            down(Offset(120f, 150f))
            advanceEventTime(100L)
            up()
        }
        surface.performTouchInput {
            down(Offset(120f, 150f))
            advanceEventTime(50L)
            moveBy(Offset(80f, 0f))
            advanceEventTime(400L)
            up()
        }
        composeRule.waitForIdle()
        assertThat(dropped).isEmpty()

        surface.performTouchInput {
            down(Offset(120f, 150f))
            advanceEventTime(TRAIL_DRAFT_DROP_PRESS_TIMEOUT_MS + 50L)
            up()
        }
        composeRule.waitForIdle()
        assertThat(dropped).hasSize(1)
        assertThat(dropped.single().second).isEqualTo(legEnds)

        surface.performTouchInput {
            down(Offset(120f, 250f))
            advanceEventTime(TRAIL_DRAFT_DROP_PRESS_TIMEOUT_MS + 50L)
            up()
        }
        composeRule.waitForIdle()
        assertThat(dropped).hasSize(2)
        assertThat(dropped.last().second).isNull()
    }

    @Test
    fun stopPinHandlesTouchTapAndLongHoldDrag() {
        val tappedIds = mutableListOf<String>()
        val dragStarts = mutableListOf<Int>()
        val dragMoves = mutableListOf<GeoCoordinate>()
        var dragEnds = 0
        val panLocks = mutableListOf<Boolean>()
        val handler = RecordingDraftHandler(
            onTap = { tappedIds.add(it) },
            onBeginDrag = { index ->
                dragStarts.add(index)
                true
            },
            onMoveDrag = { dragMoves.add(it) },
            onEndDrag = { dragEnds += 1 },
            onCancelDrag = { error("A voluntary lift must commit the stop") }
        )
        setStopPinContent(handlerProvider = { handler }, onPanLockChanged = { panLocks.add(it) })

        val pinNode = composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPin(1))
        pinNode.performTouchInput {
            down(center)
            advanceEventTime(50L)
            up()
        }
        composeRule.waitForIdle()
        assertThat(tappedIds).containsExactly("wp-1")
        assertThat(dragStarts).isEmpty()

        pinNode.performTouchInput {
            down(center)
            advanceEventTime(TRAIL_DRAFT_DRAG_HOLD_TIMEOUT_MS + 50L)
            moveBy(Offset(40f, 20f))
            advanceEventTime(30L)
            up()
        }
        composeRule.waitForIdle()
        assertThat(dragStarts).containsExactly(0)
        assertThat(dragMoves).isNotEmpty()
        assertThat(dragEnds).isEqualTo(1)
        assertThat(panLocks).containsExactly(true, false).inOrder()
        assertThat(tappedIds).hasSize(1)
    }

    @Test
    fun cancelledStopDragReleasesPanWithoutCommittingTheMove() {
        val events = mutableListOf<String>()
        setDragContent(events)

        composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPin(1)).performTouchInput {
            down(center)
            advanceEventTime(TRAIL_DRAFT_DRAG_HOLD_TIMEOUT_MS + 50L)
            moveBy(Offset(40f, 20f))
            cancel()
        }
        composeRule.runOnIdle {
            assertThat(events).containsExactly("begin", "lock", "move", "cancel", "unlock").inOrder()
        }
    }

    @Test
    fun replacingTheHandlerForTheSamePinMidDragCancelsBeforeAnotherMoveOrLift() {
        val events = mutableListOf<String>()
        val newEvents = mutableListOf<String>()
        var handler = recordingDragHandler(events)
        setStopPinContent({ handler }) { events.add(if (it) "lock" else "unlock") }
        val pin = composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPin(1))
        pin.performTouchInput {
            down(center)
            advanceEventTime(TRAIL_DRAFT_DRAG_HOLD_TIMEOUT_MS + 50L)
            moveBy(Offset(40f, 20f))
        }
        composeRule.runOnIdle { handler = recordingDragHandler(newEvents) }
        pin.performTouchInput {
            moveBy(Offset(10f, 10f))
            up()
        }
        composeRule.runOnIdle {
            assertThat(events).containsExactly("begin", "lock", "move", "cancel", "unlock").inOrder()
            assertThat(newEvents).isEmpty()
        }
    }

    @Test
    fun changingDensityMidDragCancelsBeforeUnlockingPan() {
        val density = mutableStateOf(Density(1f))
        val events = mutableListOf<String>()
        setDragContent(events) { density.value }
        val pin = composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPin(1))
        pin.performTouchInput {
            down(center)
            advanceEventTime(TRAIL_DRAFT_DRAG_HOLD_TIMEOUT_MS + 50L)
            moveBy(Offset(40f, 20f))
        }

        composeRule.runOnIdle { density.value = Density(2f) }
        composeRule.runOnIdle {
            assertThat(events).containsExactly("begin", "lock", "move", "cancel", "unlock").inOrder()
        }
        pin.performTouchInput { up() }
        composeRule.runOnIdle { assertThat(events).hasSize(5) }
    }

    @Test
    fun stopPinSupportsSemanticClickAndKeyboardActivation() {
        val tappedIds = mutableListOf<String>()
        val handler = RecordingDraftHandler(onTap = { tappedIds.add(it) })
        setStopPinContent(handlerProvider = { handler }, onPanLockChanged = {})

        val pinNode = composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPin(1))
        pinNode.assertHasClickAction()

        pinNode.performClick()
        pinNode.requestFocus()
        pinNode.performKeyInput {
            pressKey(Key.Enter)
            pressKey(Key.Spacebar)
        }
        composeRule.waitForIdle()
        assertThat(tappedIds).containsExactly("wp-1", "wp-1", "wp-1")
    }

    private fun recordingDragHandler(events: MutableList<String>) = RecordingDraftHandler(
        onBeginDrag = { events.add("begin") },
        onMoveDrag = { events.add("move") },
        onEndDrag = { events.add("commit") },
        onCancelDrag = { events.add("cancel") }
    )

    private fun setDragContent(events: MutableList<String>, density: () -> Density? = { null }) {
        val handler = recordingDragHandler(events)
        setStopPinContent({ handler }, density) { events.add(if (it) "lock" else "unlock") }
    }

    private fun setStopPinContent(
        handlerProvider: () -> TrailDraftMapInteractionHandler,
        density: () -> Density? = { null },
        onPanLockChanged: (Boolean) -> Unit
    ) {
        val pin = MapTrailDraftPin(
            id = "wp-1",
            index = 0,
            coordinate = GeoCoordinate(47.7200, 12.8200),
            role = TrailStopRole.Start,
            label = "Start: Thumsee",
            badgeText = "1"
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.size(300.dp)) {
                    CompositionLocalProvider(LocalDensity provides (density() ?: LocalDensity.current)) {
                        DraftStopPinSurface(
                            pin = pin,
                            screenToCoordinate = { o -> GeoCoordinate(47.7200 + o.y * 1e-4, 12.8200 + o.x * 1e-4) },
                            handlerProvider = handlerProvider,
                            onPanLockChanged = onPanLockChanged,
                            modifier = Modifier.offset(x = 60.dp, y = 80.dp)
                        )
                    }
                }
            }
        }
    }

    private class RecordingDraftHandler(
        private val onDrop: (GeoCoordinate, TrailLegEnds?) -> Unit = { _, _ -> },
        private val onTap: (String) -> Unit = {},
        private val onBeginDrag: (Int) -> Boolean = { false },
        private val onMoveDrag: (GeoCoordinate) -> Unit = {},
        private val onEndDrag: () -> Unit = {},
        private val onCancelDrag: () -> Unit = {}
    ) : TrailDraftMapInteractionHandler {
        override fun onDropPin(coordinate: GeoCoordinate, legEnds: TrailLegEnds?) = onDrop(coordinate, legEnds)

        override fun onTapStopPin(waypointId: String) = onTap(waypointId)

        override fun onTapDroppedPin() = Unit

        override fun onChooseAlternative(legIndex: Int, alternativeIndex: Int) = Unit

        override fun onBeginPinDrag(index: Int): Boolean = onBeginDrag(index)

        override fun onMovePinDrag(coordinate: GeoCoordinate) = onMoveDrag(coordinate)

        override fun onEndPinDrag() = onEndDrag()

        override fun onCancelPinDrag() = onCancelDrag()
    }
}
