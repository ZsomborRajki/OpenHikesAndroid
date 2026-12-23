package app.openhikes.core.map

import androidx.compose.ui.graphics.Color
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryLineOutline
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteTint
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.MultiLineString
import org.maplibre.spatialk.geojson.toJson

/** The library as the one collection the map draws it from. */
class MapLibreLibraryLineLayersTest {
    @Test
    fun anyLibraryIsDrawnWithAnOutlineAndALineOverItFadedTogether() {
        val (border, stroke) = libraryLineLayerSpecs(MapLineOutline.OverLightMap).also { assertThat(it).hasSize(2) }

        assertThat(border.color).isEqualTo(Color.Black)
        assertWithMessage("each hike's line keeps its own color").that(stroke.color).isNull()
        assertThat(stroke.widthDp).isWithin(1e-6f).of(3.5f)
        assertThat(border.widthDp).isGreaterThan(stroke.widthDp)
        assertThat(listOf(border.opacity, stroke.opacity)).containsExactly(0.6f, 0.6f)
    }

    @Test
    fun theWholeLibraryIsOneCollectionWithAFeatureForEachHike() {
        val library = List(300) { index -> hike("hike-$index", RouteTint.forIndex(index)) }

        val features = featuresOf(library)

        assertThat(features).hasSize(300)
        // The library lists its newest hike first; the newest is drawn last, over the others.
        assertThat(features.map { it.color }).isEqualTo(library.map { it.tintHex }.reversed())
        assertThat(features.map { it.order }).isEqualTo((0 until 300).toList())
    }

    @Test
    fun aHikesColorLosesItsTransparencyAndFallsBackToTheDefaultTint() {
        val features = featuresOf(
            listOf(hike("unreadable", "teal"), hike("faded", "#D85A1780"), hike("plain", "#1e64b4"))
        )

        assertThat(features.map { it.color }).containsExactly("#1E64B4", "#D85A17", RouteTint.DEFAULT_HEX).inOrder()
    }

    @Test
    fun aHikesRunsStayApartAtEveryPause() {
        val route = List(9) { index ->
            RouteCoordinate(
                latitude = 47.7 + index * 0.001,
                longitude = 12.8,
                boundary = RouteBoundary.PAUSED.takeIf { index == 3 || index == 6 }
            )
        }
        val walked = LibraryLineOutline.runs(route)
        assertWithMessage("runs between the pauses").that(walked).hasSize(3)

        val feature = featuresOf(listOf(hike("paused", runs = walked))).single()

        val drawn = feature.geometry.coordinates.map { run ->
            run.map { GeoCoordinate(latitude = it.latitude, longitude = it.longitude) }
        }
        assertThat(drawn).isEqualTo(walked)
    }

    @Test
    fun aHikeWithNoLineToDrawIsLeftOut() {
        val point = GeoCoordinate(47.7, 12.8)

        val features = featuresOf(
            listOf(hike("newest"), hike("nothing", runs = emptyList()), hike("one fix", runs = listOf(listOf(point))))
        )

        assertThat(features.map { it.order }).containsExactly(0)
    }

    @Test
    fun oneHikeChangedLeavesTheOthersGeometriesAsTheyWere() {
        val before = List(4) { index -> hike("hike-$index", runs = Walked.map { it.toList() }) }
        val drawn = LibraryLineCollection.Empty.updatedTo(before)
        val redrawn = listOf(listOf(GeoCoordinate(47.7, 12.8), GeoCoordinate(47.72, 12.83)))

        // The newest is new, hike-0 is recolored, hike-1 redrawn, hike-2 as it was and hike-3 deleted.
        val updated = drawn.updatedTo(
            listOf(hike("new"), before[0].copy(tintHex = "#1E64B4"), before[1].copy(runs = redrawn), before[2])
        )

        val old = drawn.features.features.map { it.geometry }
        val (hike2, hike1, hike0) = updated.features.features
        assertThat(updated.features.features).hasSize(4)
        assertThat(hike2.geometry).isSameInstanceAs(old[1])
        assertThat(hike1.geometry).isNotEqualTo(old[2])
        assertThat(hike1.geometry).hasSize(1)
        assertThat(hike0.geometry).isSameInstanceAs(old[3])
        assertThat(hike0.color).isEqualTo("#1E64B4")
    }

    @Test
    fun theMapReadsTheColorAndTheOrderAsWritten() {
        val text = LibraryLineCollection.Empty
            .updatedTo(listOf(hike("new", "#D85A17"), hike("old", "#1E64B4"))).features.toJson()

        val features = Json.parseToJsonElement(text).jsonObject.getValue("features").jsonArray
        val properties = features.map { it.jsonObject.getValue("properties").jsonObject }
        assertThat(properties.map { it.getValue("color").jsonPrimitive.content })
            .containsExactly("#1E64B4", "#D85A17").inOrder()
        assertThat(properties.map { it.getValue("order").jsonPrimitive.int }).containsExactly(0, 1).inOrder()
        assertWithMessage("an order the map can sort by is a number")
            .that(properties.none { it.getValue("order").jsonPrimitive.isString }).isTrue()
    }

    private fun featuresOf(library: List<MapLibraryLineOverlay>) =
        LibraryLineCollection.Empty.updatedTo(library).features.features

    private val Feature<MultiLineString, JsonObject>.color: String
        get() = properties.getValue(LIBRARY_LINE_COLOR_PROPERTY).jsonPrimitive.content

    private val Feature<MultiLineString, JsonObject>.order: Int
        get() = properties.getValue(LIBRARY_LINE_ORDER_PROPERTY).jsonPrimitive.int

    private fun hike(id: String, tintHex: String = RouteTint.DEFAULT_HEX, runs: List<List<GeoCoordinate>> = Walked) =
        MapLibraryLineOverlay(HikeId(id), tintHex, runs)

    private companion object {
        val Walked = listOf(listOf(GeoCoordinate(47.7, 12.8), GeoCoordinate(47.71, 12.81)))
    }
}
