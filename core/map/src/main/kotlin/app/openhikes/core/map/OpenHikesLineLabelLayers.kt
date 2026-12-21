package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.openhikes.core.common.vectortile.OpenHikesLineLabelCategory
import app.openhikes.core.common.vectortile.OpenHikesLineLabelComposer
import app.openhikes.core.common.vectortile.OpenHikesOneWay
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.all
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.lte
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.dsl.textOffset
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.IconRotationAlignment
import org.maplibre.compose.expressions.value.IconTextFit
import org.maplibre.compose.expressions.value.ListValue
import org.maplibre.compose.expressions.value.NumberValue
import org.maplibre.compose.expressions.value.StringValue
import org.maplibre.compose.expressions.value.SymbolPlacement
import org.maplibre.compose.expressions.value.TextRotationAlignment
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.CustomVectorTileSource
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.util.DpPadding
import org.maplibre.compose.util.ImageStretch
import org.maplibre.compose.util.MaplibreComposable

/**
 * The looks of the names and numbers along roads and paths, and of the one-way arrows, after iOS's
 * `VectorTileLabelStyle.LineLook`, `VectorTileShields` and `VectorTileArrows`.
 *
 * Sizes are in `sp`, as the place names' are ([OpenHikesLabelStyle]), so they grow with the phone's
 * font size. Spacings are in `dp` along the line: MapLibre repeats a long line's name that far apart
 * and keeps it upright whichever way the map is turned.
 */
internal object OpenHikesLineLabelStyle {
    private fun keys(vararg categories: OpenHikesLineLabelCategory) = categories.map { it.key }

    val ROADS = keys(
        OpenHikesLineLabelCategory.MAJOR_ROAD,
        OpenHikesLineLabelCategory.TERTIARY_ROAD,
        OpenHikesLineLabelCategory.MINOR_ROAD
    )
    val WATERWAYS = keys(
        OpenHikesLineLabelCategory.RIVER,
        OpenHikesLineLabelCategory.CANAL,
        OpenHikesLineLabelCategory.STREAM
    )
    val NUMBERS = keys(OpenHikesLineLabelCategory.MINOR_ROAD_NUMBER, OpenHikesLineLabelCategory.TRACK_NUMBER)

    /** The names and numbers written in italic face: road/track numbers and waterway names. */
    val ITALIC = NUMBERS + WATERWAYS

    /** The names and numbers written in the roads' ink; waterways and paths take their own. */
    val ROAD_INK = ROADS + NUMBERS

    /** The names written beside their line rather than over it, so a thin path's dashes still show. */
    val BESIDE = keys(OpenHikesLineLabelCategory.PATH, OpenHikesLineLabelCategory.TRACK_NUMBER)

    /** Main roads' names at zooms 13, 15 and 17; streets', paths' and numbers' at 15 and 17. */
    val MAJOR_ROAD_SIZES = Triple(10.sp, 11.sp, 12.sp)
    val MINOR_SIZES = Triple(10.sp, 10.sp, 11.sp)
    val NUMBER_PLATE_SIZES = Triple(9.sp, 10.sp, 11.sp)
    const val SIZE_ZOOM_LOW = 13
    const val SIZE_ZOOM_MID = 15
    const val SIZE_ZOOM_HIGH = 17

    /** Give MapLibre a second chance to place a street name between nearby shops and route signs. */
    const val NAME_SPACING_DP = 220f

    /** How far apart a road's plates stand: iOS's 380, half Carto's `@shield-spacing`. */
    const val PLATE_SPACING_DP = 380f

    /** The sharpest turn from one letter to the next a name follows, in degrees. */
    const val NAME_MAX_ANGLE_DEGREES = 30f
    const val BESIDE_OFFSET_EM = 0.9f
    const val NAME_PADDING_DP = 1f
    const val PLATE_PADDING_DP = 8f

    /** Around a plate's letters, inside its edge, and its corners. */
    const val PLATE_INSET_X_DP = 3f
    const val PLATE_INSET_Y_DP = 1.5f
    const val PLATE_CORNER_DP = 2f
    const val PLATE_EDGE_DP = 1f
    const val PLATE_IMAGE_DP = 12f

    /** An arrow's size, and how far apart they stand, for road traffic and for walkers. */
    val TRAFFIC_ARROW = OneWayArrowOutline.MARKER
    val WALKERS_ARROW = OneWayArrowOutline.BARB
    const val TRAFFIC_ARROW_SPACING_DP = 180f
    const val WALKERS_ARROW_SPACING_DP = 140f
    const val ARROW_HALO_DP = 1.5f
}

/**
 * Where in the OpenHikes map's layers the names along lines are written: after the paths and before
 * the hiking routes ([OpenHikesVectorLayerSlot.LINE_LABELS]). MapLibre places symbols from the top
 * layer down, so a route's sign, a point's icon and a place's name claim their room first and a
 * street's name gives way to them; within the slot a road's plate comes before a name, and a name
 * before an arrow, as Carto places them. Everything the app draws over the map (the hiker's trail,
 * pins, the hiker) is drawn over these names.
 *
 * Four layers: the arrows for road traffic and for walkers, from the extras' direction-keeping
 * `oneways` ([OpenHikesOneWay]); the names and numbers along lines; and the main roads' plates, from
 * the label [labelSource] ([OpenHikesLineLabelComposer]).
 */
@Composable
@MaplibreComposable
internal fun OpenHikesLineLabelLayers(
    labelSource: CustomVectorTileSource,
    extrasSource: VectorSource,
    palette: OpenHikesVectorPalette
) {
    OneWayArrowLayer(
        source = extrasSource,
        audience = OpenHikesOneWay.Audience.TRAFFIC,
        outline = OpenHikesLineLabelStyle.TRAFFIC_ARROW,
        spacingDp = OpenHikesLineLabelStyle.TRAFFIC_ARROW_SPACING_DP,
        color = palette.onewayTraffic,
        halo = null
    )
    OneWayArrowLayer(
        source = extrasSource,
        audience = OpenHikesOneWay.Audience.WALKERS,
        outline = OpenHikesLineLabelStyle.WALKERS_ARROW,
        spacingDp = OpenHikesLineLabelStyle.WALKERS_ARROW_SPACING_DP,
        color = palette.onewayWalkers,
        halo = palette.labelHalo
    )
    LineNameLayer(source = labelSource, palette = palette)
    RoadNumberPlateLayer(source = labelSource, palette = palette)
}

@Composable
@MaplibreComposable
private fun LineNameLayer(source: CustomVectorTileSource, palette: OpenHikesVectorPalette) {
    val category = feature[OpenHikesLineLabelComposer.PROP_CATEGORY].asString()
    SymbolLayer(
        id = "openhikes-line-names",
        source = source,
        sourceLayer = OpenHikesLineLabelComposer.OUTPUT_LINE_LABELS,
        minZoom = OpenHikesLineLabelStyle.SIZE_ZOOM_LOW.toFloat(),
        filter = feature[OpenHikesLineLabelComposer.PROP_MIN_ZOOM].asNumber() lte zoom(),
        sortKey = feature[OpenHikesLineLabelComposer.PROP_SORT].asNumber(),
        placement = const(SymbolPlacement.Line),
        spacing = const(OpenHikesLineLabelStyle.NAME_SPACING_DP.dp),
        textField = feature[OpenHikesLineLabelComposer.PROP_LABEL].asString(),
        textFont = switch(
            input = category,
            case(label = OpenHikesLineLabelStyle.ITALIC, output = faces(OpenHikesGlyphFace.ITALIC)),
            fallback = faces(OpenHikesGlyphFace.REGULAR)
        ),
        textSize = sizes { pick ->
            switch(
                input = category,
                case(
                    label = OpenHikesLineLabelCategory.MAJOR_ROAD.key,
                    output = const(pick(OpenHikesLineLabelStyle.MAJOR_ROAD_SIZES))
                ),
                fallback = const(pick(OpenHikesLineLabelStyle.MINOR_SIZES))
            )
        },
        textColor = switch(
            input = category,
            case(label = OpenHikesLineLabelStyle.ROAD_INK, output = const(palette.labelRoad)),
            case(label = OpenHikesLineLabelStyle.WATERWAYS, output = const(palette.labelWater)),
            fallback = const(palette.labelPath)
        ),
        textHaloColor = const(palette.labelHalo),
        textHaloWidth = const(LABEL_HALO_WIDTH_DP.dp),
        textHaloBlur = const(LABEL_HALO_BLUR_DP.dp),
        textMaxAngle = const(OpenHikesLineLabelStyle.NAME_MAX_ANGLE_DEGREES),
        textPadding = const(OpenHikesLineLabelStyle.NAME_PADDING_DP.dp),
        textKeepUpright = const(true),
        textRotationAlignment = const(TextRotationAlignment.Map),
        textOffset = switch(
            input = category,
            case(
                label = OpenHikesLineLabelStyle.BESIDE,
                output = textOffset(0.em, OpenHikesLineLabelStyle.BESIDE_OFFSET_EM.em)
            ),
            fallback = textOffset(0.em, 0.em)
        )
    )
}

@Composable
@MaplibreComposable
private fun RoadNumberPlateLayer(source: CustomVectorTileSource, palette: OpenHikesVectorPalette) {
    val painter = remember(palette.roadNumberFill, palette.roadNumberEdge) {
        RoadNumberPlatePainter(fill = palette.roadNumberFill, edge = palette.roadNumberEdge)
    }
    val side = OpenHikesLineLabelStyle.PLATE_IMAGE_DP.dp
    val cap = (OpenHikesLineLabelStyle.PLATE_CORNER_DP + OpenHikesLineLabelStyle.PLATE_EDGE_DP).dp
    val plate = image(
        value = painter,
        size = DpSize(side, side),
        stretch = ImageStretch.capInsets(cap, cap, cap, cap)
    )
    val insetX = OpenHikesLineLabelStyle.PLATE_INSET_X_DP.dp
    val insetY = OpenHikesLineLabelStyle.PLATE_INSET_Y_DP.dp
    val padding = OpenHikesLineLabelStyle.PLATE_PADDING_DP.dp
    SymbolLayer(
        id = "openhikes-road-numbers",
        source = source,
        sourceLayer = OpenHikesLineLabelComposer.OUTPUT_ROAD_NUMBERS,
        filter = feature[OpenHikesLineLabelComposer.PROP_MIN_ZOOM].asNumber() lte zoom(),
        sortKey = feature[OpenHikesLineLabelComposer.PROP_SORT].asNumber(),
        placement = const(SymbolPlacement.Line),
        spacing = const(OpenHikesLineLabelStyle.PLATE_SPACING_DP.dp),
        iconImage = plate,
        iconTextFit = const(IconTextFit.Both),
        iconTextFitPadding = const(DpPadding(left = insetX, top = insetY, right = insetX, bottom = insetY)),
        iconRotationAlignment = const(IconRotationAlignment.Viewport),
        iconPadding = const(DpPadding(left = padding, top = padding, right = padding, bottom = padding)),
        textField = feature[OpenHikesLineLabelComposer.PROP_LABEL].asString(),
        textFont = faces(OpenHikesGlyphFace.MEDIUM),
        textSize = sizes { pick -> const(pick(OpenHikesLineLabelStyle.NUMBER_PLATE_SIZES)) },
        textColor = const(palette.roadNumberInk),
        textRotationAlignment = const(TextRotationAlignment.Viewport),
        textLineHeight = const(1.1f.em)
    )
}

@Composable
@MaplibreComposable
private fun OneWayArrowLayer(
    source: VectorSource,
    audience: OpenHikesOneWay.Audience,
    outline: OneWayArrowOutline,
    spacingDp: Float,
    color: Color,
    halo: Color?
) {
    val painter = remember(outline) { OneWayArrowPainter(outline) }
    val arrow = image(value = painter, size = DpSize(outline.widthDp.dp, outline.heightDp.dp), drawAsSdf = true)
    val oneway = feature[OpenHikesOneWay.KEY_ONEWAY].asString()
    val directions = OpenHikesOneWay.Direction.entries
    SymbolLayer(
        id = "openhikes-oneways-${audience.name.lowercase()}",
        source = source,
        sourceLayer = OpenHikesOneWay.LAYER,
        minZoom = OpenHikesOneWay.FIRST_ZOOM.toFloat(),
        filter = all(
            switch(
                input = feature[OpenHikesOneWay.KEY_KIND].asString(),
                case(label = audience.kinds, output = const(true)),
                fallback = const(false)
            ),
            switch(
                input = oneway,
                case(label = directions.map { it.value }, output = const(true)),
                fallback = const(false)
            )
        ),
        placement = const(SymbolPlacement.Line),
        spacing = const(spacingDp.dp),
        iconImage = arrow,
        iconColor = const(color),
        iconHaloColor = const(halo ?: Color.Transparent),
        iconHaloWidth = const((if (halo == null) 0f else OpenHikesLineLabelStyle.ARROW_HALO_DP).dp),
        // The arrow lies along the line as its nodes run, and is turned round where the way is
        // travelled against them: its line keeps OpenStreetMap's order, so nothing else may turn it.
        iconRotate = switch(
            input = oneway,
            case(
                label = OpenHikesOneWay.Direction.BACKWARD.value,
                output = const(OpenHikesOneWay.Direction.BACKWARD.rotationDegrees)
            ),
            fallback = const(OpenHikesOneWay.Direction.FORWARD.rotationDegrees)
        ),
        iconRotationAlignment = const(IconRotationAlignment.Map),
        iconKeepUpright = const(false)
    )
}

private fun faces(face: OpenHikesGlyphFace): Expression<ListValue<StringValue>> = const(listOf(face.stack))

private fun sizes(
    at: ((Triple<TextUnit, TextUnit, TextUnit>) -> TextUnit) -> Expression<NumberValue<TextUnit>>
): Expression<NumberValue<TextUnit>> = interpolate(
    type = linear(),
    input = zoom(),
    OpenHikesLineLabelStyle.SIZE_ZOOM_LOW to at { it.first },
    OpenHikesLineLabelStyle.SIZE_ZOOM_MID to at { it.second },
    OpenHikesLineLabelStyle.SIZE_ZOOM_HIGH to at { it.third }
)

/** [OneWayArrowOutline.MARKER]'s corners, in `dp`. */
private val MARKER_POINTS = listOf(
    0f to 2.4f,
    8.2f to 2.4f,
    8.2f to 0f,
    14f to 3f,
    8.2f to 6f,
    8.2f to 3.6f,
    0f to 3.6f
)

/** [OneWayArrowOutline.BARB]'s corners, in `dp`. */
private val BARB_POINTS = listOf(
    0f to 3.8f,
    10.7f to 3.8f,
    8f to 0f,
    16f to 4.5f,
    8f to 9f,
    10.7f to 5.2f,
    0f to 5.2f
)

/**
 * A one-way arrow's outline, pointing right along its line, in `dp`: iOS's `VectorTileArrows.Outline`,
 * a road's plain marker and a path's barbed arrow, a little larger for a phone held at arm's length.
 */
internal enum class OneWayArrowOutline(val widthDp: Float, val heightDp: Float, val points: List<Pair<Float, Float>>) {
    /** A shaft under a plain head: road traffic. */
    MARKER(
        widthDp = 14f,
        heightDp = 6f,
        points = MARKER_POINTS
    ),

    /** A shaft under a head with its barbs swept back: a walker's restriction. */
    BARB(
        widthDp = 16f,
        heightDp = 9f,
        points = BARB_POINTS
    )
}

/** Draws an arrow's [outline] filled, for MapLibre to tint as a signed distance field. */
internal data class OneWayArrowPainter(private val outline: OneWayArrowOutline) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val scaleX = size.width / outline.widthDp
        val scaleY = size.height / outline.heightDp
        val path = Path()
        outline.points.forEachIndexed { index, (x, y) ->
            if (index == 0) path.moveTo(x * scaleX, y * scaleY) else path.lineTo(x * scaleX, y * scaleY)
        }
        path.close()
        drawPath(path = path, color = Color.White)
    }
}

/**
 * A road number's plate: a plain rounded rectangle in the map's own colors, stretched round the
 * number. No country's sign is copied: a plate says only the number the data gives the road.
 */
internal data class RoadNumberPlatePainter(private val fill: Color, private val edge: Color) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val stroke = OpenHikesLineLabelStyle.PLATE_EDGE_DP.dp.toPx()
        val corner = CornerRadius(OpenHikesLineLabelStyle.PLATE_CORNER_DP.dp.toPx())
        val inset = Offset(stroke / 2, stroke / 2)
        val inner = Size(size.width - stroke, size.height - stroke)
        drawRoundRect(color = fill, topLeft = inset, size = inner, cornerRadius = corner)
        drawRoundRect(color = edge, topLeft = inset, size = inner, cornerRadius = corner, style = Stroke(stroke))
    }
}
