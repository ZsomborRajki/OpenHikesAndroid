package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteTint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.convertToColor
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.MultiLineString

/*
 * The hiker's library on the map: every finished hike that is not the selected one, faded beneath
 * the selected route.
 *
 * The whole library is one source under two layers, however many hikes it holds: every line's
 * outline, then every line. Each hike is one feature that carries its own color and its place in
 * the order the lines are drawn in, and the two layers read them. A source and two layers for each
 * hike, as it was, gave a library of 300 hikes 600 layers, and MapLibre goes over every layer of
 * the map on every frame, whether or not anything of it is in view. The iOS app draws its library
 * the same way: one overlay, every outline first and then every line.
 *
 * So one hike added, removed or recolored has MapLibre read the whole library's lines again. It
 * does that off the main thread, and keeps the lines it has on the map until the new ones are
 * ready. The features are made off the main thread too, and one whose hike kept its line keeps its
 * geometry ([LibraryLineCollection]).
 */

/** The [Feature] property holding a hike's own color, opaque: the layers fade it. */
internal const val LIBRARY_LINE_COLOR_PROPERTY = "color"

/** The [Feature] property holding a hike's place among the lines, the oldest lowest and first drawn. */
internal const val LIBRARY_LINE_ORDER_PROPERTY = "order"

private const val LIBRARY_LINE_OPACITY = 0.6f
private const val LIBRARY_LINE_WIDTH_DP = 3.5f
private const val BORDER_SIDES = 2f

/**
 * One of the two layers the library is drawn with. [color] is `null` where each line is drawn in
 * its own.
 */
internal data class LibraryLineLayerSpec(val id: String, val color: Color?, val widthDp: Float, val opacity: Float)

/**
 * The layers the library is drawn with, bottom first: every line's outline, colored as [outline]
 * says for a line nobody picked a border for, and every line over them, line and outline faded
 * together. They are the same two for any library.
 */
internal fun libraryLineLayerSpecs(outline: MapLineOutline): List<LibraryLineLayerSpec> {
    val borderDp = RouteBorder.width(LIBRARY_LINE_WIDTH_DP.toDouble()).toFloat()
    return listOf(
        LibraryLineLayerSpec(
            id = "library-line-border",
            color = outline.color,
            widthDp = LIBRARY_LINE_WIDTH_DP + borderDp * BORDER_SIDES,
            opacity = LIBRARY_LINE_OPACITY
        ),
        LibraryLineLayerSpec(
            id = "library-line-stroke",
            color = null,
            widthDp = LIBRARY_LINE_WIDTH_DP,
            opacity = LIBRARY_LINE_OPACITY
        )
    )
}

/**
 * The library as the map's one source holds it: [features], one for each hike with a line to draw.
 *
 * [updatedTo] keeps the geometry of every hike whose line did not change. That is less to make, but
 * above all MapLibre Compose compares a source's new data with its old on the main thread: a
 * geometry kept is told from itself at once, where one made again is compared point by point.
 */
internal class LibraryLineCollection private constructor(
    val features: FeatureCollection<MultiLineString, JsonObject>,
    private val drawn: Map<HikeId, DrawnRuns>
) {
    /** A hike's walked runs, and the geometry made of them. */
    private class DrawnRuns(val runs: List<List<GeoCoordinate>>, val geometry: MultiLineString)

    /**
     * The collection of [libraryLines], which come newest first, as the library lists them, and are
     * drawn oldest first, so the newest lies on top. A hike's walked runs stay apart in its
     * feature: nothing is drawn over a pause between them.
     */
    fun updatedTo(libraryLines: List<MapLibraryLineOverlay>): LibraryLineCollection {
        val nextDrawn = HashMap<HikeId, DrawnRuns>()
        val nextFeatures = ArrayList<Feature<MultiLineString, JsonObject>>(libraryLines.size)
        for (line in libraryLines.asReversed()) {
            val runs = drawn[line.hikeId]?.takeIf { it.runs == line.runs } ?: drawnRuns(line.runs) ?: continue
            nextDrawn[line.hikeId] = runs
            nextFeatures.add(Feature(runs.geometry, propertiesOf(line, order = nextFeatures.size)))
        }
        return LibraryLineCollection(FeatureCollection(nextFeatures), nextDrawn)
    }

    private fun drawnRuns(runs: List<List<GeoCoordinate>>): DrawnRuns? =
        toPositionLines(runs).takeIf { it.isNotEmpty() }?.let { DrawnRuns(runs, MultiLineString(it)) }

    private fun propertiesOf(line: MapLibraryLineOverlay, order: Int) = JsonObject(
        mapOf(
            LIBRARY_LINE_COLOR_PROPERTY to JsonPrimitive(libraryLineColorHex(line.tintHex)),
            LIBRARY_LINE_ORDER_PROPERTY to JsonPrimitive(order)
        )
    )

    companion object {
        val Empty = LibraryLineCollection(FeatureCollection(emptyList()), emptyMap())
    }
}

/** [tintHex] as the map reads it: without the transparency it may carry, the default tint if it is none. */
private fun libraryLineColorHex(tintHex: String): String {
    val defaultTint = parseHexColorOrDefault(RouteTint.DEFAULT_HEX, Color.Green)
    return colorToRgbHex(parseHexColorOrDefault(tintHex, defaultTint))
}

/**
 * Draws every unselected finished hike in the user's library beneath the selected route, each
 * outlined as the map says ([outline]). Their features are made on [dispatcher].
 */
@Composable
@MaplibreComposable
internal fun LibraryLineOverlayLayers(
    libraryLines: List<MapLibraryLineOverlay>,
    outline: MapLineOutline,
    dispatcher: CoroutineDispatcher
) {
    if (libraryLines.isEmpty()) return
    val collection by produceState(LibraryLineCollection.Empty, libraryLines, dispatcher) {
        val drawn = value
        value = withContext(dispatcher) { drawn.updatedTo(libraryLines) }
    }
    LibraryLineLayers(collection = collection, outline = outline)
}

/** The library's one source, holding [collection], and the layers over it. */
@Composable
@MaplibreComposable
internal fun LibraryLineLayers(collection: LibraryLineCollection, outline: MapLineOutline) {
    val source = rememberGeoJsonSource(data = GeoJsonData.Features(collection.features))
    for (spec in libraryLineLayerSpecs(outline)) {
        LineLayer(
            id = spec.id,
            source = source,
            sortKey = feature[LIBRARY_LINE_ORDER_PROPERTY].asNumber(),
            color = spec.color?.let { const(it) } ?: feature[LIBRARY_LINE_COLOR_PROPERTY].convertToColor(),
            width = const(spec.widthDp.dp),
            opacity = const(spec.opacity),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round)
        )
    }
}
