package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.FillLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Polygon
import org.maplibre.spatialk.geojson.Position

private const val MIN_POLYGON_VERTICES = 3

/**
 * Renders offline country polygon outlines above base tiles/hiking routes and below hike routes,
 * colored for the map drawn over [backdrop] (see `CountryOutlineLook.kt`). A change of colors
 * repaints the same layers and sources, so the camera and the chosen country stay put.
 */
@Composable
@MaplibreComposable
internal fun CountryOutlineLayers(outlines: List<MapCountryOutline>, backdrop: CountryOutlineBackdrop) {
    if (outlines.isEmpty()) return

    val colors = rememberCountryOutlineColors(backdrop)
    val buckets = remember(outlines) {
        val byState = outlines.groupBy(CountryOutlineState::of)
        CountryOutlineState.entries.associateWith { state -> buildOutlineFeatures(byState[state].orEmpty()) }
    }
    for (state in CountryOutlineState.entries) {
        OutlineBucketLayer(data = buckets[state], style = countryOutlineStyle(state, colors))
    }
}

@Composable
@MaplibreComposable
private fun OutlineBucketLayer(data: GeoJsonData?, style: CountryOutlineStyle) {
    if (data == null) return
    val source = rememberGeoJsonSource(data = data)
    val fillColor = style.fillColor
    if (fillColor != null && style.fillOpacity > 0f) {
        FillLayer(
            id = "${style.idPrefix}-fill",
            source = source,
            color = const(fillColor),
            opacity = const(style.fillOpacity)
        )
    }
    LineLayer(
        id = "${style.idPrefix}-casing",
        source = source,
        color = const(style.casingColor),
        width = const(style.casingWidthDp.dp),
        opacity = const(style.casingOpacity),
        join = const(LineJoin.Round)
    )
    LineLayer(
        id = "${style.idPrefix}-stroke",
        source = source,
        color = const(style.strokeColor),
        width = const(style.strokeWidthDp.dp),
        opacity = const(style.strokeOpacity),
        join = const(LineJoin.Round)
    )
}

private fun buildOutlineFeatures(outlines: List<MapCountryOutline>): GeoJsonData? {
    val features = ArrayList<Feature<Polygon, JsonObject?>>()
    for (outline in outlines) {
        for (ring in outline.polygons) {
            if (ring.size < MIN_POLYGON_VERTICES) continue
            val positions = ring.map { Position(longitude = it.longitude, latitude = it.latitude) }.toMutableList()
            if (positions.first() != positions.last()) {
                positions.add(positions.first())
            }
            features.add(Feature(Polygon(listOf(positions)), null))
        }
    }
    if (features.isEmpty()) return null
    return GeoJsonData.Features(FeatureCollection(features))
}
