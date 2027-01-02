package app.openhikes.feature.walks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withScale
import androidx.test.core.app.ApplicationProvider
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
import app.openhikes.core.model.WalkShareElevationShape
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareGround
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareScrim
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.WalkShareWidgetPlacement
import app.openhikes.core.testing.parseSingle
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalkShareCardRendererTest {
    /**
     * Renders the route box alone onto a transparent bitmap at 1 px per logical unit for
     * deterministic rendering verification (e.g. confirming paused transfers are never drawn).
     */
    private fun renderRouteBoxBitmap(
        shape: WalkShareRouteShape,
        style: WalkShareBoxStyle,
        colorArgb: Int,
        metric: Float = 1f
    ): Bitmap {
        val drawing = WalkShareBoxDrawing.Route(
            metric = metric,
            style = style,
            shape = shape,
            colors = WalkShareTrailColors(
                lineArgb = colorArgb,
                casingArgb = withAlpha(Color.BLACK, WalkShareLineColors.DARK_CASING_OPACITY)
            )
        )
        val total = ceil(drawing.size.width).toInt().coerceAtLeast(1)
        val bitmap = createBitmap(total, total, Bitmap.Config.ARGB_8888)
        drawing.draw(Canvas(bitmap), WalkShareLayout.BACKING_OPACITY.toFloat())
        return bitmap
    }

    /**
     * Renders the elevation box alone onto a transparent bitmap at 1 px per logical unit, for
     * verifying that a pause or a gap between GPX segments is never drawn across.
     */
    private fun renderElevationBoxBitmap(shape: WalkShareElevationShape, colorArgb: Int, metric: Float = 1f): Bitmap {
        val drawing = WalkShareBoxDrawing.Elevation(
            metric = metric,
            style = WalkShareBoxStyle.BARE,
            shape = shape,
            colors = WalkShareTrailColors(
                lineArgb = colorArgb,
                casingArgb = withAlpha(Color.BLACK, WalkShareLineColors.DARK_CASING_OPACITY)
            )
        )
        val bitmap = createBitmap(
            ceil(drawing.size.width).toInt().coerceAtLeast(1),
            ceil(drawing.size.height).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        drawing.draw(Canvas(bitmap), WalkShareLayout.BACKING_OPACITY.toFloat())
        return bitmap
    }

    private val captions: Map<WalkShareStat, String> = mapOf(
        WalkShareStat.DISTANCE to "Distance",
        WalkShareStat.ASCENT to "Ascent",
        WalkShareStat.TIME to "Time",
        WalkShareStat.SPEED to "Avg Speed",
        WalkShareStat.DESCENT to "Descent",
        WalkShareStat.COMPLETION to "Completed"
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
        showsRoute: Boolean = true,
        ground: WalkShareGround? = null,
        elevation: WalkShareElevationShape = WalkShareElevationShape.Empty,
        icon: Drawable? = null
    ): WalkShareRenderInput = WalkShareRenderInput(
        photo = photo,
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
        shape = WalkShareRouteShape(
            trail = listOf(listOf(WalkSharePoint(0.0, 0.0), WalkSharePoint(1.0, 1.0))),
            walked = emptyList()
        ),
        tintColorArgb = Color.rgb(46, 125, 50),
        layout = layout,
        photoFrame = WalkSharePhotoFrame(),
        distanceUnit = DistanceUnit.METRIC,
        statCaptions = captions,
        untitledHike = "Hike",
        wordmarkText = "OpenHikes",
        wordmarkIcon = icon,
        showsRoute = showsRoute,
        elevation = elevation,
        ground = ground,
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
                        WalkShareStat.DESCENT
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

    /**
     * The figures' card backing is as dark as the picture under it needs: over white, dark enough
     * to bring it to the legible ground; over a dark picture, only the light tint.
     */
    @Test
    fun theFiguresCardBackingDarkensAsFarAsThePictureUnderItNeeds() {
        val layout = WalkShareLayout.Standard.copy(statsStyle = WalkShareBoxStyle.CARD)
        fun backingRed(photoArgb: Int, readsGround: Boolean): Int {
            val photo = solidPhoto(photoArgb)
            val ground = if (readsGround) WalkShareGroundReader.read(photo) else null
            val rendered = WalkShareCardRenderer.renderBitmap(
                renderInput(photo, layout, showsRoute = false, ground = ground)
            )
            photo.recycle()
            // Inside the backing's bottom padding, clear of its corner and of any letter.
            val unit = rendered.width / WalkShareLayout.REFERENCE_WIDTH
            val margin = rendered.width * WalkShareLayout.EDGE_MARGIN
            val bottom = rendered.height * (1.0 - WalkShareLayout.WORDMARK_BAND)
            val x = (margin + WalkShareCardMetrics.CARD_CORNER_RADIUS * 2 * unit).roundToInt()
            val y = (bottom - WalkShareCardMetrics.CARD_PADDING / 3.0 * unit).roundToInt()
            return Color.red(rendered.getPixel(x, y)).also { rendered.recycle() }
        }

        val legible = (255 * WalkShareScrim.LEGIBLE_GROUND).roundToInt()
        assertThat(abs(backingRed(Color.WHITE, readsGround = true) - legible)).isAtMost(4)
        // Not read, it keeps the light tint, as a dark photograph does.
        val light = (255 * (1.0 - WalkShareLayout.BACKING_OPACITY)).roundToInt()
        assertThat(abs(backingRed(Color.WHITE, readsGround = false) - light)).isAtMost(4)
        val darkGray = Color.rgb(60, 60, 60)
        val lightOnDark = (60 * (1.0 - WalkShareLayout.BACKING_OPACITY)).roundToInt()
        assertThat(abs(backingRed(darkGray, readsGround = true) - lightOnDark)).isAtMost(3)
    }

    @Test
    fun theSignatureIsTheAppsIconBesideItsName() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val icon = requireNotNull(WalkShareAppMark.create(context))
        val photo = solidPhoto(Color.BLACK)
        val rendered = WalkShareCardRenderer.renderBitmap(renderInput(photo, showsRoute = false, icon = icon))
        photo.recycle()

        val middle = (rendered.height * (1.0 - WalkShareLayout.WORDMARK_BAND / 2.0)).roundToInt()
        val trailPixels = (middle - 6..middle + 6).sumOf { y ->
            (0 until rendered.width).count { x ->
                val pixel = rendered.getPixel(x, y)
                Color.red(pixel) > 160 && Color.blue(pixel) < 110
            }
        }
        rendered.recycle()

        // The icon is drawn in its own colors: the trail across its sphere is warm where it climbs,
        // which nothing else on a black card with a white name is.
        assertThat(trailPixels).isGreaterThan(20)
    }

    @Test
    fun aPreviewSmallerThanTheReferenceCardGivesTheIconThePixelsItCovers() {
        val card = WalkShareCardGeometry.referenceCanvas(WalkShareFormat.STORY)
        // 0.46 is a landscape preview on a screen of one pixel to a dp; 3 is the picture that is sent.
        for (pixelScale in listOf(0.46f, 1f, 3f)) {
            val icon = FilledIcon(Color.MAGENTA)
            val preview = createBitmap(
                (card.width * pixelScale).roundToInt(),
                (card.height * pixelScale).roundToInt()
            )
            Canvas(preview).withScale(pixelScale, pixelScale) {
                WalkShareWordmarkPainter.draw(this, icon, "OpenHikes", card, pixelScale)
            }
            val side = WalkShareCardMetrics.WORDMARK_ICON_SIZE * WalkShareWordmarkPainter.signatureUnit(card) *
                pixelScale

            // Asked for those pixels, the icon reduces itself to them. Asked for more, the canvas
            // would reduce it again in one long step, which a line as thin as its rim does not survive.
            assertThat(icon.bounds.width()).isEqualTo(side.roundToInt())
            assertThat(icon.bounds.height()).isEqualTo(side.roundToInt())
            // And it still covers its square on the card, under the hairline round it.
            val y = (preview.height * (1.0 - WalkShareLayout.WORDMARK_BAND / 2.0)).roundToInt()
            val covered = (0 until preview.width).count { x ->
                val pixel = preview.getPixel(x, y)
                Color.alpha(pixel) > 127 && Color.red(pixel) > 200 && Color.green(pixel) < 100
            }
            assertThat(abs(covered - side)).isAtMost(1.5f)
            preview.recycle()
        }
    }

    @Test
    fun theElevationBoxLeavesAPauseAsAGap() {
        val shape = WalkShareElevationShape(
            profile = listOf(
                listOf(WalkSharePoint(0.0, 1.0), WalkSharePoint(0.4, 0.0)),
                listOf(WalkSharePoint(0.6, 0.0), WalkSharePoint(1.0, 1.0))
            ),
            walked = emptyList()
        )
        val bitmap = renderElevationBoxBitmap(shape, Color.WHITE, metric = 2f)
        val padding = WalkShareCardMetrics.BARE_PADDING * 2f
        val width = WalkShareCardMetrics.ELEVATION_WIDTH * 2f
        fun column(share: Float): List<Int> {
            val x = (padding + share * width).roundToInt()
            return (0 until bitmap.height).map { y -> Color.alpha(bitmap.getPixel(x, y)) }
        }

        assertThat(column(0.5f).max()).isEqualTo(0)
        assertThat(column(0.35f).max()).isGreaterThan(200)
        assertThat(column(0.75f).max()).isGreaterThan(200)
        bitmap.recycle()
    }

    @Test
    fun theProfileIsDrawnOnlyWhereTheTrailHasHeightsAndTheHikerShowsIt() {
        val profile = WalkShareElevationShape(
            profile = listOf(listOf(WalkSharePoint(0.0, 1.0), WalkSharePoint(1.0, 0.0))),
            walked = emptyList()
        )
        val shown = WalkShareLayout.Standard.withHidden(WalkShareWidget.ELEVATION, isHidden = false)
        // The profile's standard place is the top left corner.
        val margin = (1080 * WalkShareLayout.EDGE_MARGIN).roundToInt()
        val unit = 1080 / WalkShareLayout.REFERENCE_WIDTH
        val probeX = (margin + (WalkShareCardMetrics.ELEVATION_WIDTH * 0.95f) * unit).roundToInt()
        val probeY = (margin + (WalkShareCardMetrics.ELEVATION_HEIGHT - 4f) * unit).roundToInt()
        fun probe(layout: WalkShareLayout, elevation: WalkShareElevationShape): Int {
            val photo = solidPhoto()
            val rendered = WalkShareCardRenderer.renderBitmap(
                renderInput(photo, layout, showsRoute = false, elevation = elevation)
            )
            photo.recycle()
            return rendered.getPixel(probeX, probeY).also { rendered.recycle() }
        }

        assertThat(probe(shown, profile)).isNotEqualTo(tealArgb)
        assertThat(probe(WalkShareLayout.Standard, profile)).isEqualTo(tealArgb)
        assertThat(probe(shown, WalkShareElevationShape.Empty)).isEqualTo(tealArgb)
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
            val bitmap = renderRouteBoxBitmap(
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

    /** An icon that fills the bounds it is given. */
    private class FilledIcon(argb: Int) : Drawable() {
        private val paint = Paint().apply { color = argb }

        override fun draw(canvas: Canvas) = canvas.drawRect(bounds, paint)

        override fun setAlpha(alpha: Int) = Unit

        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }
}
