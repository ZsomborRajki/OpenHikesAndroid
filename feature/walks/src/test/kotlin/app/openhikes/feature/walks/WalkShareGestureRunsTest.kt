package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.core.graphics.createBitmap
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.WalkShareElevationShape
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.ZoneId
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What runs while the share card is arranged by hand. A box or a photograph under the finger is
 * laid out and drawn again at each move and nothing is composed, and letting a box go leaves the
 * strip of pictures alone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-port")
class WalkShareGestureRunsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val routeTag = OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue)
    private val photo = twoColorPhoto()
    private var state by mutableStateOf(cardOn(photo))
    private var watch: ComposableRunWatch? = null

    @After
    fun tearDown() {
        watch?.close()
        photo.recycle()
    }

    @Test
    fun aDraggedBoxFollowsTheFingerWithoutComposingAnything() {
        showCard()
        val route = composeRule.onNodeWithTag(routeTag)
        // Past the touch slop: the options are put away once, as the drag begins.
        route.performTouchInput {
            down(center)
            moveBy(Offset(x = -30.dp.toPx(), y = 30.dp.toPx()))
        }
        composeRule.waitForIdle()

        val runs = openWatch()
        repeat(MOVES) { move ->
            val before = routeBounds()
            route.performTouchInput { moveBy(Offset(x = -9.dp.toPx(), y = 11.dp.toPx())) }
            composeRule.waitForIdle()
            val after = routeBounds()
            assertWithMessage("move $move, across").that(after.left.value - before.left.value).isWithin(1f).of(-9f)
            assertWithMessage("move $move, down").that(after.top.value - before.top.value).isWithin(1f).of(11f)
        }
        runs.close()
        route.performTouchInput { up() }

        assertThat(runs.runs).isEmpty()
    }

    @Test
    fun aPinchedBoxGrowsWithoutComposingAnything() {
        showCard()
        val route = composeRule.onNodeWithTag(routeTag)
        route.performTouchInput {
            down(0, center - Offset(x = 20.dp.toPx(), y = 0f))
            down(1, center + Offset(x = 20.dp.toPx(), y = 0f))
            updatePointerBy(1, Offset(x = 4.dp.toPx(), y = 0f))
            move()
        }
        composeRule.waitForIdle()

        val runs = openWatch()
        repeat(MOVES) { move ->
            val before = routeBounds().width.value
            route.performTouchInput {
                updatePointerBy(0, Offset(x = -2.dp.toPx(), y = 0f))
                updatePointerBy(1, Offset(x = 2.dp.toPx(), y = 0f))
                move()
            }
            composeRule.waitForIdle()
            assertWithMessage("move $move").that(routeBounds().width.value).isGreaterThan(before + 1f)
        }
        runs.close()
        val pinched = routeBounds().width.value
        route.performTouchInput {
            up(0)
            up(1)
        }
        composeRule.waitForIdle()

        assertThat(runs.runs).isEmpty()
        // Let go, the box keeps the size it was pinched to.
        assertThat(routeBounds().width.value).isWithin(1.5f).of(pinched)
    }

    @Test
    fun aPannedPhotographFollowsTheFingerWithoutComposingAnything() {
        showCard()
        val picture = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_PHOTO_LAYER)
        picture.performTouchInput {
            down(center)
            moveBy(Offset(x = 30.dp.toPx(), y = 0f))
        }
        composeRule.waitForIdle()

        val runs = openWatch()
        repeat(MOVES) { move ->
            val before = redWidth()
            picture.performTouchInput { moveBy(Offset(x = 10.dp.toPx(), y = 0f)) }
            composeRule.waitForIdle()
            assertWithMessage("move $move").that(redWidth()).isGreaterThan(before)
        }
        runs.close()
        val framedWidth = redWidth()
        picture.performTouchInput { up() }

        assertThat(runs.runs).isEmpty()
        assertThat(redWidth()).isEqualTo(framedWidth)
    }

    @Test
    fun lettingABoxGoLeavesTheStripOfPicturesAlone() {
        showCard()
        val placed = state.layout.placement(WalkShareWidget.ROUTE)

        val runs = openWatch()
        composeRule.onNodeWithTag(routeTag).performTouchInput {
            down(center)
            moveBy(Offset(x = -60.dp.toPx(), y = 60.dp.toPx()))
            up()
        }
        composeRule.waitForIdle()
        runs.close()

        assertThat(state.layout.placement(WalkShareWidget.ROUTE)).isNotEqualTo(placed)
        assertThat(runs.runs.filter { it.startsWith("${WALKS_PACKAGE}WalkShareEditableBox (") }).isNotEmpty()
        assertThat(runs.runs.filter { it.contains("WalkSharePictureStrip.kt") }).isEmpty()
    }

    private fun openWatch(): ComposableRunWatch = ComposableRunWatch.open(WALKS_PACKAGE).also { watch = it }

    private fun routeBounds(): DpRect = composeRule.onNodeWithTag(routeTag).getUnclippedBoundsInRoot()

    /** How far across the card the photograph's red left half reaches, along a row clear of the boxes. */
    private fun redWidth(): Int {
        val pixels = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_PHOTO_LAYER).captureToImage().toPixelMap()
        val row = pixels.height / 2
        return (0 until pixels.width).count { x -> pixels[x, row].let { it.red > it.blue } }
    }

    private fun showCard() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WalkShareScreen(
                    uiState = state,
                    loadThumbnailBytes = { null },
                    onPickFromLibrary = {},
                    onAction = { action ->
                        val session = WalkShareSessionData(
                            picture = state.picture,
                            pictureSize = state.pictureSize,
                            map = state.mapFormat?.let { MapSubject.of(state, it) },
                            photoFrame = state.photoFrame,
                            selectedWidget = state.selectedWidget,
                            canvasSize = state.canvasSize
                        )
                        val mutation = WalkShareEditorReducer.reduce(session, state.layout, action)
                        state = state.copy(
                            layout = mutation.persistedLayout ?: state.layout,
                            photoFrame = mutation.session.photoFrame,
                            selectedWidget = mutation.session.selectedWidget,
                            canvasSize = mutation.session.canvasSize
                        )
                    },
                    onClose = {},
                    zoneId = ZoneId.of("UTC")
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun twoColorPhoto(): Bitmap = createBitmap(PHOTO_WIDTH, PHOTO_HEIGHT).also { bitmap ->
        val left = Paint().apply { color = Color.Red.toArgb() }
        Canvas(bitmap).apply {
            drawColor(Color.Blue.toArgb())
            drawRect(0f, 0f, PHOTO_WIDTH / 2f, PHOTO_HEIGHT.toFloat(), left)
        }
    }

    private fun cardOn(photo: Bitmap): WalkShareUiState = WalkShareUiState(
        hikeId = HikeId("h1"),
        walkId = "w1",
        hikeTitle = "Thumsee Loop",
        isRouteReady = true,
        offeredPhotos = listOf(HikePhoto("p1", HikeId("h1"), capturedAtEpochMillis = STARTED_AT)),
        picture = photo.asImageBitmap(),
        pictureSize = WalkShareSize(PHOTO_WIDTH.toDouble(), PHOTO_HEIGHT.toDouble()),
        pictureSource = WalkSharePictureSource.Library,
        figures = WalkShareFigures(
            title = "Thumsee Loop",
            coveredMeters = 2_710.0,
            walkedMeters = 2_710.0,
            activeSeconds = 2_700.0,
            ascentMeters = 142.0,
            descentMeters = 120.0,
            completion = 0.5,
            startedAtEpochMillis = STARTED_AT
        ),
        shape = WalkShareRouteShape(
            trail = listOf(listOf(WalkSharePoint(0.0, 1.0), WalkSharePoint(1.0, 0.0))),
            walked = listOf(listOf(WalkSharePoint(0.0, 1.0), WalkSharePoint(0.5, 0.5)))
        ),
        elevation = WalkShareElevationShape.Empty,
        layout = WalkShareLayout.Standard
    )

    private companion object {
        const val WALKS_PACKAGE = "app.openhikes.feature.walks."
        const val MOVES = 4
        const val PHOTO_WIDTH = 800
        const val PHOTO_HEIGHT = 400
        const val STARTED_AT = 1_750_000_000_000L
    }
}
