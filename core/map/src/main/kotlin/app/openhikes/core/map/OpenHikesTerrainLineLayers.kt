package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.vectortile.OpenHikesCliffKind
import app.openhikes.core.common.vectortile.OpenHikesCliffLines
import org.maplibre.compose.expressions.dsl.all
import org.maplibre.compose.expressions.dsl.asBoolean
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.lte
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.CustomVectorTileSource
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.util.MaplibreComposable

/**
 * A cliff's or an embankment's line as Carto draws one (`cliff.svg`, `cliff2.svg`,
 * `embankment.svg`, after iOS's `VectorTilePatterns.Teeth`): a thin line with a tooth every
 * [spacingDp] on the side that falls away. Sizes are in `dp` on a picture [imageHeightDp] tall,
 * the line across its middle and the teeth above it.
 *
 * MapLibre lays a line's pattern along the line as its points run, with the picture's top on the
 * line's right and its bottom on its left: the vertex on the right of the way's direction gets the
 * picture's first row (`polyline_generator.cpp` and the `line-pattern` shaders; the style
 * specification says nothing of it). OpenStreetMap maps a drop with the lower ground on the right,
 * so the teeth, drawn above the middle, point down the slope whichever way the map is turned or
 * tilted. `CliffTeethSideInstrumentedTest` checks this in MapLibre's own renderer. Every look of a
 * layer shares its picture's height, which MapLibre takes as the line's width.
 */
internal enum class CliffTeeth(
    val imageHeightDp: Float,
    val spacingDp: Float,
    val lineDp: Float,
    val baseDp: Float,
    val tipDp: Float,
    val heightDp: Float
) {
    /** A cliff from zoom 13 to 15: small teeth, so rocky ground stays readable. */
    CLIFF(imageHeightDp = 8f, spacingDp = 10f, lineDp = 0.9f, baseDp = 2.6f, tipDp = 0.8f, heightDp = 2.4f),

    /** A cliff from zoom 15: Carto's deeper teeth. */
    DEEP_CLIFF(imageHeightDp = 12f, spacingDp = 13f, lineDp = 1.1f, baseDp = 4f, tipDp = 1f, heightDp = 4f),

    /** An embankment, from zoom 15: short, blunt ticks set closer together. */
    EMBANKMENT(imageHeightDp = 12f, spacingDp = 9f, lineDp = 0.9f, baseDp = 2f, tipDp = 1.4f, heightDp = 2.4f);

    /** Where the picture's line runs, across its middle. */
    val centerDp: Float get() = imageHeightDp / 2

    /**
     * A tooth's corners on the picture, `x` along the line and `y` down across it: from the line's
     * upper edge in the middle of the picture to its tip, above the line.
     */
    val toothCorners: List<Pair<Float, Float>>
        get() {
            val middle = spacingDp / 2
            val root = centerDp - lineDp / 2
            val end = root - heightDp
            return listOf(
                middle - baseDp / 2 to root,
                middle - tipDp / 2 to end,
                middle + tipDp / 2 to end,
                middle + baseDp / 2 to root
            )
        }
}

/**
 * A ridge's or an arête's dots, after Carto's `ridge` and `arete` patterns: two staggered rows of
 * small dots, the same on both sides of the line because a ridge falls away on both. An arête,
 * the sharper ridge, has a hairline down its middle as well. No dash or solid line, so neither
 * reads as a path.
 */
internal enum class RidgeDots(val hasSpine: Boolean) {
    RIDGE(hasSpine = false),
    ARETE(hasSpine = true);

    val dots: List<Pair<Float, Float>>
        get() = listOf(
            SPACING_DP / 4 to IMAGE_HEIGHT_DP / 2 - STAGGER_DP,
            SPACING_DP * 3 / 4 to IMAGE_HEIGHT_DP / 2 + STAGGER_DP
        )

    companion object {
        const val IMAGE_HEIGHT_DP = 6f
        const val SPACING_DP = 9f
        const val DOT_RADIUS_DP = 0.75f
        const val STAGGER_DP = 1.6f
        const val SPINE_DP = 0.5f
    }
}

/** Where and from which zoom the drops and ridges are drawn, after iOS and Carto. */
internal object OpenHikesTerrainLineStyle {
    /** Cliffs' teeth deepen from this zoom, where embankments start. */
    const val DEEP_ZOOM = 15

    /** Ridges and arêtes are drawn from this zoom, as iOS's `ridgeZ`; the extras carry none earlier. */
    const val RIDGE_FIRST_ZOOM = 14
    const val LAYER_RIDGES = "ridges"
    const val KIND_ARETE = "arete"

    /** The plain line of a cliff whose falling side the data does not say, at zooms 13 and 17. */
    const val PLAIN_WIDTH_LOW_DP = 0.8f
    const val PLAIN_WIDTH_HIGH_DP = 1.3f
    const val PLAIN_WIDTH_LOW_ZOOM = 13
    const val PLAIN_WIDTH_HIGH_ZOOM = 17

    val LAYER_IDS: List<String> = listOf(
        "openhikes-cliffs-plain",
        "openhikes-cliffs",
        "openhikes-cliffs-deep",
        "openhikes-ridges"
    )
}

/**
 * Cliffs, embankments and ridges, in [OpenHikesVectorLayerSlot.TERRAIN_LINES]: over the ground,
 * the shaded relief and the water, under every road, path, name and everything the app draws.
 *
 * The drops come from the composed [cliffSource] ([OpenHikesCliffLines]): with teeth on the falling
 * side where the extras keep the way's direction, as a plain line where only the basemap had the
 * tile. The ridges come straight from the extras, the only source of them. Four line layers, each
 * a fixed picture, whatever the tile holds.
 */
@Composable
@MaplibreComposable
internal fun OpenHikesTerrainLineLayers(
    cliffSource: CustomVectorTileSource,
    extrasSource: VectorSource,
    palette: OpenHikesVectorPalette
) {
    val drawn = feature[OpenHikesCliffLines.PROP_MIN_ZOOM].asNumber() lte zoom()
    val oriented = feature[OpenHikesCliffLines.PROP_ORIENTED].asBoolean(const(false))
    val firstZoom = OpenHikesCliffKind.CLIFF.firstZoom.toFloat()
    val deepZoom = OpenHikesTerrainLineStyle.DEEP_ZOOM.toFloat()
    val ids = OpenHikesTerrainLineStyle.LAYER_IDS

    LineLayer(
        id = ids[0],
        source = cliffSource,
        sourceLayer = OpenHikesCliffLines.OUTPUT_CLIFFS,
        minZoom = firstZoom,
        filter = all(drawn, oriented eq const(false)),
        color = const(palette.cliff),
        width = interpolate(
            type = linear(),
            input = zoom(),
            OpenHikesTerrainLineStyle.PLAIN_WIDTH_LOW_ZOOM to const(OpenHikesTerrainLineStyle.PLAIN_WIDTH_LOW_DP.dp),
            OpenHikesTerrainLineStyle.PLAIN_WIDTH_HIGH_ZOOM to const(OpenHikesTerrainLineStyle.PLAIN_WIDTH_HIGH_DP.dp)
        ),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
    val cliff = teethImage(CliffTeeth.CLIFF, palette.cliff)
    LineLayer(
        id = ids[1],
        source = cliffSource,
        sourceLayer = OpenHikesCliffLines.OUTPUT_CLIFFS,
        minZoom = firstZoom,
        maxZoom = deepZoom,
        filter = all(drawn, oriented),
        pattern = cliff,
        width = const(CliffTeeth.CLIFF.imageHeightDp.dp),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
    val deepCliff = teethImage(CliffTeeth.DEEP_CLIFF, palette.cliff)
    val embankment = teethImage(CliffTeeth.EMBANKMENT, palette.embankment)
    LineLayer(
        id = ids[2],
        source = cliffSource,
        sourceLayer = OpenHikesCliffLines.OUTPUT_CLIFFS,
        minZoom = deepZoom,
        filter = all(drawn, oriented),
        pattern = switch(
            input = feature[OpenHikesCliffLines.PROP_KIND].asString(),
            case(label = OpenHikesCliffKind.EMBANKMENT.key, output = embankment),
            fallback = deepCliff
        ),
        width = const(CliffTeeth.DEEP_CLIFF.imageHeightDp.dp),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
    RidgeLineLayer(source = extrasSource, palette = palette)
}

/** Ridges and arêtes, from the extras: the only source of them. */
@Composable
@MaplibreComposable
private fun RidgeLineLayer(source: VectorSource, palette: OpenHikesVectorPalette) {
    val ridge = ridgeImage(RidgeDots.RIDGE, palette.ridge)
    val arete = ridgeImage(RidgeDots.ARETE, palette.ridge)
    LineLayer(
        id = OpenHikesTerrainLineStyle.LAYER_IDS[3],
        source = source,
        sourceLayer = OpenHikesTerrainLineStyle.LAYER_RIDGES,
        minZoom = OpenHikesTerrainLineStyle.RIDGE_FIRST_ZOOM.toFloat(),
        pattern = switch(
            input = feature["kind"].asString(),
            case(label = OpenHikesTerrainLineStyle.KIND_ARETE, output = arete),
            fallback = ridge
        ),
        width = const(RidgeDots.IMAGE_HEIGHT_DP.dp),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
}

@Composable
private fun teethImage(look: CliffTeeth, color: Color) = image(
    value = remember(look, color) { CliffTeethPainter(look, color) },
    size = DpSize(look.spacingDp.dp, look.imageHeightDp.dp)
)

@Composable
private fun ridgeImage(look: RidgeDots, color: Color) = image(
    value = remember(look, color) { RidgeDotsPainter(look, color) },
    size = DpSize(RidgeDots.SPACING_DP.dp, RidgeDots.IMAGE_HEIGHT_DP.dp)
)

/** Draws one stretch of [look]'s line and its tooth in [color], at the screen's density. */
internal data class CliffTeethPainter(private val look: CliffTeeth, private val color: Color) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val scale = size.height / look.imageHeightDp
        val line = look.lineDp * scale
        drawRect(color = color, topLeft = Offset(0f, look.centerDp * scale - line / 2), size = Size(size.width, line))
        val tooth = Path()
        look.toothCorners.forEachIndexed { index, (x, y) ->
            if (index == 0) tooth.moveTo(x * scale, y * scale) else tooth.lineTo(x * scale, y * scale)
        }
        tooth.close()
        drawPath(path = tooth, color = color)
    }
}

/** Draws one stretch of [look]'s dots, and its hairline for an arête, in [color]. */
internal data class RidgeDotsPainter(private val look: RidgeDots, private val color: Color) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val scale = size.height / RidgeDots.IMAGE_HEIGHT_DP
        if (look.hasSpine) {
            val spine = RidgeDots.SPINE_DP * scale
            drawRect(color = color, topLeft = Offset(0f, size.height / 2 - spine / 2), size = Size(size.width, spine))
        }
        for ((x, y) in look.dots) {
            drawCircle(color = color, radius = RidgeDots.DOT_RADIUS_DP * scale, center = Offset(x * scale, y * scale))
        }
    }
}
