package app.openhikes.widget

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.model.widgetPosition
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailWidgetBitmapRendererTest {
    @Test
    fun gridAndProgressTrackAreTransparentMasks() {
        val grid = TrailWidgetBitmapRenderer.gridMask()
        val track = TrailStatsBitmapRenderer.renderBarTrack(240, 8)
        assertThat(Color.alpha(grid.getPixel(1, 1))).isEqualTo(0)
        assertThat(Color.alpha(grid.getPixel(grid.width / 2, 1))).isIn(1..254)
        assertThat(Color.alpha(track.getPixel(120, 4))).isIn(1..254)
    }

    @Test
    fun parseTintHexSupportsRgbRgbaAndFallsBackOnInvalidInput() {
        assertThat(TrailWidgetBitmapRenderer.parseTintHex("#34C759")).isEqualTo(Color.argb(255, 0x34, 0xC7, 0x59))
        assertThat(TrailWidgetBitmapRenderer.parseTintHex("#34C75980")).isEqualTo(Color.argb(0x80, 0x34, 0xC7, 0x59))
        assertThat(TrailWidgetBitmapRenderer.parseTintHex("invalid"))
            .isEqualTo(TrailWidgetBitmapRenderer.DEFAULT_TRAIL_TINT_ARGB)
    }

    @Test
    fun renderTrailBitmapPaintsWalkedRunsPausedLegAndLiveFixDot() {
        val polyline = listOf(
            GeoCoordinate(47.630, 12.860),
            GeoCoordinate(47.634, 12.864),
            GeoCoordinate(47.638, 12.868),
            GeoCoordinate(47.642, 12.872)
        )
        val tint = TrailWidgetBitmapRenderer.parseTintHex("#2E7D32FF")
        val bitmap = TrailWidgetBitmapRenderer.renderTrailBitmap(
            polyline = polyline,
            pauseIndices = listOf(2),
            liveFix = polyline[1],
            tintColorArgb = tint,
            lineWidthPx = 8f,
            widthPx = 240,
            heightPx = 240,
            insetPx = 24f,
            isDarkTheme = false
        )

        assertThat(bitmap.width).isEqualTo(240)
        assertThat(bitmap.height).isEqualTo(240)
        assertThat(countColoredPixels(bitmap, Color.red(tint), Color.green(tint), Color.blue(tint))).isGreaterThan(50)
        assertThat(countWhitePixels(bitmap)).isGreaterThan(10)
    }

    @Test
    fun renderProgressBarBitmapFillsProportionalWidth() {
        val tint = Color.rgb(0x2E, 0x7D, 0x32)
        val track = Color.argb(80, 0, 0, 0)
        val halfBar = TrailWidgetBitmapRenderer.renderProgressBarBitmap(
            fraction = 0.5,
            tintColorArgb = tint,
            trackColorArgb = track,
            widthPx = 200,
            heightPx = 8
        )
        val fullBar = TrailWidgetBitmapRenderer.renderProgressBarBitmap(
            fraction = 1.0,
            tintColorArgb = tint,
            trackColorArgb = track,
            widthPx = 200,
            heightPx = 8
        )

        val halfGreen = countColoredPixels(halfBar, 0x2E, 0x7D, 0x32)
        val fullGreen = countColoredPixels(fullBar, 0x2E, 0x7D, 0x32)
        assertThat(halfGreen).isGreaterThan(200)
        assertThat(fullGreen).isGreaterThan(halfGreen)
    }

    @Test
    fun bothWidgetMapsShowTheDirectedWidthsAndDistinctEnds() {
        val tint = Color.rgb(46, 125, 50)
        val trail = returningTrail()

        for (bitmap in listOf(trace(trail, isDarkTheme = false), panel(trail))) {
            assertThat(bitmap.getPixel(60, 50)).isEqualTo(tint)
            assertThat(bitmap.getPixel(60, 53)).isNotEqualTo(tint)
            assertThat(bitmap.getPixel(140, 53)).isEqualTo(tint)
            assertThat(bitmap.getPixel(20, 50)).isEqualTo(Color.WHITE)
            assertThat(bitmap.getPixel(180, 50)).isEqualTo(tint)
        }
    }

    @Test
    fun theThinWayAheadKeepsALightBorderOnADarkGround() {
        val trail = returningTrail()

        for (bitmap in listOf(trace(trail, isDarkTheme = true), panel(trail))) {
            assertThat(isNearWhite(bitmap.getPixel(60, 52))).isTrue()
        }
    }

    @Test
    fun aPaleTrailKeepsItsLineAndMarksDistinctOnALightGround() {
        val trail = returningTrail().copy(tintHex = "#FFFFFF")

        for (bitmap in listOf(trace(trail, isDarkTheme = false), panel(trail))) {
            val casing = ColorUtils.compositeColors(bitmap.getPixel(60, 52), Color.WHITE)
            assertThat(ColorUtils.calculateContrast(casing, Color.WHITE)).isAtLeast(3.0)
            assertThat(bitmap.getPixel(20, 50)).isEqualTo(Color.BLACK) // start hole
            assertThat(bitmap.getPixel(180, 50)).isEqualTo(Color.WHITE) // end fill
            assertThat(bitmap.getPixel(100, 58)).isEqualTo(Color.BLACK) // hiker's rim
        }
    }

    @Test
    fun aHikerStandingOnTheEndCoversItsMarkWhole() {
        val walking = panel(returningTrail())
        val arrived = panel(returningTrail(fixLongitude = 0.01, fixDistanceMeters = 1_000.0))

        // Past the dot's ring, where only a corner of the end's mark reaches.
        assertThat(Color.alpha(walking.getPixel(191, 50))).isGreaterThan(0)
        assertThat(Color.alpha(arrived.getPixel(191, 50))).isEqualTo(0)
        assertThat(arrived.getPixel(188, 50)).isEqualTo(Color.WHITE)
    }

    /** A level trail across the picture, walked from its end at the right back to its start. */
    private fun returningTrail(fixLongitude: Double = 0.005, fixDistanceMeters: Double = 500.0) = SharedTrailSnapshot(
        hikeId = HikeId("trail"),
        title = "Trail",
        tintHex = "#2E7D32",
        totalDistanceMeters = 1_000.0,
        polyline = listOf(GeoCoordinate(0.0, 0.0), GeoCoordinate(0.0, 0.01)),
        polylineDistancesMeters = listOf(0.0, 1_000.0),
        liveFix = SharedTrailSnapshot.LiveFix(GeoCoordinate(0.0, fixLongitude), fixDistanceMeters, 0.0, 0L),
        walk = SharedTrailSnapshot.Walk(
            state = SharedTrailSnapshot.Walk.State.PAUSED,
            coveredFraction = 0.7,
            furthestDistanceMeters = 750.0,
            activeSeconds = 600.0,
            startedAtEpochMillis = 0L,
            direction = TrailWalkDirection.TOWARDS_START
        ),
        updatedAtEpochMillis = 0L
    )

    private fun trace(trail: SharedTrailSnapshot, isDarkTheme: Boolean): Bitmap =
        TrailWidgetBitmapRenderer.renderTrailBitmap(
            polyline = trail.polyline,
            pauseIndices = trail.pauseIndices,
            liveFix = trail.liveFix?.coordinate,
            tintColorArgb = TrailWidgetBitmapRenderer.parseTintHex(trail.tintHex),
            lineWidthPx = 8f,
            widthPx = 200,
            heightPx = 100,
            insetPx = 20f,
            isDarkTheme = isDarkTheme,
            markEnds = true,
            position = trail.widgetPosition
        )

    private fun panel(trail: SharedTrailSnapshot): Bitmap = TrailStatsBitmapRenderer.renderPanelLine(
        polyline = trail.polyline,
        pauseIndices = trail.pauseIndices,
        liveFix = trail.liveFix?.coordinate,
        tintColorArgb = TrailWidgetBitmapRenderer.parseTintHex(trail.tintHex),
        lineWidthPx = 8f,
        widthPx = 200,
        heightPx = 100,
        insetPx = 20f,
        markEnds = true,
        position = trail.widgetPosition
    )

    private fun countColoredPixels(bitmap: Bitmap, targetR: Int, targetG: Int, targetB: Int): Int {
        var count = 0
        for (x in 0 until bitmap.width) {
            for (y in 0 until bitmap.height) {
                if (matchesColor(bitmap.getPixel(x, y), targetR, targetG, targetB)) {
                    count += 1
                }
            }
        }
        return count
    }

    private fun countWhitePixels(bitmap: Bitmap): Int {
        var count = 0
        for (x in 0 until bitmap.width) {
            for (y in 0 until bitmap.height) {
                if (isNearWhite(bitmap.getPixel(x, y))) {
                    count += 1
                }
            }
        }
        return count
    }

    private fun matchesColor(pixel: Int, targetR: Int, targetG: Int, targetB: Int): Boolean {
        val channelsMatch = listOf(
            kotlin.math.abs(Color.red(pixel) - targetR),
            kotlin.math.abs(Color.green(pixel) - targetG),
            kotlin.math.abs(Color.blue(pixel) - targetB)
        ).all { it < 30 }
        return Color.alpha(pixel) > 180 && channelsMatch
    }

    private fun isNearWhite(pixel: Int): Boolean {
        val brightChannels = listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)).all { it > 235 }
        return Color.alpha(pixel) > 200 && brightChannels
    }
}
