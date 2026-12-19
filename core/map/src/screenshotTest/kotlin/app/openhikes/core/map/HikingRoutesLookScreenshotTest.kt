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
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.hikingroutes.DrawnRouteSquare
import app.openhikes.core.common.hikingroutes.RouteSquareFile
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.Mercator
import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteNetworkSet
import com.android.tools.screenshot.PreviewTest
import kotlin.math.floor
import kotlin.math.pow

/*
 * The hiking-routes layer's look, as its render plan asks MapLibre for it: every line layer of a
 * camera zoom for the map drawn, in stacking order (over the dark map, its casing under every
 * stroke), with its color, width and dash, and each sign where its square placed it, from the
 * renderer MapLibre's missing images are drawn by, over the OpenHikes light and dark grounds.
 * MapLibre itself does not draw in a screenshot test, so the strokes are laid down on a canvas the
 * way MapLibre lays down a line layer; a change to the plan or to a sign shows here.
 */

@PreviewTest
@Preview(name = "Hiking Routes Light", showBackground = true, widthDp = 360, heightDp = 620)
@Composable
fun HikingRoutesLightPreview() {
    HikingRoutesLook(style = MapStyleCatalog.openHikes)
}

@PreviewTest
@Preview(name = "Hiking Routes Dark", showBackground = true, widthDp = 360, heightDp = 620)
@Composable
fun HikingRoutesDarkPreview() {
    HikingRoutesLook(style = MapStyleCatalog.openHikesDark)
}

/**
 * The long routes from a continent's view to a country's, where the dark map's casing is widest
 * against its ink: each row one line as straight as a level edge, over the land and then the
 * water, on the light map above and the dark one below. The inks run as wide on both.
 */
@PreviewTest
@Preview(name = "Hiking Routes Far", showBackground = true, widthDp = 360, heightDp = 300)
@Composable
fun HikingRoutesFarPreview() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HikingRoutesRows(style = MapStyleCatalog.openHikes)
        HikingRoutesRows(style = MapStyleCatalog.openHikesDark)
    }
}

@Composable
private fun HikingRoutesRows(style: MapStyle) {
    val backdrop = mapBackdropFor(style)
    val land = backdrop.ground.first()
    val water = backdrop.ground.last()
    val lines = backdrop.hikingRoutesLines()
    Canvas(modifier = Modifier.fillMaxWidth().height((FAR_ROWS.size * FAR_ROW_DP).dp).clipToBounds()) {
        drawRect(land)
        drawRect(water, topLeft = Offset(floor(size.width / 2), 0f))
        FAR_ROWS.forEachIndexed { row, (cameraZoom, networks) ->
            val y = (row + 0.5f) * FAR_ROW_DP.dp.toPx()
            val start = Offset(-FAR_ROW_DP.dp.toPx(), y)
            val end = Offset(size.width + FAR_ROW_DP.dp.toPx(), y)
            val casings = lines.casings.filter { cameraZoom >= it.minZoom && cameraZoom < it.maxZoom }
            for (casing in casings) {
                val widthDp = casing.widthDpByMask[networks.bits] ?: continue
                drawLine(Color(casing.color), start, end, strokeWidth = widthDp.dp.toPx())
            }
            val strokes = lines.strokes.filter { cameraZoom >= it.minZoom && cameraZoom < it.maxZoom }
            for (stroke in strokes.filter { networks.bits in it.networkMasks }) {
                drawLine(Color(stroke.color), start, end, strokeWidth = stroke.widthDp.dp.toPx())
            }
        }
    }
}

/** The rows: a camera zoom and the networks of one line. */
private val FAR_ROWS: List<Pair<Float, RouteNetworkSet>> = listOf(
    6f to RouteNetworkSet.NATIONAL,
    6f to RouteNetworkSet.INTERNATIONAL,
    8f to RouteNetworkSet.NATIONAL,
    8f to RouteNetworkSet.INTERNATIONAL,
    8f to RouteNetworkSet.INTERNATIONAL + RouteNetworkSet.NATIONAL,
    9f to RouteNetworkSet.NATIONAL,
    9f to RouteNetworkSet.INTERNATIONAL,
    9f to RouteNetworkSet.REGIONAL
)

private const val FAR_ROW_DP = 18

@Composable
private fun HikingRoutesLook(style: MapStyle) {
    val backdrop = mapBackdropFor(style)
    val ground = backdrop.ground.first()
    val lines = backdrop.hikingRoutesLines()
    val square = remember { DrawnRouteSquare.from(thumsee) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // The whole valley at camera zoom 11, where the local routes are a hairline on a pale band.
        HikingRoutesPanel(square, ground, lines, cameraZoom = 11.0, center = 47.7235 to 12.8600)
        // The lake at camera zoom 13, every network at its full width.
        HikingRoutesPanel(square, ground, lines, cameraZoom = 13.5, center = 47.7230 to 12.8350)
    }
}

@Composable
private fun HikingRoutesPanel(
    square: DrawnRouteSquare,
    ground: Color,
    lines: HikingRoutesLinePlan,
    cameraZoom: Double,
    center: Pair<Double, Double>
) {
    val density = LocalDensity.current.density
    val renderer = remember(density) { HikingRouteSignRenderer(density) }
    val casings = lines.casings.filter { cameraZoom >= it.minZoom && cameraZoom < it.maxZoom }
    val strokes = lines.strokes.filter { cameraZoom >= it.minZoom && cameraZoom < it.maxZoom }
    val slippyZoom = floor(cameraZoom).toInt() + HikingRoutesRenderPlan.SLIPPY_ZOOM_OFFSET
    val placed = remember(square, slippyZoom, renderer) { square.waymarks(slippyZoom, renderer) }
    val images = remember(square, renderer) { square.signs.map { renderer.render(it).asImageBitmap() } }
    Canvas(modifier = Modifier.fillMaxWidth().height(306.dp).clipToBounds()) {
        drawRect(ground)
        val project = projection(cameraZoom, center)
        for (casing in casings) {
            for (line in square.lines) {
                val widthDp = casing.widthDpByMask[line.networks.bits] ?: continue
                drawLine(line, Color(casing.color), widthDp, dashInWidths = null, project)
            }
        }
        for (stroke in strokes) {
            for (line in square.lines.filter { it.networks.bits in stroke.networkMasks }) {
                drawLine(line, Color(stroke.color), stroke.widthDp, stroke.dashInWidths, project)
            }
        }
        for (index in 0 until placed.size) {
            val image = images[placed.sign(index)]
            val at = project(Mercator.latitude(placed.y(index)), Mercator.longitude(placed.x(index)))
            drawImage(image, topLeft = Offset(at.x - image.width / 2f, at.y - image.height / 2f))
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
    color: Color,
    widthDp: Float,
    dashInWidths: List<Float>?,
    project: (Double, Double) -> Offset
) {
    val path = Path()
    for (index in 0 until line.size) {
        val point = project(line.latitudes[index], line.longitudes[index])
        if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
    }
    val width = widthDp.dp.toPx()
    drawPath(
        path = path,
        color = color,
        style = Stroke(
            width = width,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = dashInWidths?.let { dash -> PathEffect.dashPathEffect(dash.map { it * width }.toFloatArray()) }
        )
    )
}

private const val TILE_SIZE_DP = 512.0

private fun point(latitude: Double, longitude: Double) =
    RouteSquareFile.Point(Math.round(latitude * 1_000_000).toInt(), Math.round(longitude * 1_000_000).toInt())

private fun line(network: RouteNetwork, routes: List<Int>, vararg points: Pair<Double, Double>) =
    RouteSquareFile.Line(network, routes, points.map { (latitude, longitude) -> point(latitude, longitude) })

/**
 * By Thumsee: an E-path along a national route, a regional route along it and alone, a local loop, an
 * untagged route.
 */
private val thumsee = RouteSquareFile(
    coordinateScale = 1_000_000,
    routes = listOf(
        RouteSquareFile.Route(9_001, mapOf("name" to "E4 Alpine", "network" to "iwn", "ref" to "E4")),
        RouteSquareFile.Route(9_002, mapOf("name" to "Maximiliansweg", "network" to "nwn", "ref" to "M")),
        RouteSquareFile.Route(9_003, mapOf("name" to "Saalachtal", "network" to "rwn", "ref" to "412")),
        RouteSquareFile.Route(
            9_004,
            mapOf("name" to "Thumsee Rundweg", "network" to "lwn", "ref" to "T1", "osmc:symbol" to "red:white:red_bar")
        ),
        RouteSquareFile.Route(9_005, mapOf("name" to "Seeweg"))
    ),
    lines = listOf(
        line(RouteNetwork.INTERNATIONAL, listOf(0, 1), 47.7050 to 12.8000, 47.7120 to 12.8150, 47.7180 to 12.8300),
        line(RouteNetwork.INTERNATIONAL, listOf(0, 1), 47.7300 to 12.8600, 47.7230 to 12.8450, 47.7180 to 12.8300),
        line(RouteNetwork.NATIONAL, listOf(1, 2), 47.7300 to 12.8600, 47.7360 to 12.8750, 47.7420 to 12.8900),
        line(RouteNetwork.REGIONAL, listOf(2), 47.7420 to 12.8900, 47.7380 to 12.9050, 47.7300 to 12.9200),
        line(
            RouteNetwork.LOCAL,
            listOf(3),
            47.7180 to 12.8300,
            47.7240 to 12.8250,
            47.7280 to 12.8350,
            47.7230 to 12.8450
        ),
        line(RouteNetwork.LOCAL, listOf(3, 4), 47.7230 to 12.8450, 47.7200 to 12.8400),
        line(RouteNetwork.OTHER, listOf(4), 47.7200 to 12.8400, 47.7150 to 12.8420, 47.7100 to 12.8380)
    )
)
