package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareMapCredit
import app.openhikes.core.model.WalkShareMapTrack
import app.openhikes.core.model.WalkShareMapView
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareStat
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalkShareMapPictureTest {
    private val tintArgb = Color.rgb(200, 40, 40)
    private val ground = Color.rgb(0xEE, 0xEB, 0xE3)
    private val credit = WalkShareMapCredit.text(MapAttribution.forOpenHikes(showsHikingRoutes = false))

    /** Two runs with a pause between: north, then a jump east, then north again. */
    private val track = WalkShareMapTrack(
        lines = listOf(
            listOf(GeoCoordinate(47.40, 11.00), GeoCoordinate(47.42, 11.00)),
            listOf(GeoCoordinate(47.42, 11.02), GeoCoordinate(47.44, 11.02))
        ),
        walked = emptyList()
    )

    private fun flatMap(format: WalkShareFormat): Bitmap =
        createBitmap(WalkShareFormat.PIXEL_WIDTH, format.pixelHeight, Bitmap.Config.RGB_565).apply {
            eraseColor(ground)
        }

    @Test
    fun theTrailIsDrawnWhereTheMapShowsItAndNeverAcrossAPause() {
        val format = WalkShareFormat.STORY
        val view = requireNotNull(WalkShareMapView.around(track, format))
        val picture = WalkShareMapPictureComposer.compose(flatMap(format), view, track, tintArgb)
        val factor = picture.width / view.card.width

        fun pixelAt(coordinate: GeoCoordinate): Int {
            val point = view.project(coordinate)
            return picture.getPixel((point.x * factor).roundToInt(), (point.y * factor).roundToInt())
        }

        fun isTint(argb: Int) = Color.red(argb) > 150 && Color.green(argb) < 120 && Color.blue(argb) < 120

        assertThat(picture.width to picture.height).isEqualTo(1080 to 1920)
        assertThat(picture.config).isEqualTo(Bitmap.Config.ARGB_8888)
        // Halfway along each run is the hike's color.
        assertThat(isTint(pixelAt(GeoCoordinate(47.41, 11.00)))).isTrue()
        assertThat(isTint(pixelAt(GeoCoordinate(47.43, 11.02)))).isTrue()
        // Halfway along the paused jump between the runs is still the map.
        val acrossPause = pixelAt(GeoCoordinate(47.42, 11.01))
        assertThat(acrossPause).isEqualTo(picture.getPixel(5, 5))
        // The corners far from the trail are the map, untouched.
        assertThat(picture.getPixel(5, 1914)).isEqualTo(picture.getPixel(5, 5))
    }

    @Test
    fun theCreditIsPrintedOverEverythingAcrossTheTopOfTheCard() {
        val format = WalkShareFormat.SQUARE
        val map = flatMap(format)
        // The figures dragged right up to the top, where the credit is.
        val input = cardInput(map, format).let {
            it.copy(
                layout = it.layout.copy(
                    square = it.layout.square.copy(
                        stats = it.layout.square.stats.copy(center = WalkSharePoint(0.5, 0.0))
                    )
                )
            )
        }
        val without = WalkShareCardRenderer.renderBitmap(input)
        val with = WalkShareCardRenderer.renderBitmap(input.copy(mapCredit = credit))

        // The band behind the credit is dark on the pale map, along the top edge's middle.
        val probeY = (WalkShareFormat.PIXEL_WIDTH * 10.0 / WalkShareLayout.REFERENCE_WIDTH).roundToInt()
        val banded = (0 until with.width).count { x -> with.getPixel(x, probeY) != without.getPixel(x, probeY) }
        assertThat(banded).isGreaterThan(with.width / 2)
        // And the bottom half of the card is untouched by it.
        val middle = with.height * 3 / 4
        assertThat((0 until with.width).all { x -> with.getPixel(x, middle) == without.getPixel(x, middle) }).isTrue()
    }

    @Test
    fun theCreditNamesEverySourceAndTheCopyrightPage() {
        assertThat(credit).contains("OpenStreetMap contributors")
        assertThat(credit).contains("openstreetmap.org/copyright")
        assertThat(credit).contains("ESA WorldCover")
        assertThat(credit).contains("Copernicus Sentinel data")
    }

    @Test
    fun theCreditIsPrintedAtTheCardsSmallestTextSizeOnEveryShapeAndMap() {
        for (format in WalkShareFormat.entries) {
            for (ground in listOf(Color.WHITE, Color.BLACK, this.ground)) {
                val map = flatMap(format).apply { eraseColor(ground) }
                val input = cardInput(map, format)
                val without = WalkShareCardRenderer.renderBitmap(input)
                val with = WalkShareCardRenderer.renderBitmap(input.copy(mapCredit = credit))
                val unit = with.width / WalkShareLayout.REFERENCE_WIDTH
                val middle = with.width / 2
                if (ground != Color.BLACK) {
                    // The band's last row, down the card's middle: three lines of the figures' caption
                    // size end it 47 units down, where the 7-unit print that blurred in a chat ended at 38,
                    // and above where the trail starts.
                    val bandBottom = (0 until with.height).last { y ->
                        with.getPixel(middle, y) != without.getPixel(middle, y)
                    }
                    assertThat(bandBottom / unit).isIn(Range.closed(44.0, WalkShareMapView.CREDIT_DEPTH))
                }
                // White letters on a band dark enough over white, black, and the pale map alike.
                val band = (0 until with.width).map { x -> with.getPixel(x, (16 * unit).roundToInt()) }
                val darkest = band.minOf { Color.red(it) + Color.green(it) + Color.blue(it) }
                val lightest = band.maxOf { Color.red(it) + Color.green(it) + Color.blue(it) }
                assertThat(darkest).isAtMost(3 * 100)
                assertThat(lightest).isAtLeast(3 * 200)
            }
        }
    }

    private fun cardInput(map: Bitmap, format: WalkShareFormat) = WalkShareRenderInput(
        photo = map,
        figures = WalkShareFigures(
            title = "Ridge Loop",
            coveredMeters = 5_000.0,
            walkedMeters = 5_000.0,
            activeSeconds = 3_600.0,
            ascentMeters = 420.0,
            descentMeters = 400.0,
            completion = 1.0,
            startedAtEpochMillis = 1_750_000_000_000L
        ),
        shape = WalkShareRouteShape.Empty,
        tintColorArgb = tintArgb,
        layout = WalkShareLayout.Standard.copy(format = format),
        photoFrame = WalkSharePhotoFrame(),
        distanceUnit = DistanceUnit.METRIC,
        statCaptions = WalkShareStat.entries.associateWith { it.rawValue },
        untitledHike = "Hike",
        wordmarkText = "OpenHikes",
        showsRoute = false,
        locale = Locale.US,
        zoneId = ZoneId.of("UTC")
    )
}
