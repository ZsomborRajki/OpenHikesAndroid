package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import androidx.core.graphics.createBitmap
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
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
class WalkShareCardRendererTest {
    private val captions: Map<WalkShareStat, String> = mapOf(
        WalkShareStat.DISTANCE to "Distance",
        WalkShareStat.ASCENT to "Ascent",
        WalkShareStat.TIME to "Time",
        WalkShareStat.SPEED to "Avg Speed",
        WalkShareStat.DESCENT to "Descent",
        WalkShareStat.COMPLETION to "Completed",
        WalkShareStat.DATE to "Date"
    )

    private fun solidTealPhoto(): Bitmap {
        val bitmap = createBitmap(300, 400, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(Color.rgb(48, 176, 199))
        return bitmap
    }

    private fun renderInput(
        photo: Bitmap,
        layout: WalkShareLayout = WalkShareLayout.Standard,
        canvasSize: WalkShareSize = WalkShareSize(width = 402.0, height = 874.0)
    ): WalkShareRenderInput = WalkShareRenderInput(
        photo = photo,
        figures = WalkShareFigures(
            title = "Ridge Loop",
            walkedMeters = 5_000.0,
            activeSeconds = 3_600.0,
            ascentMeters = 420.0,
            descentMeters = 400.0,
            completion = 1.0,
            startedAtEpochMillis = 1_750_000_000_000L
        ),
        shape = WalkShareRouteShape(
            trail = listOf(listOf(WalkSharePoint(0.0, 0.0), WalkSharePoint(1.0, 1.0))),
            walked = emptyList()
        ),
        tintColorArgb = Color.rgb(46, 125, 50),
        layout = layout,
        photoFrame = WalkSharePhotoFrame(),
        canvasSize = canvasSize,
        distanceUnit = DistanceUnit.METRIC,
        statCaptions = captions,
        wordmarkText = "OpenHikes",
        locale = Locale.US,
        zoneId = ZoneId.of("UTC")
    )

    @Test
    fun rendersJpegAtExportPixelWidthMatchingEditorAspectRatio() {
        val photo = solidTealPhoto()
        val canvas = WalkShareSize(width = 402.0, height = 874.0)

        val jpegBytes = WalkShareCardRenderer.renderJpeg(renderInput(photo = photo, canvasSize = canvas))
        photo.recycle()

        assertThat(jpegBytes).isNotNull()
        val bytes = requireNotNull(jpegBytes)
        assertThat(bytes[0].toInt() and 0xFF).isEqualTo(0xFF)
        assertThat(bytes[1].toInt() and 0xFF).isEqualTo(0xD8)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        assertThat(bounds.outWidth).isEqualTo(WalkShareCardMetrics.EXPORT_PIXEL_WIDTH)
        val expectedHeight = bounds.outWidth * (canvas.height / canvas.width)
        assertThat(bounds.outHeight.toDouble()).isWithin(1.0).of(expectedHeight)
    }

    @Test
    fun clampsStaleOffEdgeBoxWhollyOntoExportedCard() {
        val photo = solidTealPhoto()
        val canvas = WalkShareSize(width = 402.0, height = 874.0)
        val staleLayout = WalkShareLayout.Standard.copy(
            route = WalkShareLayout.Standard.route.copy(center = WalkSharePoint(x = 0.0, y = 0.5)),
            routeStyle = WalkShareBoxStyle.CARD
        )

        val bitmap = WalkShareCardRenderer.renderBitmap(
            renderInput(photo = photo, layout = staleLayout, canvasSize = canvas)
        )
        photo.recycle()
        assertThat(bitmap).isNotNull()
        val rendered = requireNotNull(bitmap)

        val scale = rendered.width / canvas.width
        val sampleY = ((437.0 - 40.0) * scale).roundToInt()
        val insideGreen = Color.green(rendered.getPixel((140.0 * scale).roundToInt(), sampleY))
        val photoGreen = Color.green(rendered.getPixel((300.0 * scale).roundToInt(), sampleY))
        rendered.recycle()

        assertThat(insideGreen).isLessThan(photoGreen - 40)
    }

    @Test
    fun enlargedStatsWithDateFitsInsideNarrowPortraitCardWithoutTouchingEdges() {
        val photo = solidTealPhoto()
        val photoPixel = Color.rgb(48, 176, 199)
        val narrowPortrait = WalkShareSize(width = 320.0, height = 640.0)
        val enlargedBare = WalkShareLayout.Standard.copy(
            stats = WalkShareLayout.Standard.stats.copy(scale = 2.2),
            statsStyle = WalkShareBoxStyle.BARE,
            shownStats = listOf(WalkShareStat.DISTANCE, WalkShareStat.TIME, WalkShareStat.SPEED, WalkShareStat.DATE)
        )

        val bitmap = WalkShareCardRenderer.renderBitmap(
            renderInput(photo = photo, layout = enlargedBare, canvasSize = narrowPortrait)
        )
        photo.recycle()
        val rendered = requireNotNull(bitmap)

        // Leftmost and rightmost pixel columns across the upper card must remain untouched background photo.
        val scanEndY = (rendered.height * 0.55).roundToInt()
        var foundWhiteTextInside = false
        for (y in 0 until scanEndY step 4) {
            assertThat(rendered.getPixel(0, y)).isEqualTo(photoPixel)
            assertThat(rendered.getPixel(rendered.width - 1, y)).isEqualTo(photoPixel)
            for (x in 40 until rendered.width - 40 step 12) {
                val px = rendered.getPixel(x, y)
                if (Color.red(px) > 220 && Color.green(px) > 220 && Color.blue(px) > 220) {
                    foundWhiteTextInside = true
                }
            }
        }
        rendered.recycle()
        assertThat(foundWhiteTextInside).isTrue()
    }

    @Test
    fun zeroSizedCanvasProducesNull() {
        val photo = solidTealPhoto()
        val bytes = WalkShareCardRenderer.renderJpeg(renderInput(photo = photo, canvasSize = WalkShareSize.Zero))
        photo.recycle()

        assertThat(bytes).isNull()
    }

    @Test
    fun pausedTransferAndMultiTrksegTransferAreNeverDrawnOnRouteBitmap() {
        val side = 0.02
        val pausedRoute = listOf(
            RouteCoordinate(0.0, 0.0),
            RouteCoordinate(side / 2.0, 0.0),
            RouteCoordinate(side, 0.0),
            RouteCoordinate(0.0, side, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(side / 2.0, side),
            RouteCoordinate(side, side)
        )
        val parsedGpxRoute = (GpxParser.parseSingle(splitTrksegGpx().toByteArray()) as GpxParseResult.Success)
            .value
            .route

        assertPausedTransferNotDrawn(pausedRoute)
        assertPausedTransferNotDrawn(parsedGpxRoute)
    }

    private fun assertPausedTransferNotDrawn(route: List<RouteCoordinate>) {
        val profile = RouteProfile.from(route)
        val walk = HikeWalk(
            id = "w",
            hikeId = HikeId("h"),
            startedAtEpochMillis = 0L,
            endedAtEpochMillis = 1_000_000L,
            distanceMeters = profile.totalDistanceMeters,
            durationSeconds = 1_000.0,
            coveredIntervals = listOf(0.0, profile.totalDistanceMeters),
            furthestDistanceMeters = profile.totalDistanceMeters,
            routeDistanceMeters = profile.totalDistanceMeters,
            endReason = TrailWalkEndReason.REACHED_END
        )
        val padding = WalkShareCardMetrics.BARE_PADDING
        val inset = WalkShareCardMetrics.ROUTE_LINE_WIDTH * WalkShareCardMetrics.ROUTE_INSET_MULTIPLIER
        val inner = WalkShareCardMetrics.NATURAL_ROUTE_SIDE - inset * 2f
        val westX = (padding + inset).roundToInt()
        val midY = (padding + inset + 0.5f * inner).roundToInt()
        val centerX = (padding + inset + 0.5f * inner).roundToInt()

        for (walked in listOf(false, true)) {
            val shape = WalkShareRouteShape.fromProfile(profile, walk, trailMatchesWalk = walked)
            val bitmap = WalkShareCardRenderer.renderRouteBoxBitmap(
                shape = shape,
                style = WalkShareBoxStyle.BARE,
                colorArgb = Color.WHITE,
                metric = 1f
            )
            assertThat(Color.alpha(bitmap.getPixel(westX, midY))).isGreaterThan(200)
            assertThat(Color.alpha(bitmap.getPixel(centerX, midY))).isEqualTo(0)
            bitmap.recycle()
        }
    }

    private fun splitTrksegGpx(): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="test">
          <trk>
            <name>Split</name>
            <trkseg>
              <trkpt lat="0.0" lon="0.0"/>
              <trkpt lat="0.01" lon="0.0"/>
              <trkpt lat="0.02" lon="0.0"/>
            </trkseg>
            <trkseg>
              <trkpt lat="0.0" lon="0.02"/>
              <trkpt lat="0.01" lon="0.02"/>
              <trkpt lat="0.02" lon="0.02"/>
            </trkseg>
          </trk>
        </gpx>
    """.trimIndent()
}
