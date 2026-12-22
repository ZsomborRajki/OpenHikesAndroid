package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesLabelTileComposerTest {
    private val meters: (Double) -> String = { "${it.toInt()} m" }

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

    private data class Written(
        val label: String,
        val category: String,
        val minZoom: Long,
        val sort: Double,
        val maxZoom: Long = 0
    )

    private fun compose(
        basemap: ByteArray,
        extras: ByteArray? = null,
        language: String = "en",
        extrasTile: TileAddress? = null,
        targetTile: TileAddress? = null
    ): List<Written> {
        val bytes = OpenHikesLabelTileComposer.compose(
            basemapBytes = basemap,
            extrasBytes = extras,
            language = language,
            heightText = meters,
            extrasTile = extrasTile,
            targetTile = targetTile
        )
        if (bytes.isEmpty()) return emptyList()
        val layer = MapboxVectorTile.decode(bytes).layers.getValue(OpenHikesLabelTileComposer.OUTPUT_LAYER)
        return layer.features.map { feature ->
            Written(
                label = feature.string(OpenHikesLabelTileComposer.PROP_LABEL)!!,
                category = feature.string(OpenHikesLabelTileComposer.PROP_CATEGORY)!!,
                minZoom = feature.long(OpenHikesLabelTileComposer.PROP_MIN_ZOOM),
                sort = (feature.properties.getValue(OpenHikesLabelTileComposer.PROP_SORT) as MvtValue.DoubleNum).value,
                maxZoom = feature.long(OpenHikesLabelTileComposer.PROP_MAX_ZOOM)
            )
        }
    }

    @Test
    fun writesNamesInTheAppLanguageAndFallsBackToTheLocalName() {
        val basemap = tile(
            "places" to listOf(
                point(100, 100, "kind" to "locality", "kind_detail" to "village", "name" to "Lauterbrunnen"),
                point(
                    200,
                    200,
                    "kind" to "locality",
                    "kind_detail" to "town",
                    "name" to "Interlaken",
                    "name:ru" to "Интерлакен"
                ),
                point(300, 300, "kind" to "locality", "kind_detail" to "village", "name:ru" to "Безымянное"),
                point(400, 400, "kind" to "locality", "kind_detail" to "village", "name" to " "),
                point(
                    500,
                    500,
                    "kind" to "locality",
                    "kind_detail" to "city",
                    "name" to "Helsinki",
                    "name:sv" to "Helsingfors"
                )
            )
        )

        assertThat(compose(basemap, language = "ru").map { it.label })
            .containsExactly("Интерлакен", "Lauterbrunnen", "Безымянное", "Helsinki")
        assertThat(compose(basemap, language = "de").map { it.label })
            .containsExactly("Interlaken", "Lauterbrunnen", "Helsinki")
        assertThat(compose(basemap, language = "sv").map { it.label })
            .containsExactly("Interlaken", "Lauterbrunnen", "Helsingfors")
    }

    @Test
    fun writesHeightsUnderSummitsPassesAndHutsOnly() {
        val basemap = tile(
            "places" to listOf(
                point(10, 10, "kind" to "locality", "kind_detail" to "village", "name" to "Mürren", "elevation" to 1638)
            ),
            "pois" to listOf(
                point(20, 20, "kind" to "peak", "name" to "Schilthorn", "elevation" to 2973, "min_zoom" to 12),
                point(30, 30, "kind" to "peak", "elevation" to 2462),
                point(40, 40, "kind" to "peak", "name" to "Ars"),
                point(50, 50, "kind" to "saddle", "name" to "Sefinenfurgge", "elevation" to 2612.4),
                point(60, 60, "kind" to "restaurant", "name" to "Piz Gloria", "elevation" to 2970)
            )
        )

        assertThat(compose(basemap).map { it.label }).containsExactly(
            "Mürren",
            "Schilthorn\n2973 m",
            "2462 m",
            "Ars",
            "Sefinenfurgge\n2612 m",
            "Piz Gloria"
        )
    }

    @Test
    fun namesAHutOnceWhereTheExtrasGiveItTooAndKeepsTheBasemapsOtherHuts() {
        val basemap = tile(
            "pois" to listOf(
                point(
                    1000,
                    1000,
                    "kind" to "alpine_hut",
                    "name" to "Schilthornhütte",
                    "elevation" to 2432,
                    "min_zoom" to 15
                ),
                point(3000, 3000, "kind" to "alpine_hut", "name" to "Rotstockhütte", "min_zoom" to 15)
            )
        )
        val extras = tile(
            "pois" to listOf(
                point(1004, 998, "kind" to "alpine_hut", "name" to "Schilthornhütte", "elevation" to 2432.0),
                point(2000, 2000, "kind" to "station", "name" to "Mürren")
            )
        )

        val written = compose(basemap, extras)

        assertThat(written.map { it.label }).containsExactly("Schilthornhütte\n2432 m", "Rotstockhütte", "Mürren")
        // The extras' hut is named from the hut category's own zoom, not the basemap's later one.
        assertThat(written.first { it.label.startsWith("Schilthornhütte") }.minZoom).isEqualTo(13)
        assertThat(written.first { it.label == "Rotstockhütte" }.minZoom).isEqualTo(15)
        assertThat(written.first { it.label == "Mürren" }.category).isEqualTo(OpenHikesLabelCategory.STATION.key)
    }

    @Test
    fun holdsANameBackToItsCategoryZoomOrTheArchivesWhicheverIsLater() {
        val basemap = tile(
            "places" to listOf(
                point(10, 10, "kind" to "locality", "kind_detail" to "village", "name" to "Isenfluh", "min_zoom" to 11),
                point(20, 20, "kind" to "locality", "kind_detail" to "city", "name" to "Bern", "min_zoom" to 2),
                point(30, 30, "kind" to "locality", "kind_detail" to "locality", "name" to "Holz", "min_zoom" to 13)
            )
        )

        val written = compose(basemap)

        assertThat(written.associate { it.label to it.minZoom })
            .containsExactly("Bern", 4L, "Isenfluh", 11L, "Holz", 15L)
        assertThat(written.map { it.maxZoom }.toSet()).containsExactly(OpenHikesLabelCategory.NO_LAST_ZOOM.toLong())
        val country = compose(tile("places" to listOf(point(5, 5, "kind" to "country", "name" to "Schweiz"))))
        // A country's name gives way to the valleys' once the map is close.
        assertThat(country.single().maxZoom).isEqualTo(7L)
    }

    @Test
    fun ranksPlacesFirstThenTheHigherSummitAndNamesALakeOnce() {
        val basemap = tile(
            "places" to listOf(
                point(10, 10, "kind" to "locality", "kind_detail" to "hamlet", "name" to "Gimmelwald"),
                point(20, 20, "kind" to "locality", "kind_detail" to "town", "name" to "Interlaken", "sort_key" to 500)
            ),
            "pois" to listOf(
                point(30, 30, "kind" to "peak", "name" to "Low", "elevation" to 1200),
                point(40, 40, "kind" to "peak", "name" to "High", "elevation" to 4158)
            ),
            "water" to listOf(
                point(50, 50, "kind" to "water", "kind_detail" to "lake", "name" to "Thunersee"),
                point(60, 60, "kind" to "water", "kind_detail" to "lake", "name" to "Thunersee"),
                point(70, 70, "kind" to "water", "kind_detail" to "river", "name" to "Aare")
            )
        )

        val written = compose(basemap).sortedBy { it.sort }

        assertThat(written.map { it.label.substringBefore('\n') })
            .containsExactly("Interlaken", "High", "Low", "Thunersee", "Gimmelwald")
            .inOrder()
        assertThat(written.map { it.category }).containsExactly("town", "peak", "peak", "water", "hamlet").inOrder()
    }

    @Test
    fun placesAnAncestorExtrasTilesHutsOnTheDeeperTileAndLeavesOthersOut() {
        val basemap = tile("places" to emptyList())
        // The z14 extras tile's top-left quarter is z15 tile (0, 0); its other quarters are not.
        val extras = tile(
            "pois" to listOf(
                point(1024, 1024, "kind" to "alpine_hut", "name" to "Inside"),
                point(3072, 3072, "kind" to "alpine_hut", "name" to "Outside")
            )
        )

        val bytes = OpenHikesLabelTileComposer.compose(
            basemapBytes = basemap,
            extrasBytes = extras,
            language = "en",
            heightText = meters,
            extrasTile = TileAddress(z = 14, x = 0, y = 0),
            targetTile = TileAddress(z = 15, x = 0, y = 0)
        )
        val feature = MapboxVectorTile.decode(bytes).layers.getValue("labels").features.single()

        assertThat(feature.string("label")).isEqualTo("Inside")
        assertThat(feature.geometry.toList()).containsExactly(9, 2048 shl 1, 2048 shl 1).inOrder()
    }

    @Test
    fun leavesAPointInTheTilesBufferToItsNeighborSoALakeCutByTheEdgeKeepsItsName() {
        // The buffer copy sorts first by position; MapLibre would drop it as outside the tile, and
        // with it the lake's only name here.
        val basemap = tile(
            "water" to listOf(
                point(-40, 100, "kind" to "water", "kind_detail" to "lake", "name" to "Brienzersee"),
                point(30, 100, "kind" to "water", "kind_detail" to "lake", "name" to "Brienzersee")
            ),
            "places" to listOf(
                point(4096, 200, "kind" to "locality", "kind_detail" to "village", "name" to "Next tile's")
            )
        )

        val bytes = OpenHikesLabelTileComposer.compose(basemap, null, "en", meters)
        val features = MapboxVectorTile.decode(bytes).layers.getValue("labels").features

        assertThat(features.map { it.string("label") }).containsExactly("Brienzersee")
        assertThat(features.single().geometry.toList()).containsExactly(9, 30 shl 1, 100 shl 1).inOrder()
    }

    @Test
    fun namesAProtectedAreasEdgeFromItsOwnExtrasTileOnly() {
        val reserve = MvtFeature(
            type = MvtGeometryType.POLYGON,
            properties = mapOf(
                "name" to MvtValue.Text("Nationalpark Harz"),
                "area" to MvtValue.DoubleNum(0.0263),
                "kind" to MvtValue.Text("protected_area")
            ),
            geometry = MvtGeometryCodec.encodePolygons(
                listOf(
                    MvtPolygon(
                        listOf(
                            MvtPoint(-128, -128),
                            MvtPoint(2_000, -128),
                            MvtPoint(2_000, 4_224),
                            MvtPoint(-128, 4_224)
                        )
                    )
                )
            )
        )
        val basemap = tile(
            "places" to listOf(point(100, 100, "kind" to "locality", "kind_detail" to "village", "name" to "Elend"))
        )
        val extras = tile("protected_areas" to listOf(reserve))
        val tileAddress = TileAddress(z = 14, x = 8676, y = 5382)

        fun edges(extrasTile: TileAddress?, targetTile: TileAddress?): List<String> {
            val bytes = OpenHikesLabelTileComposer.compose(
                basemapBytes = basemap,
                extrasBytes = extras,
                language = "de",
                heightText = meters,
                extrasTile = extrasTile,
                targetTile = targetTile,
                tile = tileAddress
            )
            val layer = MapboxVectorTile.decode(bytes).layers[OpenHikesAreaEdgeComposer.OUTPUT_AREA_EDGES]
            return layer?.features.orEmpty().map { it.string(OpenHikesAreaEdgeComposer.PROP_LABEL)!! }
        }

        assertThat(edges(extrasTile = null, targetTile = null).toSet()).containsExactly("Nationalpark Harz")
        // Drawn from a shallower extras tile, the area's cut would fall inside this one.
        assertThat(edges(extrasTile = TileAddress(13, 4338, 2691), targetTile = tileAddress)).isEmpty()
    }

    @Test
    fun cutsAnEndlessNameOnAWholeCharacter() {
        val endless = "Ab́".repeat(10_000)
        val basemap = tile(
            "places" to listOf(point(10, 10, "kind" to "locality", "kind_detail" to "village", "name" to endless))
        )

        val label = compose(basemap).single().label

        assertThat(label).isEqualTo("Ab́".repeat(OpenHikesLabelTileComposer.MAX_NAME_CHARACTERS / 2))
    }

    @Test
    fun namesExpandedPoisAndParksWithCategoryAndAreaBasedZooms() {
        val basemap = tile(
            "pois" to listOf(
                point(100, 100, "kind" to "hospital", "name" to "Inselspital"),
                point(200, 200, "kind" to "pharmacy", "name" to "Bahnhof Apotheke"),
                point(300, 300, "kind" to "bus_stop", "name" to "Zytglogge"),
                point(400, 400, "kind" to "hotel", "name" to "Bellevue"),
                point(500, 500, "kind" to "cafe", "name" to "Café Einstein"),
                point(600, 600, "kind" to "parking", "name" to "Parkhaus Metro"),
                point(700, 700, "kind" to "park", "name" to "Small Park"),
                point(800, 800, "kind" to "station", "name" to "Bern", "min_zoom" to 15)
            )
        )
        val extras = tile(
            "pois" to listOf(
                point(802, 799, "kind" to "station", "name" to "Bern"),
                point(900, 900, "kind" to "park", "name" to "Rosengarten", "area" to 0.0004)
            )
        )

        val written = compose(basemap, extras).associateBy { it.label }

        assertThat(written.keys).containsExactly(
            "Inselspital",
            "Bahnhof Apotheke",
            "Zytglogge",
            "Bellevue",
            "Café Einstein",
            "Parkhaus Metro",
            "Small Park",
            "Bern",
            "Rosengarten"
        )
        assertThat(written.getValue("Inselspital").minZoom).isEqualTo(14L)
        assertThat(written.getValue("Bahnhof Apotheke").minZoom).isEqualTo(15L)
        assertThat(written.getValue("Zytglogge").category).isEqualTo(OpenHikesLabelCategory.BUS_STOP.key)
        assertThat(written.getValue("Bellevue").category).isEqualTo(OpenHikesLabelCategory.LODGING.key)
        assertThat(written.getValue("Café Einstein").category).isEqualTo(OpenHikesLabelCategory.FOOD.key)
        assertThat(written.getValue("Parkhaus Metro").category).isEqualTo(OpenHikesLabelCategory.PARKING.key)
        assertThat(written.getValue("Small Park").minZoom).isEqualTo(14L)
        // Extras station supersedes basemap station at the same spot with its earlier category zoom.
        assertThat(written.getValue("Bern").minZoom).isEqualTo(14L)
        // Large park with area appears earlier than default park zoom.
        assertThat(written.getValue("Rosengarten").minZoom).isLessThan(14L)
    }

    @Test
    fun writesNothingForAnEmptyOrUnreadableTile() {
        assertThat(compose(ByteArray(0))).isEmpty()
        assertThat(compose(byteArrayOf(0x1A, 0x7F, 0x00), extras = byteArrayOf(0x12))).isEmpty()
    }

    private fun MvtFeature.long(key: String): Long = (properties.getValue(key) as MvtValue.IntNum).value
}
