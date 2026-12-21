package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesAddressLabelComposerTest {
    private fun point(x: Int, y: Int, vararg properties: Pair<String, Any>): MvtFeature = MvtFeature(
        type = MvtGeometryType.POINT,
        properties = properties.associate { (key, value) ->
            key to when (value) {
                is String -> MvtValue.Text(value)
                is Int -> MvtValue.IntNum(value.toLong())
                is Double -> MvtValue.DoubleNum(value)
                else -> error("Unsupported $value")
            }
        },
        geometry = intArrayOf(9, (x shl 1) xor (x shr 31), (y shl 1) xor (y shr 31))
    )

    private fun tile(vararg layers: Pair<String, List<MvtFeature>>): ByteArray = MapboxVectorTile.encode(
        MapboxVectorTile(layers.associate { (name, features) -> name to MvtLayer(name = name, features = features) })
    )

    @Test
    fun buildingNameRequiresMoreThanThreeThousandPixelsBeforeCartoZoomSeventeen() {
        for (zoom in 13..15) {
            val threshold = 3000.0 / (1L shl (2 * (zoom + 1)))
            assertThat(OpenHikesAddressLabelComposer.buildingNameMinZoom(threshold)).isEqualTo(zoom + 1)
            assertThat(OpenHikesAddressLabelComposer.buildingNameMinZoom(Math.nextUp(threshold))).isEqualTo(zoom)
        }
    }

    @Test
    fun extractsHouseNumbersFromBuildingAddressPointsAndShortensLongRanges() {
        val buildings = MvtLayer(
            name = "buildings",
            features = listOf(
                point(100, 200, "kind" to "address", "addr_housenumber" to "42A"),
                point(300, 400, "kind" to "address", "addr_housenumber" to "1, 2, 3, 4, 5"),
                point(500, 600, "kind" to "address", "addr_housenumber" to "10;12;14;16"),
                point(700, 800, "kind" to "address", "addr_housenumber" to "1,2;3,4,5,6"),
                point(900, 1000, "kind" to "address", "addr_housenumber" to " "),
                point(1100, 1200, "kind" to "building", "addr_housenumber" to "99"),
                point(-20, 200, "kind" to "address", "addr_housenumber" to "7")
            )
        )

        val layer = OpenHikesAddressLabelComposer.houseNumbersLayer(buildings, targetExtent = 4096)!!
        val labels = layer.features.map { it.string(OpenHikesAddressLabelComposer.PROP_LABEL) }

        assertThat(layer.name).isEqualTo(OpenHikesAddressLabelComposer.OUTPUT_HOUSE_NUMBERS)
        assertThat(layer.features.map { it.number("min_zoom") }.distinct()).containsExactly(16.0)
        assertThat(labels).containsExactly("42A", "1…\u20605", "10…\u206016", "1,2;3,4,5,6")
    }

    @Test
    fun computesBuildingNameZoomFromAreaAndDeduplicatesNearbyPointLabels() {
        val extras = MvtLayer(
            name = "building_names",
            features = listOf(
                // Large landmark: area * 4^14 > 3000 -> camera zoom 13
                point(500, 500, "name" to "Kunsthaus", "name:en" to "Art Museum", "area" to 0.00002),
                // Small building: camera zoom 16
                point(1000, 1000, "name" to "Bakery", "area" to 0.00000005),
                // Same-named point label within 48px -> suppressed
                point(2000, 2000, "name" to "Grand Hotel", "area" to 0.000001),
                // Same-named point label farther than 48px -> kept
                point(3000, 3000, "name" to "Grand Hotel", "area" to 0.000001)
            )
        )
        val existing = mapOf(
            // At (2020, 2010), distance from (2000, 2000) in map dp is ~2.8 (< 48px).
            "Grand Hotel" to listOf(OpenHikesAddressLabelComposer.NamedPoint(2020, 2010, minZoom = 15))
        )

        val layer = OpenHikesAddressLabelComposer.buildingNamesLayer(
            buildingNames = extras,
            language = "en",
            targetExtent = 4096,
            extrasTile = null,
            targetTile = null,
            existingNamesByText = existing
        )!!
        val written = layer.features.associate { feature ->
            feature.string(OpenHikesAddressLabelComposer.PROP_LABEL)!! to
                (feature.properties.getValue(OpenHikesAddressLabelComposer.PROP_MIN_ZOOM) as MvtValue.IntNum).value
        }

        assertThat(layer.name).isEqualTo(OpenHikesAddressLabelComposer.OUTPUT_BUILDING_NAMES)
        assertThat(written).containsExactly(
            "Art Museum",
            13L,
            "Bakery",
            16L,
            "Grand Hotel",
            15L
        )
    }

    @Test
    fun scalesAncestorExtrasBuildingNamesIntoDeeperTargetTile() {
        val extras = MvtLayer(
            name = "building_names",
            features = listOf(
                point(1024, 1024, "name" to "Inside Hall", "area" to 0.00002),
                point(3072, 3072, "name" to "Outside Hall", "area" to 0.00002)
            )
        )

        val layer = OpenHikesAddressLabelComposer.buildingNamesLayer(
            buildingNames = extras,
            language = "en",
            targetExtent = 4096,
            extrasTile = TileAddress(z = 14, x = 0, y = 0),
            targetTile = TileAddress(z = 15, x = 0, y = 0),
            existingNamesByText = emptyMap()
        )!!
        val feature = layer.features.single()

        assertThat(feature.string(OpenHikesAddressLabelComposer.PROP_LABEL)).isEqualTo("Inside Hall")
        assertThat(feature.geometry.toList()).containsExactly(9, 2048 shl 1, 2048 shl 1).inOrder()
    }

    @Test
    fun keepsALargeBuildingNameUntilTheSameNamedPointLabelIsWritten() {
        val basemap = tile(
            "pois" to listOf(
                point(2000, 2000, "kind" to "restaurant", "name" to "Seerose"),
                point(3000, 3000, "kind" to "hotel", "name" to "Bären")
            )
        )
        val extras = tile(
            "building_names" to listOf(
                // Large enough for camera zoom 13. The full restaurant symbol and name start at 17.
                point(2010, 2005, "name" to "Seerose", "area" to 0.00002),
                // Written from z15, where the hotel already names itself.
                point(3010, 3005, "name" to "Bären", "area" to 0.000001)
            )
        )

        val layers = MapboxVectorTile.decode(
            OpenHikesLabelTileComposer.compose(
                basemapBytes = basemap,
                extrasBytes = extras,
                language = "en",
                heightText = { "" }
            )
        ).layers
        val feature = layers.getValue(OpenHikesAddressLabelComposer.OUTPUT_BUILDING_NAMES).features.single()
        fun zoom(key: String) = (feature.properties.getValue(key) as MvtValue.IntNum).value

        assertThat(feature.string(OpenHikesAddressLabelComposer.PROP_LABEL)).isEqualTo("Seerose")
        assertThat(zoom(OpenHikesAddressLabelComposer.PROP_MIN_ZOOM)).isEqualTo(13L)
        assertThat(zoom(OpenHikesAddressLabelComposer.PROP_MAX_ZOOM)).isEqualTo(17L)
    }

    @Test
    fun writesTheBuildingNameAgainAfterTheSameNamedPointLabelExpires() {
        val extras = tile(
            "pois" to listOf(point(2000, 2000, "kind" to "school", "name" to "Academy", "area" to 0.000002)),
            "building_names" to listOf(point(2010, 2005, "name" to "Academy", "area" to 0.00002))
        )
        val layers = MapboxVectorTile.decode(
            OpenHikesLabelTileComposer.compose(
                basemapBytes = byteArrayOf(),
                extrasBytes = extras,
                language = "en",
                heightText = { "" }
            )
        ).layers
        fun visibility(feature: MvtFeature) = feature.number("min_zoom") to feature.number("max_zoom")

        val area = layers.getValue(OpenHikesLabelTileComposer.OUTPUT_LAYER).features.single()
        assertThat(visibility(area)).isEqualTo(15.0 to 19.0)
        val buildings = layers.getValue(OpenHikesAddressLabelComposer.OUTPUT_BUILDING_NAMES).features
        assertThat(buildings.map { it.string("label") }.distinct()).containsExactly("Academy")
        assertThat(buildings.map(::visibility)).containsExactly(
            13.0 to 15.0,
            19.0 to OpenHikesLabelCategory.NO_LAST_ZOOM.toDouble()
        ).inOrder()
    }

    @Test
    fun labelTileCarriesBuildingNamesAndHouseNumbersAlongsidePointLabels() {
        val basemap = tile(
            "buildings" to listOf(point(400, 400, "kind" to "address", "addr_housenumber" to "12B")),
            "pois" to listOf(point(2000, 2000, "kind" to "hotel", "name" to "Hotel Krone"))
        )
        val extras = tile(
            "building_names" to listOf(
                point(1000, 1000, "name" to "Town Hall", "area" to 0.00001),
                point(2010, 2005, "name" to "Hotel Krone", "area" to 0.000001)
            )
        )

        val bytes = OpenHikesLabelTileComposer.compose(
            basemapBytes = basemap,
            extrasBytes = extras,
            language = "en",
            heightText = { "" }
        )
        val layers = MapboxVectorTile.decode(bytes).layers

        assertThat(layers.keys).containsAtLeast(
            OpenHikesLabelTileComposer.OUTPUT_LAYER,
            OpenHikesAddressLabelComposer.OUTPUT_BUILDING_NAMES,
            OpenHikesAddressLabelComposer.OUTPUT_HOUSE_NUMBERS
        )
        assertThat(
            layers.getValue(OpenHikesAddressLabelComposer.OUTPUT_HOUSE_NUMBERS)
                .features
                .map { it.string(OpenHikesAddressLabelComposer.PROP_LABEL) }
        ).containsExactly("12B")
        // Hotel Krone is already named as a POI at the same spot, so only Town Hall stays in building_names.
        assertThat(
            layers.getValue(OpenHikesAddressLabelComposer.OUTPUT_BUILDING_NAMES)
                .features
                .map { it.string(OpenHikesAddressLabelComposer.PROP_LABEL) }
        ).containsExactly("Town Hall")
    }
}
