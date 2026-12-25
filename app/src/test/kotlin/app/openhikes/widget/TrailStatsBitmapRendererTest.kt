package app.openhikes.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.TrailStatsProfile
import app.openhikes.core.ui.format.ResourceFormatterWords
import app.openhikes.core.ui.format.TrailStatsPresentation
import app.openhikes.core.ui.format.TrailWidgetFormatter
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailStatsBitmapRendererTest {
    private val tint = Color.rgb(0x2E, 0x7D, 0x32)
    private val ground = Color.rgb(0xF0, 0xF0, 0xE8)
    private val panel = Color.rgb(0xDD, 0xE5, 0xD8)

    @Test
    fun theProfileIsTheHikesColorOnNothingWithTheMarkOnTheLineAndAGapAtAPause() {
        val profile = checkNotNull(
            TrailStatsProfile.of(
                heights = listOf(100.0, 300.0, 300.0, 100.0, 100.0),
                pauseIndices = listOf(3),
                position = 0.25
            )
        )

        val bitmap = TrailStatsBitmapRenderer.renderProfile(
            profile = profile,
            tintColorArgb = tint,
            widthPx = 400,
            heightPx = 120,
            density = 2f
        )

        assertThat(bitmap.width).isEqualTo(400)
        assertThat(bitmap.height).isEqualTo(120)
        // No theme color is drawn in: every pixel is the hike's color or white, or nothing.
        assertThat(otherColor(bitmap)).isNull()
        // The mark stands a quarter of the way along, at the top: 7 dp under the edge.
        assertThat(bitmap.getPixel(100, 14)).isEqualTo(tint)
        // Halfway between the third and the fourth height is the pause: no line falls down it.
        val column = 250
        assertThat((0 until 100).count { Color.alpha(bitmap.getPixel(column, it)) == OPAQUE }).isEqualTo(0)
        // Nothing above the low piece after the pause: the launcher's background shows there.
        assertThat(bitmap.getPixel(350, 20)).isEqualTo(Color.TRANSPARENT)
        // The fill under the line lets the background through.
        assertThat(Color.alpha(bitmap.getPixel(20, 110))).isIn(1 until OPAQUE)
    }

    @Test
    fun thePanelIsAWhiteMaskForTheLauncherToTintWithTheLineOnNothingOverIt() {
        val polyline = listOf(
            GeoCoordinate(47.630, 12.860),
            GeoCoordinate(47.634, 12.864),
            GeoCoordinate(47.638, 12.868)
        )

        val field = TrailStatsBitmapRenderer.renderPanelField(widthPx = 180, heightPx = 280, innerCornerRadiusPx = 36f)
        val line = TrailStatsBitmapRenderer.renderPanelLine(
            polyline = polyline,
            pauseIndices = emptyList(),
            liveFix = null,
            tintColorArgb = tint,
            widthPx = 180,
            heightPx = 280,
            lineWidthPx = 6f,
            insetPx = 24f
        )

        assertThat(onlyWhite(field)).isTrue()
        // Outside the rounded inner corner the mask is empty, so the widget's background shows.
        assertThat(field.getPixel(1, 278)).isEqualTo(Color.TRANSPARENT)
        assertThat(field.getPixel(178, 2)).isEqualTo(Color.WHITE)
        assertThat(onlyTintWhiteOrClear(line)).isTrue()
        assertThat(countPixels(line, tint)).isGreaterThan(50)
    }

    @Test
    fun theLineIsFittedUnderTheTopItIsGivenAndNothingIsDrawnAboveIt() {
        val line = TrailStatsBitmapRenderer.renderPanelLine(
            polyline = TrailWidgetPreviewData.placeholderPolyline,
            pauseIndices = emptyList(),
            liveFix = null,
            tintColorArgb = tint,
            widthPx = 180,
            heightPx = 280,
            lineWidthPx = 6f,
            insetPx = 24f,
            topPx = 80f
        )

        // The band above the top, and the inset under it but for the line's half width and its smoothing.
        assertThat(rowsReached(line, untilRow = 80 + 24 - LINE_HALF_WIDTH_PX - 1)).isFalse()
        assertThat(countPixels(line, tint)).isGreaterThan(50)
    }

    /**
     * The panel's temperature stands in its top start corner: top left, or top right in a
     * right-to-left language. The line keeps out of the whole band across the panel, so it meets
     * the temperature in neither direction, at every size the widget is placed or resized to, at
     * every text scale, with the widest readings, in the system's own font.
     */
    @Test
    fun theLineNeverReachesTheTemperatureAtAnySizeTextScaleOrReading() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val presentation = checkNotNull(
            TrailStatsSubject.of(
                TrailWidgetPreviewData.followedTrailEntry(),
                DistanceUnit.METRIC,
                ResourceFormatterWords(context),
                ZoneOffset.UTC
            )
        ).presentation
        val temperatures = listOf(
            -12.0 to TemperatureUnit.CELSIUS,
            -24.4 to TemperatureUnit.FAHRENHEIT,
            40.0 to TemperatureUnit.FAHRENHEIT
        ).map { (celsius, unit) ->
            val reading = checkNotNull(SharedWeatherReading.create(celsius, 0L, SharedWeatherReading.Subject.Hiker))
            TrailWidgetFormatter.temperatureNarrow(reading, unit, Locale.US)
        } + "\u221212°"
        val faults = PANEL_SIZES.flatMap { size ->
            FONT_SCALES.flatMap { fontScale ->
                temperatures.flatMap { temperature -> faultsOfTheLine(presentation, size, fontScale, temperature) }
            }
        }

        assertWithMessage(faults.joinToString(separator = "\n")).that(faults).isEmpty()
    }

    /** What is wrong with the panel's temperature and line at [size], [fontScale] and [temperature]. */
    private fun faultsOfTheLine(
        presentation: TrailStatsPresentation,
        size: DpSize,
        fontScale: Float,
        temperature: String
    ): List<String> = buildList {
        val case = "${size.width.value}x${size.height.value}, x$fontScale, $temperature"
        val layout = TrailStatsLayout.of(
            size.width.value,
            size.height.value,
            fontScale,
            presentation,
            PaintTextMeasure,
            temperature
        )
        val weatherSp = layout.weatherSp
        if (weatherSp == null) {
            add("$case: the temperature fits the panel at no size")
            return@buildList
        }
        val chip = Chip.measured(temperature, weatherSp * fontScale)
        if (chip.widthDp > layout.panelWidthDp - 2 * TrailStatsLayout.WEATHER_INSET_DP) {
            add("$case: the temperature, ${chip.widthDp} dp, is wider than its panel")
        }
        val polyline = TrailWidgetPreviewData.placeholderPolyline
        val line = TrailStatsBitmapRenderer.renderPanelLine(
            polyline = polyline,
            pauseIndices = listOf(4),
            liveFix = polyline.first(),
            tintColorArgb = tint,
            widthPx = (layout.panelWidthDp * DENSITY).roundToInt(),
            heightPx = (layout.panelHeightDp * DENSITY).roundToInt(),
            lineWidthPx = TrailStatsLayout.PANEL_LINE_WIDTH_DP * DENSITY,
            insetPx = TrailStatsLayout.PANEL_INSET_DP * DENSITY,
            topPx = layout.panelLineTopDp * DENSITY
        )
        val chipBottom = ceil((TrailStatsLayout.WEATHER_INSET_DP + chip.heightDp) * DENSITY).toInt()
        if (rowsReached(line, untilRow = chipBottom)) add("$case: the line reaches the temperature")
        if (countPixels(line, tint) == 0) add("$case: no line is drawn under it")
    }

    /**
     * A reading below zero comes set apart as left-to-right text, so its sign stays in front in a
     * right-to-left layout. In the system's own font the two marks around it draw nothing, no box,
     * and take no width, so the panel sizes and draws the reading as its figure alone.
     */
    @Test
    fun aReadingBelowZeroDrawsAndMeasuresAsItsFigureAlone() {
        val readings = listOf(
            Triple(-12.0, TemperatureUnit.CELSIUS, Locale.US),
            Triple(-30.0, TemperatureUnit.FAHRENHEIT, Locale.US),
            Triple(-12.0, TemperatureUnit.CELSIUS, Locale.forLanguageTag("hr"))
        )
        for ((celsius, unit, locale) in readings) {
            val reading = checkNotNull(SharedWeatherReading.create(celsius, 0L, SharedWeatherReading.Subject.Hiker))
            val narrow = TrailWidgetFormatter.temperatureNarrow(reading, unit, locale)
            val figure = narrow.filterNot { it in '\u2066'..'\u2069' }
            assertWithMessage("$narrow is set apart").that(narrow).isNotEqualTo(figure)

            assertWithMessage("$narrow's width")
                .that(PaintTextMeasure.widthDp(narrow, CHIP_TEXT_PX, TrailStatsTextMeasure.Weight.MEDIUM))
                .isEqualTo(PaintTextMeasure.widthDp(figure, CHIP_TEXT_PX, TrailStatsTextMeasure.Weight.MEDIUM))
            assertWithMessage("$narrow's pixels").that(drawnText(narrow).sameAs(drawnText(figure))).isTrue()
        }
    }

    /** [text] drawn black on white in the system's font, as the chip sets it. */
    private fun drawnText(text: String): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, MEDIUM_WEIGHT, false)
            textSize = CHIP_TEXT_PX
            color = Color.BLACK
        }
        return Bitmap.createBitmap(TEXT_BITMAP_WIDTH, TEXT_BITMAP_HEIGHT, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            Canvas(this).drawText(text, CHIP_TEXT_PX / 2, CHIP_TEXT_PX * 1.5f, paint)
        }
    }

    @Test
    fun withoutTheBandTheLineWouldMeetTheTemperature() {
        val polyline = TrailWidgetPreviewData.placeholderPolyline
        val line = TrailStatsBitmapRenderer.renderPanelLine(
            polyline = polyline,
            pauseIndices = emptyList(),
            liveFix = polyline.first(),
            tintColorArgb = tint,
            widthPx = (90f * DENSITY).roundToInt(),
            heightPx = (155f * DENSITY).roundToInt(),
            lineWidthPx = TrailStatsLayout.PANEL_LINE_WIDTH_DP * DENSITY,
            insetPx = TrailStatsLayout.PANEL_INSET_DP * DENSITY
        )
        val chip = Chip.measured("14°", TrailStatsLayout.WEATHER_SP)

        val chipBottom = ceil((TrailStatsLayout.WEATHER_INSET_DP + chip.heightDp) * DENSITY).toInt()

        // What the issue saw: the temperature over the first stretch of the line.
        assertThat(rowsReached(line, untilRow = chipBottom)).isTrue()
    }

    @Test
    fun theBarIsATrackMaskUnderTheShareDoneInTheHikesColor() {
        val track = TrailStatsBitmapRenderer.renderBarTrack(widthPx = 200, heightPx = 10)
        val fill = TrailStatsBitmapRenderer.renderBarFill(
            fraction = 0.5,
            tintColorArgb = tint,
            widthPx = 200,
            heightPx = 10
        )

        assertThat(onlyWhite(track)).isTrue()
        assertThat(Color.alpha(track.getPixel(100, 5))).isIn(1 until OPAQUE)
        assertThat(fill.getPixel(50, 5)).isEqualTo(tint)
        assertThat(fill.getPixel(150, 5)).isEqualTo(Color.TRANSPARENT)
    }

    @Test
    fun flatteningTintsEachMaskAsTheLauncherDoesAndLaysTheLayersOverTheGround() {
        val field = TrailStatsBitmapRenderer.renderPanelField(widthPx = 180, heightPx = 280, innerCornerRadiusPx = 36f)
        val track = TrailStatsBitmapRenderer.renderBarTrack(widthPx = 180, heightPx = 280)

        val flatField = TrailStatsBitmapRenderer.flatten(ground, listOf(TrailStatsBitmapRenderer.Layer(field, panel)))
        val flatTrack = TrailStatsBitmapRenderer.flatten(
            ground,
            listOf(TrailStatsBitmapRenderer.Layer(track, Color.BLACK))
        )

        assertThat(allOpaque(flatField)).isTrue()
        assertThat(flatField.getPixel(178, 2)).isEqualTo(panel)
        assertThat(flatField.getPixel(1, 278)).isEqualTo(ground)
        // The track's share of black over the ground: darker than the ground, far lighter than black.
        val shaded = flatTrack.getPixel(90, 140)
        assertThat(Color.red(shaded)).isIn(Color.red(ground) * 6 / 10..Color.red(ground) * 8 / 10)
    }

    @Test
    fun flatteningLaysALayerWithATopAtItsOwnHeightThatFarDown() {
        fun solid(color: Int, height: Int) =
            Bitmap.createBitmap(4, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

        val flat = TrailStatsBitmapRenderer.flatten(
            ground,
            listOf(
                TrailStatsBitmapRenderer.Layer(solid(Color.TRANSPARENT, height = 10)),
                TrailStatsBitmapRenderer.Layer(solid(Color.WHITE, height = 3), tintArgb = panel, topPx = 7)
            )
        )

        assertThat(flat.height).isEqualTo(10)
        assertThat((0 until 10).filter { flat.getPixel(2, it) == panel }).containsExactly(7, 8, 9)
        assertThat(flat.getPixel(2, 6)).isEqualTo(ground)
    }

    @Test
    fun flatteningBlendsASeeThroughPixelToTheNearestWholeStepOnEveryMachine() {
        val mask = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.argb(TRACK_ALPHA, 255, 255, 255))
        }

        val flat = TrailStatsBitmapRenderer.flatten(ground, listOf(TrailStatsBitmapRenderer.Layer(mask, Color.BLACK)))

        val expected = { channel: Int -> (channel * (255 - TRACK_ALPHA) + 127) / 255 }
        assertThat(flat.getPixel(1, 1)).isEqualTo(
            Color.argb(255, expected(Color.red(ground)), expected(Color.green(ground)), expected(Color.blue(ground)))
        )
    }

    private fun pixels(bitmap: Bitmap): Sequence<Int> = sequence {
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) yield(bitmap.getPixel(x, y))
        }
    }

    private fun allOpaque(bitmap: Bitmap): Boolean = pixels(bitmap).all { Color.alpha(it) == OPAQUE }

    /** Every pixel white at some alpha: a mask, with no color of its own. */
    private fun onlyWhite(bitmap: Bitmap): Boolean = pixels(bitmap).all { pixel ->
        Color.alpha(pixel) == 0 || (pixel or OPAQUE_MASK) == Color.WHITE
    }

    /** Every pixel the hike's color or white, each at some alpha, or nothing: no theme color in it. */
    private fun onlyTintWhiteOrClear(bitmap: Bitmap): Boolean = otherColor(bitmap) == null

    private fun otherColor(bitmap: Bitmap): String? = pixels(bitmap).firstOrNull { pixel ->
        // An edge pixel's color, read back from a few levels of alpha, says too little to judge.
        Color.alpha(pixel) >= READABLE_ALPHA && !isMixOfTintAndWhite(pixel or OPAQUE_MASK)
    }?.let { Integer.toHexString(it) }

    /** A color on the line between the hike's color and white, as the ring around the mark blends into it. */
    private fun isMixOfTintAndWhite(color: Int): Boolean {
        val share = (Color.red(color) - Color.red(tint)).toFloat() / (WHITE_LEVEL - Color.red(tint))
        val expectedGreen = Color.green(tint) + share * (WHITE_LEVEL - Color.green(tint))
        val expectedBlue = Color.blue(tint) + share * (WHITE_LEVEL - Color.blue(tint))
        return share in -TOLERANCE..1f + TOLERANCE &&
            kotlin.math.abs(Color.green(color) - expectedGreen) <= CHANNEL_SLACK &&
            kotlin.math.abs(Color.blue(color) - expectedBlue) <= CHANNEL_SLACK
    }

    private fun countPixels(bitmap: Bitmap, color: Int): Int = pixels(bitmap).count { it == color }

    /** Whether anything at all is drawn in [bitmap]'s rows above [untilRow], across its whole width. */
    private fun rowsReached(bitmap: Bitmap, untilRow: Int): Boolean {
        val rows = untilRow.coerceIn(0, bitmap.height)
        val band = IntArray(bitmap.width * rows)
        bitmap.getPixels(band, 0, bitmap.width, 0, 0, bitmap.width, rows)
        return band.any { Color.alpha(it) != 0 }
    }

    /** The temperature's box as the launcher sets it, in dp: its text in a `TextView` and its padding. */
    private class Chip(val widthDp: Float, val heightDp: Float) {
        companion object {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create(Typeface.DEFAULT, MEDIUM_WEIGHT, false)
            }

            /** [text] at [sizeDp], measured at one pixel to the dp; a `TextView` keeps its font's padding. */
            fun measured(text: String, sizeDp: Float): Chip {
                paint.textSize = sizeDp
                val metrics = paint.fontMetrics
                return Chip(
                    widthDp = paint.measureText(text) + 2 * TrailStatsLayout.WEATHER_PADDING_H_DP,
                    heightDp = metrics.bottom - metrics.top + 2 * TrailStatsLayout.WEATHER_PADDING_V_DP
                )
            }
        }
    }

    private companion object {
        const val OPAQUE = 255
        const val OPAQUE_MASK = -0x1000000
        const val WHITE_LEVEL = 255
        const val TOLERANCE = 0.08f
        const val READABLE_ALPHA = 32

        /** Rounding in a premultiplied pixel read back at a low alpha. */
        const val CHANNEL_SLACK = 12f

        /** The bar track mask's alpha. */
        const val TRACK_ALPHA = 71

        const val MEDIUM_WEIGHT = 500

        /** The chip's text drawn large, so a box or a sliver of one would show. */
        const val CHIP_TEXT_PX = 48f
        const val TEXT_BITMAP_WIDTH = 240
        const val TEXT_BITMAP_HEIGHT = 96

        /** A common phone's: 420 dpi. */
        const val DENSITY = 2.625f

        /** Half the 6 px line, which stands that far past the box its points are fitted to. */
        const val LINE_HALF_WIDTH_PX = 3

        /**
         * The narrowest and shortest the widget resizes to, the picker's two sizes, either side of
         * where it turns large, a typical phone's 4x2 and 4x4, and a wide and a tall one on a tablet.
         */
        val PANEL_SIZES = listOf(
            DpSize(250.dp, 110.dp),
            TrailStatsGlanceWidget.MEDIUM_SIZE,
            TrailStatsGlanceWidget.LARGE_SIZE,
            DpSize(250.dp, 239.dp),
            DpSize(250.dp, 240.dp),
            DpSize(338.dp, 176.dp),
            DpSize(338.dp, 368.dp),
            DpSize(560.dp, 200.dp),
            DpSize(300.dp, 640.dp)
        )
        val FONT_SCALES = listOf(1f, 1.3f, 2f)
    }
}
