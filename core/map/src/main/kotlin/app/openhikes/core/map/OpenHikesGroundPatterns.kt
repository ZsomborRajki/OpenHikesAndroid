package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.layers.FillLayer
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.util.MaplibreComposable

/**
 * Tileable natural ground-cover pattern specifications (forest trees, wetlands, scrub, scree/rock,
 * and orchards/vineyards), drawn with native Compose [Painter]s so MapLibre tiles them globally
 * across tile boundaries without external image assets.
 */
internal object OpenHikesGroundPatternStyle {
    const val FOREST_MIN_ZOOM = 13f
    const val WETLAND_MIN_ZOOM = 10f
    const val GRASS_MIN_ZOOM = 14f
    const val GRASS_TILE_DP = 36f
    const val GRASS_OPACITY = 0.38f
    const val SCRUB_MIN_ZOOM = 13f
    const val ROCK_MIN_ZOOM = 13f
    const val ORCHARD_MIN_ZOOM = 13f

    const val FOREST_TILE_DP = 48f
    const val WETLAND_TILE_DP = 32f
    const val SCRUB_TILE_DP = 32f
    const val ROCK_TILE_DP = 32f
    const val ORCHARD_TILE_DP = 24f

    const val FOREST_OPACITY = 0.42f
    const val WETLAND_OPACITY = 0.55f
    const val SCRUB_OPACITY = 0.45f
    const val ROCK_OPACITY = 0.45f
    const val ORCHARD_OPACITY = 0.45f

    val FOREST_KINDS: List<String> = listOf("forest", "wood", "trees")
    val WETLAND_KINDS: List<String> = listOf("wetland", "mud", "marsh", "bog", "swamp")
    val GRASS_KINDS = listOf("grassland", "meadow", "pasture")
    val SCRUB_KINDS: List<String> = listOf("scrub", "shrub")
    val ROCK_KINDS: List<String> = listOf("bare_rock", "scree", "shingle")
    val ORCHARD_KINDS: List<String> = listOf("orchard", "vineyard", "plant_nursery")
}

/**
 * Subtle repeating tree pattern (alternating conifer triangles and broadleaved crowns) laid over
 * wooded areas from zoom 13.
 */
internal data class ForestPatternPainter(private val ink: Color) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        for ((fx, fy, scale) in PatternGeometry.CONIFERS) {
            drawConifer(cx = w * fx, cy = h * fy, scale = w * scale)
        }
        for ((fx, fy, radius) in PatternGeometry.BROADLEAVES) {
            drawBroadleaf(cx = w * fx, cy = h * fy, radius = w * radius)
        }
    }

    private fun DrawScope.drawConifer(cx: Float, cy: Float, scale: Float) {
        val halfBase = scale * PatternGeometry.CONIFER_HALF_BASE
        val baseY = cy + scale * PatternGeometry.CONIFER_BASE_Y
        val crown = Path().apply {
            moveTo(cx, cy - scale)
            lineTo(cx + halfBase, baseY)
            lineTo(cx - halfBase, baseY)
            close()
        }
        drawPath(path = crown, color = ink)
        drawLine(
            color = ink,
            start = Offset(cx, baseY),
            end = Offset(cx, cy + scale * PatternGeometry.CONIFER_TRUNK_END),
            strokeWidth = scale * PatternGeometry.CONIFER_TRUNK_WIDTH,
            cap = StrokeCap.Round
        )
    }

    private fun DrawScope.drawBroadleaf(cx: Float, cy: Float, radius: Float) {
        drawCircle(color = ink, radius = radius, center = Offset(cx, cy))
        drawLine(
            color = ink,
            start = Offset(cx, cy + radius * PatternGeometry.BROADLEAF_TRUNK_START),
            end = Offset(cx, cy + radius * PatternGeometry.BROADLEAF_TRUNK_END),
            strokeWidth = radius * PatternGeometry.BROADLEAF_TRUNK_WIDTH,
            cap = StrokeCap.Round
        )
    }
}

/**
 * Horizontal marsh waterlines and reed tufts laid over wetlands and mudflats from zoom 10.
 */
internal data class WetlandPatternPainter(private val ink: Color) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        val stroke = (w * PatternGeometry.MARSH_STROKE).coerceAtLeast(1f)
        drawMarshMark(
            cx = w * PatternGeometry.MARSH_X1,
            cy = h * PatternGeometry.MARSH_Y1,
            span =
            w * PatternGeometry.MARSH_SPAN,
            stroke = stroke
        )
        drawMarshMark(
            cx = w * PatternGeometry.MARSH_X2,
            cy = h * PatternGeometry.MARSH_Y2,
            span =
            w * PatternGeometry.MARSH_SPAN,
            stroke = stroke
        )
    }

    private fun DrawScope.drawMarshMark(cx: Float, cy: Float, span: Float, stroke: Float) {
        val half = span / 2f
        val sideBase = half * PatternGeometry.MARSH_SIDE_BASE
        val sideTip = half * PatternGeometry.MARSH_SIDE_TIP
        val sideHeight = half * PatternGeometry.MARSH_SIDE_HEIGHT
        drawLine(
            color = ink,
            start = Offset(cx - half, cy),
            end = Offset(cx + half, cy),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = ink,
            start = Offset(cx - sideBase, cy),
            end = Offset(cx - sideTip, cy - sideHeight),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = ink,
            start = Offset(cx, cy),
            end = Offset(cx, cy - half * PatternGeometry.MARSH_CENTER_HEIGHT),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = ink,
            start = Offset(cx + sideBase, cy),
            end = Offset(cx + sideTip, cy - sideHeight),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** Sparse blades on open ground, leaving garden and village-green fills plain. */
internal data class GrassPatternPainter(private val ink: Color) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val unit = size.width / OpenHikesGroundPatternStyle.GRASS_TILE_DP
        for (center in PatternGeometry.GRASS_TUFTS) {
            val foot = center * unit
            drawLine(ink, foot, foot + PatternGeometry.GRASS_LEFT * unit, unit)
            drawLine(ink, foot, foot + PatternGeometry.GRASS_RIGHT * unit, unit)
        }
    }
}

/**
 * Clustered small bush tufts laid over scrub and shrub areas from zoom 13.
 */
internal data class ScrubPatternPainter(private val ink: Color) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        val r = w * PatternGeometry.SCRUB_RADIUS
        drawTuft(cx = w * PatternGeometry.SCRUB_X1, cy = h * PatternGeometry.SCRUB_Y1, r = r)
        drawTuft(cx = w * PatternGeometry.SCRUB_X2, cy = h * PatternGeometry.SCRUB_Y2, r = r)
    }

    private fun DrawScope.drawTuft(cx: Float, cy: Float, r: Float) {
        val sideX = r * PatternGeometry.SCRUB_SIDE_X
        val sideY = r * PatternGeometry.SCRUB_SIDE_Y
        drawCircle(color = ink, radius = r, center = Offset(cx - sideX, cy + sideY))
        drawCircle(
            color = ink,
            radius = r * PatternGeometry.SCRUB_CENTER_SCALE,
            center = Offset(
                cx,
                cy - r * PatternGeometry.SCRUB_CENTER_Y
            )
        )
        drawCircle(color = ink, radius = r, center = Offset(cx + sideX, cy + sideY))
    }
}

/**
 * Sparse angular scree/rock stipples laid over bare rock, scree, and shingle from zoom 13.
 */
internal data class RockPatternPainter(private val ink: Color) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        val r = w * PatternGeometry.ROCK_RADIUS
        for ((fx, fy, scale) in PatternGeometry.ROCK_STIPPLES) {
            drawPebble(cx = w * fx, cy = h * fy, r = r * scale)
        }
    }

    private fun DrawScope.drawPebble(cx: Float, cy: Float, r: Float) {
        val rock = Path().apply {
            moveTo(cx - r, cy + r * PatternGeometry.ROCK_V1_Y)
            lineTo(cx - r * PatternGeometry.ROCK_V2_X, cy - r * PatternGeometry.ROCK_V2_Y)
            lineTo(cx + r, cy - r * PatternGeometry.ROCK_V3_Y)
            lineTo(cx + r * PatternGeometry.ROCK_V4_X, cy + r * PatternGeometry.ROCK_V4_Y)
            close()
        }
        drawPath(path = rock, color = ink)
    }
}

/**
 * Ordered plantation dots laid over orchards, vineyards, and nurseries from zoom 13.
 */
internal data class OrchardPatternPainter(private val ink: Color) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        val r = w * PatternGeometry.ORCHARD_RADIUS
        for ((fx, fy) in PatternGeometry.ORCHARD_DOTS) {
            drawCircle(color = ink, radius = r, center = Offset(w * fx, h * fy))
        }
    }
}

private object PatternGeometry {
    val CONIFERS = listOf(Triple(0.24f, 0.28f, 0.085f), Triple(0.78f, 0.78f, 0.082f))
    val BROADLEAVES = listOf(Triple(0.74f, 0.26f, 0.068f), Triple(0.30f, 0.76f, 0.065f))
    const val CONIFER_HALF_BASE = 0.78f
    const val CONIFER_BASE_Y = 0.55f
    const val CONIFER_TRUNK_END = 0.95f
    const val CONIFER_TRUNK_WIDTH = 0.28f
    const val BROADLEAF_TRUNK_START = 0.85f
    const val BROADLEAF_TRUNK_END = 1.55f
    const val BROADLEAF_TRUNK_WIDTH = 0.32f

    const val MARSH_STROKE = 0.035f
    const val MARSH_SPAN = 0.28f
    const val MARSH_X1 = 0.28f
    const val MARSH_Y1 = 0.32f
    const val MARSH_X2 = 0.74f
    const val MARSH_Y2 = 0.78f
    const val MARSH_SIDE_BASE = 0.45f
    const val MARSH_SIDE_TIP = 0.65f
    const val MARSH_SIDE_HEIGHT = 0.75f
    const val MARSH_CENTER_HEIGHT = 0.90f

    val GRASS_LEFT = Offset(-2f, -3f)
    val GRASS_RIGHT = Offset(1f, -4f)
    val GRASS_TUFTS = listOf(Offset(8f, 10f), Offset(26f, 28f))
    const val SCRUB_RADIUS = 0.055f
    const val SCRUB_X1 = 0.26f
    const val SCRUB_Y1 = 0.30f
    const val SCRUB_X2 = 0.74f
    const val SCRUB_Y2 = 0.74f
    const val SCRUB_SIDE_X = 0.90f
    const val SCRUB_SIDE_Y = 0.30f
    const val SCRUB_CENTER_SCALE = 1.15f
    const val SCRUB_CENTER_Y = 0.20f

    const val ROCK_RADIUS = 0.045f
    const val ROCK_V1_Y = 0.5f
    const val ROCK_V2_X = 0.3f
    const val ROCK_V2_Y = 0.8f
    const val ROCK_V3_Y = 0.2f
    const val ROCK_V4_X = 0.5f
    const val ROCK_V4_Y = 0.7f
    val ROCK_STIPPLES = listOf(
        Triple(0.22f, 0.26f, 1.0f),
        Triple(0.68f, 0.20f, 0.8f),
        Triple(0.48f, 0.58f, 1.1f),
        Triple(0.82f, 0.76f, 0.9f),
        Triple(0.20f, 0.82f, 0.8f)
    )

    const val ORCHARD_RADIUS = 0.07f
    val ORCHARD_DOTS = listOf(0.25f to 0.25f, 0.75f to 0.25f, 0.25f to 0.75f, 0.75f to 0.75f)
}

/**
 * Natural terrain textures laid over `landuse` fills in [OpenHikesVectorLayerSlot.GROUND] before
 * relief, water, roads, paths, and hiking routes so trails and labels remain unobstructed.
 */
@Composable
@MaplibreComposable
internal fun OpenHikesGroundPatternLayers(basemapSource: VectorSource, palette: OpenHikesVectorPalette) {
    val specs = remember(palette) { groundPatternSpecs(palette) }
    for (spec in specs) {
        GroundPatternFillLayer(source = basemapSource, spec = spec)
    }
}

private fun groundPatternSpecs(palette: OpenHikesVectorPalette): List<GroundPatternSpec> = listOf(
    GroundPatternSpec(
        id = "openhikes-pattern-forest",
        minZoom = OpenHikesGroundPatternStyle.FOREST_MIN_ZOOM,
        kinds = OpenHikesGroundPatternStyle.FOREST_KINDS,
        painter = ForestPatternPainter(palette.patternForest),
        tileDp = OpenHikesGroundPatternStyle.FOREST_TILE_DP,
        opacity = OpenHikesGroundPatternStyle.FOREST_OPACITY
    ),
    GroundPatternSpec(
        id = "openhikes-pattern-wetland",
        minZoom = OpenHikesGroundPatternStyle.WETLAND_MIN_ZOOM,
        kinds = OpenHikesGroundPatternStyle.WETLAND_KINDS,
        painter = WetlandPatternPainter(palette.patternWetland),
        tileDp = OpenHikesGroundPatternStyle.WETLAND_TILE_DP,
        opacity = OpenHikesGroundPatternStyle.WETLAND_OPACITY
    ),
    GroundPatternSpec(
        id = "openhikes-pattern-grassland",
        minZoom = OpenHikesGroundPatternStyle.GRASS_MIN_ZOOM,
        kinds = OpenHikesGroundPatternStyle.GRASS_KINDS,
        painter = GrassPatternPainter(palette.patternScrub),
        tileDp = OpenHikesGroundPatternStyle.GRASS_TILE_DP,
        opacity = OpenHikesGroundPatternStyle.GRASS_OPACITY
    ),
    GroundPatternSpec(
        id = "openhikes-pattern-scrub",
        minZoom = OpenHikesGroundPatternStyle.SCRUB_MIN_ZOOM,
        kinds = OpenHikesGroundPatternStyle.SCRUB_KINDS,
        painter = ScrubPatternPainter(palette.patternScrub),
        tileDp = OpenHikesGroundPatternStyle.SCRUB_TILE_DP,
        opacity = OpenHikesGroundPatternStyle.SCRUB_OPACITY
    ),
    GroundPatternSpec(
        id = "openhikes-pattern-rock",
        minZoom = OpenHikesGroundPatternStyle.ROCK_MIN_ZOOM,
        kinds = OpenHikesGroundPatternStyle.ROCK_KINDS,
        painter = RockPatternPainter(palette.patternRock),
        tileDp = OpenHikesGroundPatternStyle.ROCK_TILE_DP,
        opacity = OpenHikesGroundPatternStyle.ROCK_OPACITY
    ),
    GroundPatternSpec(
        id = "openhikes-pattern-orchard",
        minZoom = OpenHikesGroundPatternStyle.ORCHARD_MIN_ZOOM,
        kinds = OpenHikesGroundPatternStyle.ORCHARD_KINDS,
        painter = OrchardPatternPainter(palette.patternOrchard),
        tileDp = OpenHikesGroundPatternStyle.ORCHARD_TILE_DP,
        opacity = OpenHikesGroundPatternStyle.ORCHARD_OPACITY
    )
)

private data class GroundPatternSpec(
    val id: String,
    val minZoom: Float,
    val kinds: List<String>,
    val painter: Painter,
    val tileDp: Float,
    val opacity: Float
)

@Composable
@MaplibreComposable
private fun GroundPatternFillLayer(source: VectorSource, spec: GroundPatternSpec) {
    FillLayer(
        id = spec.id,
        source = source,
        sourceLayer = "landuse",
        minZoom = spec.minZoom,
        filter = switch(
            input = feature["kind"],
            case(label = spec.kinds, output = const(true)),
            fallback = const(false)
        ),
        pattern = image(value = spec.painter, size = DpSize(spec.tileDp.dp, spec.tileDp.dp)),
        opacity = const(spec.opacity)
    )
}
