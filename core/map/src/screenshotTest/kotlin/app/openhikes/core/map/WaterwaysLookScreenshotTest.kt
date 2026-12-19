package app.openhikes.core.map

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryCodec
import app.openhikes.core.common.vectortile.MvtPoint
import app.openhikes.core.common.vectortile.MvtPolygon
import app.openhikes.core.common.vectortile.MvtValue
import app.openhikes.core.common.vectortile.OpenHikesWaterTileComposer
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.ReliefContours
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.ReliefShading
import app.openhikes.core.testing.WaterwayTileFixture
import com.android.tools.screenshot.PreviewTest
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin

private const val FIXTURE_ZOOM = 14
private const val PREVIEW_DP = 360
private const val GRID_SIDE = 64
private const val GRID_MARGIN = 4

@PreviewTest
@Preview(name = "Waterways Terrain Light", showBackground = true, widthDp = PREVIEW_DP, heightDp = PREVIEW_DP)
@Composable
fun WaterwaysTerrainLightPreview() {
    OpenHikesTheme(darkTheme = false) {
        WaterwaysTilePreviewCanvas(
            paletteId = OpenHikesVectorPaletteId.TERRAIN_LIGHT,
            reliefStyle = MapReliefStyle.LIGHT,
            includeExtras = true
        )
    }
}

@PreviewTest
@Preview(name = "Waterways Terrain Dark", showBackground = true, widthDp = PREVIEW_DP, heightDp = PREVIEW_DP)
@Composable
fun WaterwaysTerrainDarkPreview() {
    OpenHikesTheme(darkTheme = true) {
        WaterwaysTilePreviewCanvas(
            paletteId = OpenHikesVectorPaletteId.DARK,
            reliefStyle = MapReliefStyle.DARK,
            includeExtras = true
        )
    }
}

@PreviewTest
@Preview(
    name = "Waterways Terrain Light Missing Extras",
    showBackground = true,
    widthDp = PREVIEW_DP,
    heightDp = PREVIEW_DP
)
@Composable
fun WaterwaysTerrainLightMissingExtrasPreview() {
    OpenHikesTheme(darkTheme = false) {
        WaterwaysTilePreviewCanvas(
            paletteId = OpenHikesVectorPaletteId.TERRAIN_LIGHT,
            reliefStyle = MapReliefStyle.LIGHT,
            includeExtras = false
        )
    }
}

@Composable
private fun WaterwaysTilePreviewCanvas(
    paletteId: OpenHikesVectorPaletteId,
    reliefStyle: MapReliefStyle,
    includeExtras: Boolean
) {
    val palette = openHikesVectorPaletteFor(paletteId)
    val scene = remember(reliefStyle, includeExtras) { buildPreviewScene(reliefStyle, includeExtras) }
    val patternPainter = remember(palette.water) { IntermittentWaterPatternPainter(palette.water) }
    val poiTextColor = if (reliefStyle == MapReliefStyle.DARK) Color(0xFFE6ECF2) else Color(0xFF1F2B37)

    Box(modifier = Modifier.size(PREVIEW_DP.dp)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val scale = size.width / WaterwayTileFixture.EXTENT.toFloat()

            // 1. Ground & vegetation, 2. real hillshade & contour relief.
            drawGroundAndRelief(scene, palette, scale)

            // 3. Waterway glows, solid strokes, intermittent dashes, 3-pass culverts, water polygons.
            drawWaterLines(scene.waterLines, palette, scale)
            for (polygon in scene.waterAreas) {
                drawMvtPolygon(polygon, scale, palette.water)
            }
            drawIntermittentWaterPolygons(scene.intermittentAreas, scale, patternPainter)

            // 4. Bridges, roads, paths, hike route overlay, and POI dot strictly ABOVE waterways.
            drawAboveWaterways(palette, scale, includeExtras)
        }

        Text(
            text = "Spring",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = poiTextColor,
            modifier = Modifier.offset(x = 135.dp, y = 111.dp)
        )
        Text(
            text = "Thumsee",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = poiTextColor,
            modifier = Modifier.offset(x = 246.dp, y = 228.dp)
        )
    }
}

private fun DrawScope.drawGroundAndRelief(scene: PreviewScene, palette: OpenHikesVectorPalette, scale: Float) {
    // 1. Ground & vegetation (strictly below relief and waterways).
    drawRect(color = palette.earth)
    drawMvtPolygon(WaterwayTileFixture.FOREST_POLYGON, scale, palette.forest.copy(alpha = 0.85f))
    drawMvtPolygon(WaterwayTileFixture.MEADOW_POLYGON, scale, palette.meadow.copy(alpha = 0.85f))

    // 2. Real hillshade & contour relief.
    drawImage(
        image = scene.shadingBitmap,
        srcOffset = IntOffset(GRID_MARGIN, GRID_MARGIN),
        srcSize = IntSize(GRID_SIDE, GRID_SIDE),
        dstOffset = IntOffset.Zero,
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
    )
    for (run in scene.contours) {
        val contourColor = palette.contourLine.copy(
            alpha = if (run.isIndex) palette.contourIndexAlpha else palette.contourPlainAlpha
        )
        val strokeDp = if (run.isIndex) 0.85f else 0.45f
        val contourPath = Path()
        run.points.forEachIndexed { idx, pt ->
            val px = ((pt.x - GRID_MARGIN) / GRID_SIDE.toFloat()) * size.width
            val py = ((pt.y - GRID_MARGIN) / GRID_SIDE.toFloat()) * size.height
            if (idx == 0) contourPath.moveTo(px, py) else contourPath.lineTo(px, py)
        }
        drawPath(path = contourPath, color = contourColor, style = Stroke(width = strokeDp.dp.toPx()))
    }
}

private fun DrawScope.drawAboveWaterways(palette: OpenHikesVectorPalette, scale: Float, includeExtras: Boolean) {
    if (includeExtras) {
        drawPolyline(WaterwayTileFixture.PATH_POINTS, scale, palette.bridgeArea, 2.8f, StrokeCap.Butt)
    }
    drawPolyline(WaterwayTileFixture.ROAD_POINTS, scale, palette.roadCasing, 2.4f, StrokeCap.Round)
    drawPolyline(WaterwayTileFixture.ROAD_POINTS, scale, palette.roadSurface, 1.5f, StrokeCap.Round)
    if (includeExtras) {
        drawDashedPolyline(
            points = WaterwayTileFixture.PATH_POINTS,
            scale = scale,
            color = palette.footpath,
            stroke = DashedStroke(widthDp = 1.2f, dashDp = 2.2f, gapDp = 1.6f, cap = StrokeCap.Round)
        )
    }
    val hikeOverlayColor = Color(0xFF0B8F6A)
    drawPolyline(
        points = listOf(MvtPoint(700, 1900), MvtPoint(1400, 1600), MvtPoint(2200, 1300)),
        scale = scale,
        color = hikeOverlayColor.copy(alpha = 0.32f),
        widthDp = 4.2f,
        cap = StrokeCap.Round
    )

    val springPx = Offset(
        WaterwayTileFixture.SPRING_POINT.x * scale,
        WaterwayTileFixture.SPRING_POINT.y * scale
    )
    drawCircle(color = palette.poiHalo, radius = 5.dp.toPx(), center = springPx)
    drawCircle(color = palette.poiWater, radius = 3.2.dp.toPx(), center = springPx)
}

private fun DrawScope.drawWaterLines(waterLines: List<MvtFeature>, palette: OpenHikesVectorPalette, scale: Float) {
    val lines = waterLines.mapNotNull { feature ->
        val kind = (feature.properties[OpenHikesWaterTileComposer.PROP_KIND] as? MvtValue.Text)?.value
            ?: return@mapNotNull null
        val intermittent = (feature.properties[OpenHikesWaterTileComposer.PROP_INTERMITTENT] as? MvtValue.Bool)?.value
            ?: false
        val culvert = (feature.properties[OpenHikesWaterTileComposer.PROP_CULVERT] as? MvtValue.Bool)?.value
            ?: false
        val polylines = MvtGeometryCodec.decodeLines(feature.geometry)
        DecodedWaterLine(kind, intermittent, culvert, polylines)
    }
    drawWaterGlows(lines.filter { !it.culvert }, palette, scale)
    drawOpenWaterLines(lines.filter { !it.intermittent && !it.culvert }, palette, scale)
    drawIntermittentWaterLines(lines.filter { it.intermittent && !it.culvert }, palette, scale)
    drawCulverts(lines.filter { it.culvert }, palette, scale)
}

/** Glows under open & seasonal reaches (never culverts at z14 or rivers). */
private fun DrawScope.drawWaterGlows(lines: List<DecodedWaterLine>, palette: OpenHikesVectorPalette, scale: Float) {
    for (line in lines) {
        val glow = OpenHikesWaterRenderPlan.glowSpec(line.kind, FIXTURE_ZOOM) ?: continue
        val glowColor = palette.waterGlow.copy(alpha = glow.alpha)
        for (poly in line.polylines) {
            if (line.intermittent) {
                drawDashedPolyline(
                    points = poly,
                    scale = scale,
                    color = glowColor,
                    stroke = DashedStroke(glow.widthDp, glow.dashDp, glow.gapDp, StrokeCap.Butt)
                )
            } else {
                drawPolyline(poly, scale, glowColor, glow.widthDp, StrokeCap.Round)
            }
        }
    }
}

/** Solid open reaches. */
private fun DrawScope.drawOpenWaterLines(lines: List<DecodedWaterLine>, palette: OpenHikesVectorPalette, scale: Float) {
    for (line in lines) {
        val width = OpenHikesWaterRenderPlan.widthDp(line.kind, FIXTURE_ZOOM) ?: continue
        for (poly in line.polylines) {
            drawPolyline(poly, scale, palette.water, width, StrokeCap.Round)
        }
    }
}

/** Intermittent dashed reaches. */
private fun DrawScope.drawIntermittentWaterLines(
    lines: List<DecodedWaterLine>,
    palette: OpenHikesVectorPalette,
    scale: Float
) {
    for (line in lines) {
        val dash = OpenHikesWaterRenderPlan.intermittentDash(line.kind, FIXTURE_ZOOM) ?: continue
        for (poly in line.polylines) {
            drawDashedPolyline(
                points = poly,
                scale = scale,
                color = palette.water,
                stroke = DashedStroke(dash.widthDp, dash.dashDp, dash.gapDp, StrokeCap.Butt)
            )
        }
    }
}

/** 3-pass culverts. */
private fun DrawScope.drawCulverts(lines: List<DecodedWaterLine>, palette: OpenHikesVectorPalette, scale: Float) {
    for (line in lines) {
        val culvert = OpenHikesWaterRenderPlan.culvertSpec(line.kind, FIXTURE_ZOOM) ?: continue
        for (poly in line.polylines) {
            drawPolyline(poly, scale, palette.waterTunnelFill, culvert.outerWidthDp, StrokeCap.Butt)
            drawDashedPolyline(
                points = poly,
                scale = scale,
                color = palette.water,
                stroke = DashedStroke(culvert.outerWidthDp, culvert.dashDp, culvert.gapDp, StrokeCap.Butt)
            )
            if (culvert.innerWidthDp > 0f) {
                drawPolyline(poly, scale, palette.waterTunnelFill, culvert.innerWidthDp, StrokeCap.Butt)
            }
        }
    }
}

private fun DrawScope.drawMvtPolygon(polygon: MvtPolygon, scale: Float, color: Color) {
    drawPath(path = polygon.toComposePath(scale), color = color)
}

private fun DrawScope.drawIntermittentWaterPolygons(
    polygons: List<MvtPolygon>,
    scale: Float,
    painter: IntermittentWaterPatternPainter
) {
    if (polygons.isEmpty()) return
    val tilePx = IntermittentWaterPatternPainter.PATTERN_SIZE_DP.dp.toPx()
    val cols = ceil(size.width / tilePx).toInt()
    val rows = ceil(size.height / tilePx).toInt()
    for (polygon in polygons) {
        clipPath(polygon.toComposePath(scale)) {
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    translate(left = c * tilePx, top = r * tilePx) {
                        with(painter) {
                            draw(size = Size(tilePx, tilePx))
                        }
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawPolyline(points: List<MvtPoint>, scale: Float, color: Color, widthDp: Float, cap: StrokeCap) {
    if (points.size < 2) return
    drawPath(
        path = points.toComposePath(scale),
        color = color,
        style = Stroke(width = widthDp.dp.toPx(), cap = cap, join = StrokeJoin.Round)
    )
}

private fun DrawScope.drawDashedPolyline(points: List<MvtPoint>, scale: Float, color: Color, stroke: DashedStroke) {
    if (points.size < 2) return
    drawPath(
        path = points.toComposePath(scale),
        color = color,
        style = Stroke(
            width = stroke.widthDp.dp.toPx(),
            cap = stroke.cap,
            join = StrokeJoin.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(stroke.dashDp.dp.toPx(), stroke.gapDp.dp.toPx()), 0f)
        )
    )
}

/** A dashed line's width, dash and gap in dp, and its caps. */
private class DashedStroke(val widthDp: Float, val dashDp: Float, val gapDp: Float, val cap: StrokeCap)

private fun List<MvtPoint>.toComposePath(scale: Float): Path = Path().apply {
    forEachIndexed { index, pt ->
        val x = pt.x * scale
        val y = pt.y * scale
        if (index == 0) moveTo(x, y) else lineTo(x, y)
    }
}

private fun MvtPolygon.toComposePath(scale: Float): Path = Path().apply {
    outer.forEachIndexed { index, pt ->
        val x = pt.x * scale
        val y = pt.y * scale
        if (index == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
    for (hole in holes) {
        hole.forEachIndexed { index, pt ->
            val x = pt.x * scale
            val y = pt.y * scale
            if (index == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
}

private data class DecodedWaterLine(
    val kind: String,
    val intermittent: Boolean,
    val culvert: Boolean,
    val polylines: List<List<MvtPoint>>
)

private data class PreviewScene(
    val shadingBitmap: ImageBitmap,
    val contours: List<ReliefContours.Run>,
    val waterAreas: List<MvtPolygon>,
    val intermittentAreas: List<MvtPolygon>,
    val waterLines: List<MvtFeature>
)

private fun buildPreviewScene(reliefStyle: MapReliefStyle, includeExtras: Boolean): PreviewScene {
    val frame = ReliefHeights.Frame(tile = WaterwayTileFixture.TILE_ADDRESS, side = GRID_SIDE, margin = GRID_MARGIN)
    val width = frame.width
    val elevations = FloatArray(width * width)
    for (r in 0 until width) {
        val ny = (r - GRID_MARGIN).toFloat() / GRID_SIDE.toFloat()
        for (c in 0 until width) {
            val nx = (c - GRID_MARGIN).toFloat() / GRID_SIDE.toFloat()
            val ridge = (1f - nx) * 260f + (1f - ny) * 200f
            val undulation = sin(nx * 5f) * 30f + sin(ny * 4f) * 25f
            elevations[r * width + c] = 520f + ridge + undulation
        }
    }
    val heights = ReliefHeights(
        tile = WaterwayTileFixture.TILE_ADDRESS,
        side = GRID_SIDE,
        margin = GRID_MARGIN,
        heights = elevations,
        broad = elevations,
        metersPerSample = FloatArray(width) { row -> frame.metersPerSample(row).toFloat() }
    )
    val look = when (reliefStyle) {
        MapReliefStyle.LIGHT -> ReliefShading.Look.LIGHT
        MapReliefStyle.DARK -> ReliefShading.Look.DARK_OVERLAY
    }
    val rgba = ReliefShading.renderPremultipliedRgba(heights, look)
    val bitmap = Bitmap.createBitmap(width, width, Bitmap.Config.ARGB_8888)
    bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
    val contours = OpenHikesReliefContourSpec.traceContours(heights = heights, unit = ReliefContours.Unit.METERS)

    val composedBytes = OpenHikesWaterTileComposer.compose(
        tileZoom = FIXTURE_ZOOM,
        basemapBytes = WaterwayTileFixture.basemapTileBytes(),
        extrasBytes = if (includeExtras) WaterwayTileFixture.extrasTileBytes() else null
    )
    val decoded = MapboxVectorTile.decode(composedBytes)
    val waterAreas = decoded.layers[OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS]
        ?.features
        ?.flatMap { MvtGeometryCodec.decodePolygons(it.geometry) }
        .orEmpty()
    val intermittentAreas = decoded.layers[OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS]
        ?.features
        ?.flatMap { MvtGeometryCodec.decodePolygons(it.geometry) }
        .orEmpty()
    val waterLines = decoded.layers[OpenHikesWaterTileComposer.OUTPUT_WATER_LINES]?.features.orEmpty()

    return PreviewScene(
        shadingBitmap = bitmap.asImageBitmap(),
        contours = contours,
        waterAreas = waterAreas,
        intermittentAreas = intermittentAreas,
        waterLines = waterLines
    )
}
