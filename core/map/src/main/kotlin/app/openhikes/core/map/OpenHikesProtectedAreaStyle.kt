package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.openhikes.core.common.vectortile.OpenHikesAreaEdgeComposer
import app.openhikes.core.common.vectortile.OpenHikesProtectedAreaKind
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.lte
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.dsl.textOffset
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.ColorValue
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.expressions.value.NumberValue
import org.maplibre.compose.expressions.value.SymbolPlacement
import org.maplibre.compose.expressions.value.TextRotationAlignment
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.CustomVectorTileSource
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.util.MaplibreComposable

/**
 * How a national park's, a nature reserve's or other protected area's edge is drawn and named, after
 * OpenStreetMap Carto's `admin.mss` and iOS's `VectorTileStyle.protectedBorder`: a thin line along
 * the edge from zoom [LINE_FIRST_ZOOM] and, from [BAND_FIRST_ZOOM], a wide pale band just inside it,
 * both in the area's green, or brown for aboriginal lands. The band on one side is what tells the
 * edge from a dashed country border, a closed way or a green bridleway for anyone, whatever colors
 * they see; and it says which side of the line the area lies on.
 *
 * Nothing is filled: the forest, meadow, rock and ice inside a reserve keep their own colors and the
 * relief over them its shading. The basemap's national park and nature reserve areas, which are
 * those same boundaries, are left unfilled too ([OpenHikesGroundLayers]).
 */
internal object OpenHikesProtectedAreaStyle {
    const val LAYER = OpenHikesAreaEdgeComposer.LAYER_PROTECTED_AREAS
    const val LINE_FIRST_ZOOM = 8
    const val BAND_FIRST_ZOOM = 10

    /** The line's width in `dp` at zooms 8, 10 and 14: thinner than a path, which it must not pass for. */
    val LINE_WIDTHS = listOf(8 to 1.0f, 10 to 1.3f, 14 to 1.6f)

    /** The band's width in `dp` at zooms 10, 12 and 14: Carto's. */
    val BAND_WIDTHS = listOf(10 to 3.6f, 12 to 4.0f, 14 to 6.0f)

    /**
     * How strongly the line is drawn: faint while the map is far out, as Carto's, and solid from
     * the band's zoom, where it stands out from every ground at the 3 to 1 a line needs
     * ([strokeContrast]). Solid, an edge two areas share is drawn just as one area's is. The band is
     * light, so the ground under it still reads.
     */
    const val LINE_OPACITY_FAR = 0.5f
    const val LINE_OPACITY = 1.0f
    const val BAND_OPACITY = 0.2f

    /** A name's size at zooms 13 and 17, in `sp` so it grows with the phone's font size. */
    val NAME_SIZES = 11.sp to 12.sp
    const val NAME_SIZE_ZOOM_LOW = 13
    const val NAME_SIZE_ZOOM_HIGH = 17

    /**
     * How far inside the edge a name stands, past the band: Carto's 10 pixels. The sharpest turn
     * a name follows is a little wider than a street's: its course is smoothed already
     * ([OpenHikesAreaEdgeComposer.smoothed]), and what is left is the edge's real bend.
     */
    const val NAME_OFFSET_EM = 1.1f
    const val NAME_MAX_ANGLE_DEGREES = 40f
    const val NAME_PADDING_DP = 2f

    val ABORIGINAL_LANDS = OpenHikesProtectedAreaKind.ABORIGINAL_LANDS.key
}

/**
 * The edges of the extras' protected areas ([OpenHikesVectorLayerSlot.PROTECTED_AREAS]): the band,
 * then the line over it.
 *
 * The archive cuts each area [OpenHikesAreaEdgeComposer.BUFFER_PIXELS] outside its tile, further out
 * than the band reaches in, and MapLibre draws a tile's lines only inside the tile, so the cut never
 * shows as an edge. MapLibre insets a polygon's line by a positive offset, which keeps the band
 * inside each area: two areas that share an edge each get their band on their own side, and a
 * reserve inside a national park its own band inside the park's.
 */
@Composable
@MaplibreComposable
internal fun OpenHikesProtectedAreaEdgeLayers(source: VectorSource, palette: OpenHikesVectorPalette) {
    val color = edgeColor(palette.protectedAreaEdge, palette.aboriginalLandsEdge)
    val bandWidth = zoomCurve(OpenHikesProtectedAreaStyle.BAND_WIDTHS)
    LineLayer(
        id = "openhikes-protected-area-bands",
        source = source,
        sourceLayer = OpenHikesProtectedAreaStyle.LAYER,
        minZoom = OpenHikesProtectedAreaStyle.BAND_FIRST_ZOOM.toFloat(),
        color = color,
        opacity = const(OpenHikesProtectedAreaStyle.BAND_OPACITY),
        width = bandWidth,
        offset = zoomCurve(OpenHikesProtectedAreaStyle.BAND_WIDTHS.map { (zoom, width) -> zoom to width / 2 }),
        join = const(LineJoin.Round)
    )
    LineLayer(
        id = "openhikes-protected-area-edges",
        source = source,
        sourceLayer = OpenHikesProtectedAreaStyle.LAYER,
        minZoom = OpenHikesProtectedAreaStyle.LINE_FIRST_ZOOM.toFloat(),
        color = color,
        opacity = interpolate(
            type = linear(),
            input = zoom(),
            OpenHikesProtectedAreaStyle.LINE_FIRST_ZOOM to const(OpenHikesProtectedAreaStyle.LINE_OPACITY_FAR),
            OpenHikesProtectedAreaStyle.BAND_FIRST_ZOOM to const(OpenHikesProtectedAreaStyle.LINE_OPACITY)
        ),
        width = zoomCurve(OpenHikesProtectedAreaStyle.LINE_WIDTHS),
        join = const(LineJoin.Round)
    )
}

/**
 * The protected areas' names along the inside of their edges, from the label [source]
 * ([OpenHikesAreaEdgeComposer]), in the slot placed after every other name
 * ([OpenHikesVectorLayerSlot.AREA_NAMES]): a route's sign, a point's icon, a place's name and a
 * street's give way to none of them.
 *
 * Each piece of edge carries one name, written centered on it. MapLibre offsets a name along a line
 * to the same side of the line however it turns the name upright, and the composer keeps each
 * ring's winding, which puts the area on that side.
 */
@Composable
@MaplibreComposable
internal fun OpenHikesProtectedAreaNameLayer(source: CustomVectorTileSource, palette: OpenHikesVectorPalette) {
    SymbolLayer(
        id = "openhikes-protected-area-names",
        source = source,
        sourceLayer = OpenHikesAreaEdgeComposer.OUTPUT_AREA_EDGES,
        minZoom = OpenHikesAreaEdgeComposer.FIRST_ZOOM.toFloat(),
        filter = feature[OpenHikesAreaEdgeComposer.PROP_MIN_ZOOM].asNumber() lte zoom(),
        sortKey = feature[OpenHikesAreaEdgeComposer.PROP_SORT].asNumber(),
        placement = const(SymbolPlacement.LineCenter),
        textField = feature[OpenHikesAreaEdgeComposer.PROP_LABEL].asString(),
        textFont = const(listOf(OpenHikesGlyphFace.REGULAR.stack)),
        textSize = interpolate(
            type = linear(),
            input = zoom(),
            OpenHikesProtectedAreaStyle.NAME_SIZE_ZOOM_LOW to const(OpenHikesProtectedAreaStyle.NAME_SIZES.first),
            OpenHikesProtectedAreaStyle.NAME_SIZE_ZOOM_HIGH to const(OpenHikesProtectedAreaStyle.NAME_SIZES.second)
        ),
        textColor = switch(
            input = feature[OpenHikesAreaEdgeComposer.PROP_CATEGORY].asString(),
            case(label = OpenHikesProtectedAreaStyle.ABORIGINAL_LANDS, output = const(palette.labelAboriginalLands)),
            fallback = const(palette.labelProtectedArea)
        ),
        textHaloColor = const(palette.labelHalo),
        textHaloWidth = const(LABEL_HALO_WIDTH_DP.dp),
        textHaloBlur = const(LABEL_HALO_BLUR_DP.dp),
        textMaxAngle = const(OpenHikesProtectedAreaStyle.NAME_MAX_ANGLE_DEGREES),
        textPadding = const(OpenHikesProtectedAreaStyle.NAME_PADDING_DP.dp),
        textKeepUpright = const(true),
        textRotationAlignment = const(TextRotationAlignment.Map),
        textOffset = textOffset(0.em, OpenHikesProtectedAreaStyle.NAME_OFFSET_EM.em)
    )
}

private fun edgeColor(protectedArea: Color, aboriginalLands: Color): Expression<ColorValue> = switch(
    input = feature[OpenHikesAreaEdgeComposer.KEY_KIND].asString(),
    case(label = OpenHikesProtectedAreaStyle.ABORIGINAL_LANDS, output = const(aboriginalLands)),
    fallback = const(protectedArea)
)

/** A zoom curve through a handful of [stops], built once per composition, never per frame. */
@Suppress("SpreadOperator")
private fun zoomCurve(stops: List<Pair<Int, Float>>): Expression<NumberValue<Dp>> = interpolate(
    type = linear(),
    input = zoom(),
    *stops.map { (zoom, width) -> zoom to const(width.dp) }.toTypedArray()
)
