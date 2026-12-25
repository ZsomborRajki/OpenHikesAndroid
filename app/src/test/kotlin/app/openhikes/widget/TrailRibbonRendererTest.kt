package app.openhikes.widget

import android.graphics.Bitmap
import android.graphics.Color
import app.openhikes.core.model.TrailStatsProfile
import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.model.statsProfile
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.hypot
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailRibbonRendererTest {
    private val snapshot = TrailWidgetPreviewData.followedTrailSnapshot
    private val profile = checkNotNull(snapshot.statsProfile)

    @Test
    fun theWholeClimbIsAWhiteMaskFromSideToSide() {
        val ground = ground(profile)

        assertThat(ground.width).isEqualTo(WIDTH)
        val floor = ground.height - 1
        for (x in listOf(0, INSET / 2, WIDTH / 2, WIDTH - 1)) {
            assertWithMessage("the ground at $x").that(Color.alpha(ground.getPixel(x, floor))).isGreaterThan(0)
        }
        val colors = (0 until ground.width).flatMap { x -> (0 until ground.height).map { ground.getPixel(x, it) } }
        assertThat(colors.filter { Color.alpha(it) == OPAQUE }).isEmpty()
        assertThat(colors.filter { Color.alpha(it) > 0 }.all { Color.red(it) == OPAQUE && Color.blue(it) == OPAQUE })
            .isTrue()
        // The top of the climb stands over its two ends.
        assertThat(top(ground, WIDTH * 3 / 4)).isLessThan(top(ground, 1))
        assertThat(top(ground, 1)).isEqualTo(top(ground, INSET - 2))
    }

    @Test
    fun aPauseIsAGapInTheGround() {
        val broken = checkNotNull(TrailStatsProfile.of(List(12) { 700.0 }, pauseIndices = listOf(6)))
        val ground = ground(broken)
        val floor = ground.height - 1

        assertThat(Color.alpha(ground.getPixel(WIDTH / 2, floor))).isEqualTo(0)
        assertThat(Color.alpha(ground.getPixel(WIDTH / 4, floor))).isGreaterThan(0)
        assertThat(Color.alpha(ground.getPixel(WIDTH * 3 / 4, floor))).isGreaterThan(0)
    }

    @Test
    fun theGroundBehindTheHikerIsTheTrailsColorOnTheSideTheyCameFrom() {
        val at = checkNotNull(profile.position)
        val floor = HEIGHT - 1
        val hiker = INSET + (at * (WIDTH - 2 * INSET)).toInt()

        val outward = behind(0.0..at)
        assertThat(isTint(outward.getPixel(0, floor))).isTrue()
        assertThat(isTint(outward.getPixel(hiker - CLEAR_OF_MARK, floor))).isTrue()
        assertThat(outward.getPixel(hiker + CLEAR_OF_MARK, floor)).isEqualTo(Color.TRANSPARENT)

        val back = behind(at..1.0)
        assertThat(back.getPixel(hiker - CLEAR_OF_MARK, floor)).isEqualTo(Color.TRANSPARENT)
        assertThat(isTint(back.getPixel(hiker + CLEAR_OF_MARK, floor))).isTrue()
        assertThat(isTint(back.getPixel(WIDTH - 1, floor))).isTrue()
    }

    @Test
    fun aHikerAtEitherEndIsDrawnWholeWithNothingOrEverythingBehindThem() {
        val floor = HEIGHT - 1
        val setOff = behind(0.0..0.0, position = 0.0, insetPx = 0f)
        assertThat(setOff.getPixel(WIDTH / 2, floor)).isEqualTo(Color.TRANSPARENT)
        assertThat(markColumns(setOff).size).isIn(WHOLE_MARK_PX)

        val arrived = behind(0.0..1.0, position = 1.0, insetPx = 0f)
        assertThat(isTint(arrived.getPixel(WIDTH / 2, floor))).isTrue()
        assertThat(isTint(arrived.getPixel(WIDTH - 1, floor))).isTrue()
        assertThat(markColumns(arrived).size).isIn(WHOLE_MARK_PX)
    }

    /** Many a trail starts at its lowest ground, which puts the hiker in the widget's rounded corner. */
    @Test
    fun aHikerOnTheLowestGroundIsDrawnWholeInsideTheWidgetsEdgeAndCorners() {
        val levels = List(12) { 700.0 + it * 20.0 }
        for ((position, heights) in listOf(0.0 to levels, 1.0 to levels.reversed(), 0.5 to List(12) { 700.0 })) {
            val bitmap = TrailRibbonRenderer.renderBehind(
                profile = checkNotNull(TrailStatsProfile.of(heights, position = position)),
                behind = position..position,
                tintColorArgb = TINT,
                widthPx = WIDTH,
                heightPx = HEIGHT,
                sideInsetPx = INSET.toFloat(),
                density = DENSITY
            )

            val drawn = drawnPixels(bitmap)
            assertWithMessage("the ring at $position").that(drawn.distinctBy { it.first }.size).isIn(WHOLE_MARK_PX)
            assertWithMessage("the ring at $position").that(drawn.distinctBy { it.second }.size).isIn(WHOLE_MARK_PX)
            assertWithMessage("cut off at $position").that(drawn.filterNot(::isInsideTheWidget)).isEmpty()
        }
    }

    @Test
    fun theLargeWidgetsRibbonStandsTaller() {
        assertThat(TrailWidgetSizeClass.LARGE.ribbonHeightDp).isGreaterThan(TrailWidgetSizeClass.MEDIUM.ribbonHeightDp)
        assertThat(TrailWidgetSizeClass.COMPACT.ribbonHeightDp).isEqualTo(TrailWidgetSizeClass.MEDIUM.ribbonHeightDp)
    }

    private fun ground(profile: TrailStatsProfile): Bitmap =
        TrailRibbonRenderer.renderGround(profile, WIDTH, HEIGHT, INSET.toFloat(), DENSITY)

    private fun behind(
        share: ClosedFloatingPointRange<Double>,
        position: Double? = this.profile.position,
        insetPx: Float = INSET.toFloat()
    ): Bitmap = TrailRibbonRenderer.renderBehind(
        profile = checkNotNull(
            TrailStatsProfile.of(checkNotNull(snapshot.elevationProfileMeters), position = position)
        ),
        behind = share,
        tintColorArgb = TINT,
        widthPx = WIDTH,
        heightPx = HEIGHT,
        sideInsetPx = insetPx,
        density = DENSITY
    )

    /** The first row down column [x] with anything in it. */
    private fun top(bitmap: Bitmap, x: Int): Int =
        (0 until bitmap.height).first { Color.alpha(bitmap.getPixel(x, it)) > EDGE_THRESHOLD }

    private fun drawnPixels(bitmap: Bitmap): List<Pair<Int, Int>> = (0 until bitmap.width).flatMap { x ->
        (0 until bitmap.height).map { y -> x to y }
    }.filter { (x, y) -> Color.alpha(bitmap.getPixel(x, y)) > EDGE_THRESHOLD }

    /** Whether the widget's rounded corners leave a pixel of its ribbon standing. */
    private fun isInsideTheWidget(pixel: Pair<Int, Int>): Boolean {
        val corner = WIDGET_CORNER_RADIUS_DP * DENSITY
        val x = pixel.first + 0.5f
        val y = pixel.second + 0.5f
        val fromCorner = hypot(x - x.coerceIn(corner, WIDTH - corner), y - minOf(y, HEIGHT - corner))
        return fromCorner <= corner + HALF_PIXEL
    }

    /** The columns the hiker's white ring reaches. */
    private fun markColumns(bitmap: Bitmap): List<Int> = (0 until bitmap.width).filter { x ->
        (0 until bitmap.height).any { y -> Color.red(bitmap.getPixel(x, y)) > RING_RED }
    }

    /** Whether [pixel] is the trail's color, give or take its see-through rounding. */
    private fun isTint(pixel: Int): Boolean = Color.alpha(pixel) > EDGE_THRESHOLD &&
        kotlin.math.abs(Color.red(pixel) - Color.red(TINT)) <= 2 &&
        kotlin.math.abs(Color.green(pixel) - Color.green(TINT)) <= 2 &&
        kotlin.math.abs(Color.blue(pixel) - Color.blue(TINT)) <= 2

    private companion object {
        const val DENSITY = 2f
        const val WIDTH = 300
        const val HEIGHT = 32
        const val INSET = 24
        const val OPAQUE = 255
        const val TINT = 0xFF2E7D32.toInt()

        /** The ring is 8 dp across, and reaches one pixel more where it stands between two. */
        val WHOLE_MARK_PX = 16..17
        const val HALF_PIXEL = 0.5f
        const val CLEAR_OF_MARK = 12
        const val EDGE_THRESHOLD = 60
        const val RING_RED = 90
    }
}
