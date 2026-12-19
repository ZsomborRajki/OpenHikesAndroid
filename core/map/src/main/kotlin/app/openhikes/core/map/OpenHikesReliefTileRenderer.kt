package app.openhikes.core.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.ReliefContourFigures
import app.openhikes.core.model.ReliefContours
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.ReliefShading
import app.openhikes.core.model.TileAddress
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The hillshade look a relief [style] is shaded in: the tint and strength of its shadows and its
 * sunlit slopes, laid over the map's ground as a raster layer.
 */
internal fun reliefShadingLook(style: MapReliefStyle): ReliefShading.Look = when (style) {
    MapReliefStyle.LIGHT -> ReliefShading.Look.LIGHT
    MapReliefStyle.DARK -> ReliefShading.Look.DARK_OVERLAY
}

/**
 * Off-main Android [Bitmap]/[Canvas] renderer converting sampled [ReliefHeights] into:
 * 1. Seam-free 256×256 RGBA PNG hillshading tiles scaled smoothly from the margin-padded grid.
 * 2. Crisp 1024×1024 transparent hi-DPI contour elevation figure tiles (2× for 512 dp MapLibre
 *    tiles) curved along index/plain contour lines with ground-tinted halos.
 */
@Singleton
internal class OpenHikesReliefTileRenderer @Inject constructor() {
    /**
     * Renders a 256×256 PNG hillshading tile for [heights] using [style].
     */
    fun renderShadingPng(heights: ReliefHeights, style: MapReliefStyle): ByteArray {
        val rgba = ReliefShading.renderPremultipliedRgba(heights, reliefShadingLook(style))
        val gridWidth = heights.width
        val rawBitmap = createBitmap(gridWidth, gridWidth, Bitmap.Config.ARGB_8888)
        rawBitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
        val output = createBitmap(SHADING_TILE_PX, SHADING_TILE_PX, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(output)
            val src = Rect(
                heights.margin,
                heights.margin,
                heights.margin + heights.side,
                heights.margin + heights.side
            )
            val dst = Rect(0, 0, SHADING_TILE_PX, SHADING_TILE_PX)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            canvas.drawBitmap(rawBitmap, src, dst, paint)
            return encodePng(output)
        } finally {
            rawBitmap.recycle()
            output.recycle()
        }
    }

    /**
     * Renders a 1024×1024 transparent PNG containing at most one curved contour elevation figure
     * for [tile] (matching [OpenHikesReliefContourSpec.CONTOUR_TILE_SIZE] at 2× density), or
     * returns `null` when [tile] carries no figure (outside the canonical contour zoom range,
     * unmarked chessboard tile, or no smooth in-bounds contour span near the tile's deterministic
     * mark).
     */
    fun renderContourLabelsPng(
        tile: TileAddress,
        heights: ReliefHeights,
        style: MapReliefStyle,
        unit: ReliefContours.Unit
    ): ByteArray? {
        val textPaint = createLabelTextPaint(tile.z, style)
        val placed = selectContourLabel(tile, heights, unit, textPaint)
        return if (placed == null) {
            null
        } else {
            renderFigurePng(placed, textPaint, style)
        }
    }

    private fun selectContourLabel(
        tile: TileAddress,
        heights: ReliefHeights,
        unit: ReliefContours.Unit,
        textPaint: Paint
    ): ReliefContourFigures.PlacedFigure? {
        val inLabelRange = tile.z in OpenHikesReliefContourSpec.LABEL_ZOOM_RANGE
        val runs = if (inLabelRange && ReliefContourFigures.isMarked(tile)) {
            OpenHikesReliefContourSpec.traceContours(heights = heights, unit = unit)
        } else {
            emptyList()
        }
        return if (runs.isEmpty()) {
            null
        } else {
            val sampleWidth = textPaint.measureText(SAMPLE_CONTOUR_LABEL) + LABEL_SPAN_PADDING_PX
            ReliefContourFigures.selectPlacement(
                tile = tile,
                heights = heights,
                runs = runs,
                unit = unit,
                tileSidePx = LABEL_TILE_PX.toFloat(),
                labelLengthPx = sampleWidth
            )
        }
    }

    private fun renderFigurePng(
        placed: ReliefContourFigures.PlacedFigure,
        textPaint: Paint,
        style: MapReliefStyle
    ): ByteArray {
        val output = createBitmap(LABEL_TILE_PX, LABEL_TILE_PX, Bitmap.Config.ARGB_8888)
        try {
            drawPlacedFigure(output, placed, textPaint, style)
            return encodePng(output)
        } finally {
            output.recycle()
        }
    }

    private fun drawPlacedFigure(
        bitmap: Bitmap,
        placed: ReliefContourFigures.PlacedFigure,
        textPaint: Paint,
        style: MapReliefStyle
    ) {
        val canvas = Canvas(bitmap)
        val path = Path().apply {
            val first = placed.points.first()
            moveTo(first.x, first.y)
            for (i in 1 until placed.points.size) {
                lineTo(placed.points[i].x, placed.points[i].y)
            }
        }
        val haloPaint = Paint(textPaint).apply {
            this.style = Paint.Style.STROKE
            strokeWidth = HALO_STROKE_WIDTH_PX
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            color = if (style == MapReliefStyle.DARK) DARK_HALO_ARGB else LIGHT_HALO_ARGB
        }
        val fontMetrics = textPaint.fontMetrics
        val vOffset = -(fontMetrics.ascent + fontMetrics.descent) / VERTICAL_CENTER_DIVISOR
        canvas.drawTextOnPath(placed.text, path, 0f, vOffset, haloPaint)
        canvas.drawTextOnPath(placed.text, path, 0f, vOffset, textPaint)
    }

    private fun createLabelTextPaint(zoom: Int, style: MapReliefStyle): Paint {
        val baseSize = if (zoom >= LARGE_LABEL_ZOOM) LARGE_LABEL_BASE_PX else SMALL_LABEL_BASE_PX
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = baseSize * LABEL_SCALE
            typeface = Typeface.DEFAULT
            textAlign = Paint.Align.CENTER
            color = if (style == MapReliefStyle.DARK) DARK_INK_ARGB else LIGHT_INK_ARGB
        }
    }

    private fun encodePng(bitmap: Bitmap): ByteArray {
        val stream = ByteArrayOutputStream(INITIAL_PNG_BUFFER_BYTES)
        bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, stream)
        return stream.toByteArray()
    }

    companion object {
        const val SHADING_TILE_PX = 256
        const val LABEL_TILE_PX = 1024

        private const val LABEL_SCALE = 2f
        private const val SMALL_LABEL_BASE_PX = 8.5f
        private const val LARGE_LABEL_BASE_PX = 9.5f
        private const val LARGE_LABEL_ZOOM = 16
        private const val HALO_STROKE_WIDTH_PX = 4.8f
        private const val LABEL_SPAN_PADDING_PX = 12f
        private const val VERTICAL_CENTER_DIVISOR = 2f
        private const val SAMPLE_CONTOUR_LABEL = "1800"
        private const val INITIAL_PNG_BUFFER_BYTES = 16_384
        private const val PNG_QUALITY = 100
        private const val LIGHT_INK_ARGB = 0xFF735237.toInt()
        private const val DARK_INK_ARGB = 0xFFD9BE9E.toInt()
        private const val LIGHT_HALO_ARGB = 0xE6F4F3EC.toInt()
        private const val DARK_HALO_ARGB = 0xE60F1113.toInt()
    }
}
