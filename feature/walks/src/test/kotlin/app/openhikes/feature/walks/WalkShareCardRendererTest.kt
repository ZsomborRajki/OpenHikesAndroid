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
import app.openhikes.core.model.WalkShareArrangement
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareScrim
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.WalkShareWidgetPlacement
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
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
    private val tealArgb = Color.rgb(48, 176, 199)

    private fun solidPhoto(argb: Int = tealArgb): Bitmap {
        val bitmap = createBitmap(300, 400, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(argb)
        return bitmap
    }

    private fun renderInput(
        photo: Bitmap,
        layout: WalkShareLayout = WalkShareLayout.Standard,
        showsRoute: Boolean = true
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
        distanceUnit = DistanceUnit.METRIC,
        statCaptions = captions,
        wordmarkText = "OpenHikes",
        showsRoute = showsRoute,
        locale = Locale.US,
        zoneId = ZoneId.of("UTC")
    )

    @Test
    fun eachShapeIsExportedAsAJpeg1080PixelsWideAtItsOwnHeight() {
        val expected = mapOf(
            WalkShareFormat.STORY to 1920,
            WalkShareFormat.PORTRAIT to 1350,
            WalkShareFormat.SQUARE to 1080
        )
        for ((format, height) in expected) {
            val photo = solidPhoto()
            val bytes = requireNotNull(
                WalkShareCardRenderer.renderJpeg(renderInput(photo, WalkShareLayout.Standard.copy(format = format)))
            )
            photo.recycle()

            assertThat(bytes[0].toInt() and 0xFF).isEqualTo(0xFF)
            assertThat(bytes[1].toInt() and 0xFF).isEqualTo(0xD8)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            assertThat(bounds.outWidth).isEqualTo(1080)
            assertThat(bounds.outHeight).isEqualTo(height)
        }
    }

    @Test
    fun aBoxHeldAgainstTheLeftMarginStaysInsideItOnEveryShape() {
        for (format in WalkShareFormat.entries) {
            val photo = solidPhoto()
            val held = WalkShareLayout.Standard.copy(format = format, routeStyle = WalkShareBoxStyle.CARD)
                .withPlacement(WalkShareWidget.ROUTE, WalkShareWidgetPlacement(WalkSharePoint(0.0, 0.5), 1.0))

            val rendered = WalkShareCardRenderer.renderBitmap(renderInput(photo, held))
            photo.recycle()

            val margin = (rendered.width * WalkShareLayout.EDGE_MARGIN).roundToInt()
            val y = rendered.height / 2
            val inMargin = Color.green(rendered.getPixel(margin / 2, y))
            val insideBacking = Color.green(rendered.getPixel(margin + 20, y))
            rendered.recycle()

            assertThat(insideBacking).isLessThan(inMargin - 20)
        }
    }

    @Test
    fun enlargedFiguresStayInsideTheMarginsOnEveryShape() {
        for (format in WalkShareFormat.entries) {
            val photo = solidPhoto()
            val enlarged = WalkShareLayout.Standard
                .copy(
                    format = format,
                    shownStats = listOf(
                        WalkShareStat.DISTANCE,
                        WalkShareStat.TIME,
                        WalkShareStat.SPEED,
                        WalkShareStat.DATE
                    )
                )
                .withPlacement(WalkShareWidget.STATS, WalkShareWidgetPlacement(WalkSharePoint(0.5, 0.5), 2.2))

            val rendered = WalkShareCardRenderer.renderBitmap(renderInput(photo, enlarged, showsRoute = false))
            photo.recycle()

            val margin = (rendered.width * WalkShareLayout.EDGE_MARGIN).toInt() - 2
            var textInside = false
            for (y in 0 until rendered.height step 3) {
                for (x in listOf(0, margin / 2, margin, rendered.width - 1 - margin, rendered.width - 1)) {
                    assertThat(isNearWhite(rendered.getPixel(x, y))).isFalse()
                }
                for (x in margin until rendered.width - margin step 9) {
                    if (isNearWhite(rendered.getPixel(x, y))) textInside = true
                }
            }
            rendered.recycle()
            assertThat(textInside).isTrue()
        }
    }

    @Test
    fun bareFiguresDarkenEvenAWhitePictureToTheLegibleGroundBelowThem() {
        for (format in WalkShareFormat.entries) {
            val photo = solidPhoto(Color.WHITE)

            val rendered = WalkShareCardRenderer.renderBitmap(
                renderInput(photo, WalkShareLayout.Standard.copy(format = format), showsRoute = false)
            )
            photo.recycle()

            val margin = (rendered.width * WalkShareLayout.EDGE_MARGIN).roundToInt()
            val nearBottom = rendered.getPixel(margin / 2, rendered.height - 2)
            val nearTop = rendered.getPixel(margin / 2, 2)
            rendered.recycle()

            val legible = (255 * WalkShareScrim.LEGIBLE_GROUND).roundToInt()
            assertThat(abs(Color.red(nearBottom) - legible)).isAtMost(4)
            assertThat(Color.red(nearTop)).isEqualTo(255)
        }
    }

    @Test
    fun theRouteBoxIsLeftOffACardOnTheTrailsMap() {
        for (format in WalkShareFormat.entries) {
            val layout = WalkShareLayout.Standard.copy(format = format, lineColor = WalkShareLineColor.BLACK)
            val routeCenter = routeBoxCenter(format)

            val withRoute = solidPhoto().let { photo ->
                WalkShareCardRenderer.renderBitmap(renderInput(photo, layout)).also { photo.recycle() }
            }
            val onMap = solidPhoto().let { photo ->
                WalkShareCardRenderer.renderBitmap(renderInput(photo, layout, showsRoute = false))
                    .also { photo.recycle() }
            }

            assertThat(Color.green(withRoute.getPixel(routeCenter.first, routeCenter.second))).isLessThan(60)
            assertThat(onMap.getPixel(routeCenter.first, routeCenter.second)).isEqualTo(tealArgb)
            withRoute.recycle()
            onMap.recycle()
        }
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

    /** Where the diagonal of the standard route box crosses its middle, in the exported pixels. */
    private fun routeBoxCenter(format: WalkShareFormat): Pair<Int, Int> {
        val width = 1080.0
        val unit = width / WalkShareLayout.REFERENCE_WIDTH
        val scale = WalkShareArrangement.standard(format).route.scale
        val side = (WalkShareCardMetrics.NATURAL_ROUTE_SIDE + WalkShareCardMetrics.BARE_PADDING * 2f) * unit * scale
        val margin = width * WalkShareLayout.EDGE_MARGIN
        return Pair((width - margin - side / 2.0).roundToInt(), (margin + side / 2.0).roundToInt())
    }

    private fun isNearWhite(argb: Int): Boolean =
        Color.red(argb) > 220 && Color.green(argb) > 220 && Color.blue(argb) > 220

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
