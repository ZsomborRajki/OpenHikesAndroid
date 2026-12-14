package app.openhikes.core.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.hikingroutes.DrawnRouteSquare
import app.openhikes.core.common.hikingroutes.RouteSquareFile
import app.openhikes.core.model.Mercator
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.RouteNetwork
import com.android.tools.screenshot.PreviewTest
import kotlin.math.hypot
import kotlin.math.pow

/*
 * The hiking-routes layer's look, as its render plan asks MapLibre for it: every stroke layer of a
 * camera zoom, in stacking order, with its color, width and dash, and each line's row of signs from
 * the renderer MapLibre's missing images are drawn by, over the OpenHikes light and dark grounds.
 * MapLibre itself does not draw in a screenshot test, so the strokes are laid down on a canvas the
 * way MapLibre lays down a line layer; a change to the plan or to a sign shows here.
 */

@PreviewTest
@Preview(name = "Hiking Routes Light", showBackground = true, widthDp = 360, heightDp = 620)
@Composable
fun HikingRoutesLightPreview() {
    HikingRoutesLook(paletteId = OpenHikesVectorPaletteId.CARTO_LIGHT)
}

@PreviewTest
@Preview(name = "Hiking Routes Dark", showBackground = true, widthDp = 360, heightDp = 620)
@Composable
fun HikingRoutesDarkPreview() {
    HikingRoutesLook(paletteId = OpenHikesVectorPaletteId.DARK)
}

@Composable
private fun HikingRoutesLook(paletteId: OpenHikesVectorPaletteId) {
    val ground = openHikesVectorPaletteFor(paletteId).earth
    val square = remember { DrawnRouteSquare.from(thumsee) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // The whole valley at camera zoom 11, where the local routes are a hairline on a pale band.
        HikingRoutesPanel(square, ground, cameraZoom = 11.0, center = 47.7235 to 12.8600)
        // The lake at camera zoom 13, every network at its full width.
        HikingRoutesPanel(square, ground, cameraZoom = 13.5, center = 47.7230 to 12.8350)
    }
}

@Composable
private fun HikingRoutesPanel(square: DrawnRouteSquare, ground: Color, cameraZoom: Double, center: Pair<Double, Double>) {
    val density = LocalDensity.current.density
    val renderer = remember(density) { HikingRouteSignRenderer(density) }
    val strokes = HikingRoutesRenderPlan.strokeLayers.filter { cameraZoom >= it.minZoom && cameraZoom < it.maxZoom }
    val signLayer = HikingRoutesRenderPlan.signLayers.single { cameraZoom >= it.minZoom && cameraZoom < it.maxZoom }
    val signs = remember(square, signLayer, renderer) {
        square.lines.map { line ->
            HikingRoutesTileFeatures.signRow(square, line, signLayer.minimumNetwork)
                ?.let { renderer.render(it).asImageBitmap() }
        }
    }
    Canvas(modifier = Modifier.fillMaxWidth().height(306.dp).clipToBounds()) {
        drawRect(ground)
        val project = projection(cameraZoom, center)
        for (stroke in strokes) {
            for (line in square.lines.filter { it.networks.bits in stroke.networkMasks }) {
                drawLine(line, stroke, project)
            }
        }
        square.lines.forEachIndexed { index, line ->
            val image = signs[index] ?: return@forEachIndexed
            val middle = middleOf(line, project)
            drawImage(image, topLeft = Offset(middle.x - image.width / 2f, middle.y - image.height / 2f))
        }
    }
}

private fun DrawScope.projection(cameraZoom: Double, center: Pair<Double, Double>): (Double, Double) -> Offset {
    val worldPx = TILE_SIZE_DP * 2.0.pow(cameraZoom) * density
    val centerX = Mercator.unitX(center.second)
    val centerY = Mercator.unitY(center.first)
    return { latitude, longitude ->
        Offset(
            x = ((Mercator.unitX(longitude) - centerX) * worldPx + size.width / 2).toFloat(),
            y = ((Mercator.unitY(latitude) - centerY) * worldPx + size.height / 2).toFloat()
        )
    }
}

private fun DrawScope.drawLine(
    line: DrawnRouteSquare.Line,
    stroke: HikingRouteStrokeLayer,
    project: (Double, Double) -> Offset
) {
    val path = Path()
    for (index in 0 until line.size) {
        val point = project(line.latitudes[index], line.longitudes[index])
        if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
    }
    val width = stroke.widthDp.dp.toPx()
    drawPath(
        path = path,
        color = Color(stroke.color),
        style = Stroke(
            width = width,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = stroke.dashInWidths?.let { dash -> PathEffect.dashPathEffect(dash.map { it * width }.toFloatArray()) }
        )
    )
}

/** Where a sign stands on a line in this picture: halfway along it. */
private fun middleOf(line: DrawnRouteSquare.Line, project: (Double, Double) -> Offset): IntOffset {
    val points = (0 until line.size).map { project(line.latitudes[it], line.longitudes[it]) }
    val steps = points.zipWithNext { from, to -> hypot(to.x - from.x, to.y - from.y) }
    var remaining = steps.sum() / 2
    for ((index, step) in steps.withIndex()) {
        if (remaining <= step) {
            val share = if (step > 0f) remaining / step else 0f
            val from = points[index]
            val to = points[index + 1]
            return IntOffset((from.x + (to.x - from.x) * share).toInt(), (from.y + (to.y - from.y) * share).toInt())
        }
        remaining -= step
    }
    return IntOffset(points.last().x.toInt(), points.last().y.toInt())
}

private const val TILE_SIZE_DP = 512.0

private fun point(latitude: Double, longitude: Double) =
    RouteSquareFile.Point(Math.round(latitude * 1_000_000).toInt(), Math.round(longitude * 1_000_000).toInt())

private fun line(network: RouteNetwork, routes: List<Int>, vararg points: Pair<Double, Double>) =
    RouteSquareFile.Line(network, routes, points.map { (latitude, longitude) -> point(latitude, longitude) })

/** By Thumsee: an E-path along a national route, a regional route along it and alone, a local loop, an untagged route. */
private val thumsee = RouteSquareFile(
    coordinateScale = 1_000_000,
    routes = listOf(
        RouteSquareFile.Route(9_001, mapOf("name" to "E4 Alpine", "network" to "iwn", "ref" to "E4")),
        RouteSquareFile.Route(9_002, mapOf("name" to "Maximiliansweg", "network" to "nwn", "ref" to "M")),
        RouteSquareFile.Route(9_003, mapOf("name" to "Saalachtal", "network" to "rwn", "ref" to "412")),
        RouteSquareFile.Route(9_004, mapOf("name" to "Thumsee Rundweg", "network" to "lwn", "ref" to "T1")),
        RouteSquareFile.Route(9_005, mapOf("name" to "Seeweg"))
    ),
    lines = listOf(
        line(RouteNetwork.INTERNATIONAL, listOf(0, 1), 47.7050 to 12.8000, 47.7120 to 12.8150, 47.7180 to 12.8300),
        line(RouteNetwork.INTERNATIONAL, listOf(0, 1), 47.7300 to 12.8600, 47.7230 to 12.8450, 47.7180 to 12.8300),
        line(RouteNetwork.NATIONAL, listOf(1, 2), 47.7300 to 12.8600, 47.7360 to 12.8750, 47.7420 to 12.8900),
        line(RouteNetwork.REGIONAL, listOf(2), 47.7420 to 12.8900, 47.7380 to 12.9050, 47.7300 to 12.9200),
        line(RouteNetwork.LOCAL, listOf(3), 47.7180 to 12.8300, 47.7240 to 12.8250, 47.7280 to 12.8350, 47.7230 to 12.8450),
        line(RouteNetwork.LOCAL, listOf(3, 4), 47.7230 to 12.8450, 47.7200 to 12.8400),
        line(RouteNetwork.OTHER, listOf(4), 47.7200 to 12.8400, 47.7150 to 12.8420, 47.7100 to 12.8380)
    )
)
