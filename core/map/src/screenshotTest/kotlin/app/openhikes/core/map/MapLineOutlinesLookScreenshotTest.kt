package app.openhikes.core.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteLinePattern
import com.android.tools.screenshot.PreviewTest
import kotlin.math.roundToInt

/*
 * The lines whose outline the map picks, as the map paints them over bands of its land, forest and
 * water, with the phone in the opposite theme. MapLibre itself does not draw in a screenshot test,
 * so each line's border and stroke are laid down from its render plan, border first, as MapLibre
 * stacks them. Top to bottom: a library line, a shared hike faded, the shared hike previewed, the
 * selected hike with no border picked, the selected hike with black picked, and the trail being
 * drawn. All but the picked black are outlined in black over a light map and white over a dark one.
 */

@PreviewTest
@Preview(name = "Line Outlines Light Map", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun MapLineOutlinesLightMapPreview() {
    MapLineOutlinesLook(style = MapStyleCatalog.openHikes, phoneIsDark = true)
}

@PreviewTest
@Preview(name = "Line Outlines Dark Map", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun MapLineOutlinesDarkMapPreview() {
    MapLineOutlinesLook(style = MapStyleCatalog.openHikesDark, phoneIsDark = false)
}

@Composable
private fun MapLineOutlinesLook(style: MapStyle, phoneIsDark: Boolean) {
    OpenHikesTheme(darkTheme = phoneIsDark, dynamicColor = false) {
        val outline = mapBackdropFor(style).lineOutline()
        val palette = style.vectorPalette?.let(::openHikesVectorPaletteFor) ?: OpenHikesCartoLightPalette
        val lines = remember(outline) { sampleLines(outline) }
        Canvas(modifier = Modifier.fillMaxSize()) {
            val grounds = listOf(palette.earth, palette.forest, palette.water)
            val bandWidth = (size.width / grounds.size).roundToInt().toFloat()
            grounds.forEachIndexed { index, color ->
                val left = index * bandWidth
                val right = if (index == grounds.lastIndex) size.width else left + bandWidth
                drawRect(color, topLeft = Offset(left, 0f), size = Size(right - left, size.height))
            }
            val rowHeight = size.height / (lines.size + 1)
            lines.forEachIndexed { index, line ->
                drawSampleLine(line, centerY = rowHeight * (index + 1))
            }
        }
    }
}

/** One line as the map draws it: a border under a stroke. */
private data class SampleLine(
    val lineColor: Color,
    val lineWidthDp: Float,
    val lineOpacity: Float,
    val borderColor: Color?,
    val borderWidthDp: Float?,
    val borderOpacity: Float = lineOpacity
)

private fun sampleLines(outline: MapLineOutline): List<SampleLine> {
    val (libraryBorder, libraryLine) = libraryLineLayerSpecs(outline)
    val community = listOf(false, true).map { isPreviewed ->
        buildCommunityRouteRenderPlan(
            MapCommunityRouteItem("listing", SampleRun, tintHex = "#1E64B4", isPreviewed = isPreviewed),
            outline,
            fallbackTint = Color.Green
        )
    }
    val hikes = listOf(RouteBorder.NONE_HEX, RouteBorder.BLACK_HEX).map { borderHex ->
        buildWalkedRouteRenderPlan(selectedHike(borderHex), outline)
    }
    return buildList {
        add(
            SampleLine(
                lineColor = Color(0xFFD85A17),
                lineWidthDp = libraryLine.widthDp,
                lineOpacity = libraryLine.opacity,
                borderColor = libraryBorder.color,
                borderWidthDp = libraryBorder.widthDp,
                borderOpacity = libraryBorder.opacity
            )
        )
        community.forEach { plan ->
            add(
                SampleLine(plan.lineColor, plan.lineWidth.value, plan.opacity, plan.borderColor, plan.borderWidth.value)
            )
        }
        hikes.forEach { plan ->
            add(SampleLine(plan.lineColor, plan.lineWidthDp, 1f, plan.borderColor, plan.borderWidthDp))
        }
        add(
            SampleLine(
                lineColor = TrailDraftAccentColor,
                lineWidthDp = TRAIL_DRAFT_LEG_STROKE_WIDTH_DP,
                lineOpacity = 1f,
                borderColor = outline.color,
                borderWidthDp = TRAIL_DRAFT_LEG_BORDER_WIDTH_DP,
                borderOpacity = TRAIL_DRAFT_LEG_BORDER_OPACITY
            )
        )
    }
}

private fun selectedHike(borderHex: String) = MapRouteOverlay(
    hikeId = HikeId("selected"),
    walkedSegments = listOf(SampleRun),
    pausedSegments = emptyList(),
    tintHex = "#7845A8",
    borderHex = borderHex,
    widthDp = 4f,
    linePattern = RouteLinePattern.SOLID,
    isSelected = true
)

/** Level, pixel-aligned bands, so the golden holds on every renderer. */
private fun DrawScope.drawSampleLine(line: SampleLine, centerY: Float) {
    val left = (size.width * MARGIN).roundToInt().toFloat()
    val width = (size.width * (1 - 2 * MARGIN)).roundToInt().toFloat()
    fun band(color: Color, widthDp: Float, opacity: Float) {
        val height = widthDp.dp.toPx().roundToInt().coerceAtLeast(1).toFloat()
        val top = (centerY - height / 2).roundToInt().toFloat()
        drawRect(color, topLeft = Offset(left, top), size = Size(width, height), alpha = opacity)
    }
    if (line.borderColor != null && line.borderWidthDp != null) {
        band(line.borderColor, line.borderWidthDp, line.borderOpacity)
    }
    band(line.lineColor, line.lineWidthDp, line.lineOpacity)
}

private val SampleRun = listOf(GeoCoordinate(47.7, 12.8), GeoCoordinate(47.71, 12.81))
private const val MARGIN = 0.06f
