package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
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
        val input = WalkShareRenderInput(
            photo = map,
            figures = WalkShareFigures(
                title = "Ridge Loop",
                walkedMeters = 5_000.0,
                activeSeconds = 3_600.0,
                ascentMeters = 420.0,
                descentMeters = 400.0,
                completion = 1.0,
                startedAtEpochMillis = 1_750_000_000_000L
            ),
            shape = WalkShareRouteShape.Empty,
            tintColorArgb = tintArgb,
            // The figures dragged right up to the top, where the credit is.
            layout = WalkShareLayout.Standard.copy(format = format).let {
                it.copy(square = it.square.copy(stats = it.square.stats.copy(center = WalkSharePoint(0.5, 0.0))))
            },
            photoFrame = WalkSharePhotoFrame(),
            distanceUnit = DistanceUnit.METRIC,
            statCaptions = WalkShareStat.entries.associateWith { it.rawValue },
            wordmarkText = "OpenHikes",
            showsRoute = false,
            locale = Locale.US,
            zoneId = ZoneId.of("UTC")
        )
        val without = WalkShareCardRenderer.renderBitmap(input)
        val with = WalkShareCardRenderer.renderBitmap(input.copy(mapCredit = WalkShareMapCredit.text))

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
        assertThat(WalkShareMapCredit.text).contains("OpenStreetMap contributors")
        assertThat(WalkShareMapCredit.text).contains("openstreetmap.org/copyright")
        assertThat(WalkShareMapCredit.text).contains("ESA WorldCover")
        assertThat(WalkShareMapCredit.text).contains("Copernicus Sentinel data")
    }
}
