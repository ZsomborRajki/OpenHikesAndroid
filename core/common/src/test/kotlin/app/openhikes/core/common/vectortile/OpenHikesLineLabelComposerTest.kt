package app.openhikes.core.common.vectortile

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesLineLabelComposerTest {
    /** A way running out over the tile's right edge into its buffer, as the archive cuts one. */
    private val crossingEdge = listOf(MvtPoint(3_800, 200), MvtPoint(4_200, 260))
    private val inside = listOf(MvtPoint(100, 100), MvtPoint(900, 900))

    private fun way(vararg properties: Pair<String, String>, points: List<MvtPoint> = inside) = MvtFeature(
        type = MvtGeometryType.LINE_STRING,
        properties = properties.associate { (key, value) -> key to MvtValue.Text(value) },
        geometry = MvtGeometryCodec.encodeLines(listOf(points))
    )

    private fun roads(vararg features: MvtFeature) = MvtLayer(name = "roads", features = features.toList())

    private data class Written(val label: String, val group: String, val minZoom: Long, val sort: Long)

    private fun written(layers: List<MvtLayer>, name: String, groupKey: String): List<Written> =
        layers.firstOrNull { it.name == name }?.features.orEmpty().map { feature ->
            Written(
                label = feature.string(OpenHikesLineLabelComposer.PROP_LABEL)!!,
                group = feature.string(groupKey)!!,
                minZoom = feature.long(OpenHikesLineLabelComposer.PROP_MIN_ZOOM),
                sort = feature.long(OpenHikesLineLabelComposer.PROP_SORT)
            )
        }

    private fun names(layers: List<MvtLayer>) =
        written(layers, OpenHikesLineLabelComposer.OUTPUT_LINE_LABELS, OpenHikesLineLabelComposer.PROP_CATEGORY)

    private fun plates(layers: List<MvtLayer>) =
        written(layers, OpenHikesLineLabelComposer.OUTPUT_ROAD_NUMBERS, OpenHikesLineLabelComposer.PROP_ROAD)

    @Test
    fun namesStreetsAndPathsInTheAppLanguageFromTheirFirstZoom() {
        val layers = OpenHikesLineLabelComposer.layers(
            roads(
                way("kind" to "major_road", "kind_detail" to "primary", "name" to "Bahnhofstrasse"),
                way("kind" to "major_road", "kind_detail" to "tertiary", "name" to "Dorfstrasse"),
                way("kind" to "minor_road", "kind_detail" to "residential", "name" to "Gässli", "name:fr" to "Ruelle"),
                way("kind" to "path", "kind_detail" to "path", "name" to "Höhenweg"),
                way("kind" to "path", "kind_detail" to "pedestrian", "name" to "Marktplatz"),
                way("kind" to "other", "kind_detail" to "living_street", "name" to "Wohnweg"),
                way("kind" to "highway", "kind_detail" to "motorway", "name" to "Autobahn")
            ),
            language = "fr"
        )

        assertThat(names(layers)).containsExactly(
            Written("Bahnhofstrasse", "major_road", 13, 0),
            Written("Dorfstrasse", "tertiary_road", 14, 1),
            Written("Ruelle", "minor_road", 15, 2),
            Written("Höhenweg", "path", 15, 4),
            Written("Marktplatz", "minor_road", 15, 2),
            Written("Wohnweg", "minor_road", 15, 2),
            Written("Autobahn", "major_road", 13, 0)
        )
    }

    @Test
    fun leavesUnnamedWaysRailwaysPlatformsAndLiftsUnnamed() {
        val layers = OpenHikesLineLabelComposer.layers(
            roads(
                way("kind" to "path", "kind_detail" to "footway"),
                way("kind" to "path", "kind_detail" to "track", "name" to " "),
                way("kind" to "rail", "kind_detail" to "rail", "name" to "Bergbahn"),
                way("kind" to "path", "kind_detail" to "platform", "name" to "Gleis 1"),
                way("kind" to "aerialway", "kind_detail" to "cable_car", "name" to "Schilthornbahn"),
                way("kind" to "other", "kind_detail" to "platform", "name" to "Perron"),
                // A sidewalk and a crossing carry their street's name, which the street writes.
                way("kind" to "path", "kind_detail" to "sidewalk", "name" to "Bundesgasse"),
                way("kind" to "path", "kind_detail" to "crossing", "name" to "Bundesgasse")
            ),
            language = "en"
        )

        assertThat(layers).isEmpty()
    }

    @Test
    fun putsAMainRoadsNumbersOnOnePlateAsTheDataWritesThem() {
        val layers = OpenHikesLineLabelComposer.layers(
            roads(
                way("kind" to "major_road", "kind_detail" to "primary", "ref" to "1;12", "name" to "Bollwerk"),
                way("kind" to "highway", "kind_detail" to "motorway", "ref" to "A 1"),
                way("kind" to "major_road", "kind_detail" to "trunk", "ref" to "N 205"),
                way("kind" to "major_road", "kind_detail" to "secondary", "ref" to " B5343 ; "),
                way("kind" to "major_road", "kind_detail" to "tertiary", "ref" to "L2122"),
                // A link, a railway's line number and a plate Carto has no room for get none.
                way("kind" to "major_road", "kind_detail" to "primary_link", "ref" to "A3290"),
                way("kind" to "rail", "kind_detail" to "rail", "ref" to "101 01"),
                way("kind" to "major_road", "kind_detail" to "primary", "ref" to "1;2;3;4;5"),
                way("kind" to "major_road", "kind_detail" to "primary", "ref" to "ABCDEFGHIJKL")
            ),
            language = "en"
        )

        assertThat(plates(layers)).containsExactly(
            Written("1\n12", "primary", 11, 2),
            Written("A 1", "motorway", 10, 0),
            Written("N 205", "trunk", 11, 1),
            Written("B5343", "secondary", 12, 3),
            Written("L2122", "tertiary", 13, 4)
        )
        assertThat(names(layers).map { it.label }).containsExactly("Bollwerk")
    }

    @Test
    fun writesTheFirstNumberAlongMinorRoadsAndTracks() {
        val layers = OpenHikesLineLabelComposer.layers(
            roads(
                way("kind" to "minor_road", "kind_detail" to "unclassified", "ref" to "K 12;K 14"),
                way("kind" to "path", "kind_detail" to "track", "ref" to "FW 3", "name" to "Waldweg"),
                way("kind" to "minor_road", "kind_detail" to "service", "ref" to "7")
            ),
            language = "en"
        )

        assertThat(names(layers)).containsExactly(
            Written("K 12", "minor_road_number", 15, 3),
            Written("Waldweg", "path", 15, 4),
            Written("FW 3", "track_number", 15, 5)
        )
        assertThat(plates(layers)).isEmpty()
    }

    @Test
    fun cutsALongNameToWholeCharactersAndKeepsAWayRunningIntoTheBuffer() {
        val long = "Sentier des Quatre Lacs et des Alpages du Haut-Val-de-Bagnes 🇨🇭".repeat(3)
        val layers = OpenHikesLineLabelComposer.layers(
            roads(way("kind" to "path", "kind_detail" to "footway", "name" to long, points = crossingEdge)),
            language = "en"
        )

        val feature = layers.single().features.single()
        val label = feature.string(OpenHikesLineLabelComposer.PROP_LABEL)!!
        assertThat(label.codePointCount(0, label.length)).isAtMost(OpenHikesLabelTileComposer.MAX_NAME_CHARACTERS * 2)
        assertThat(long).startsWith(label)
        // MapLibre places a name across a tile's edge from the line in the buffer, so it is kept whole.
        assertThat(MvtGeometryCodec.decodeLines(feature.geometry)).containsExactly(crossingEdge)
    }

    @Test
    fun writesANameOrNumberWithLineBreaksAndControlCharactersOnOneLine() {
        val layers = OpenHikesLineLabelComposer.layers(
            roads(
                way("kind" to "minor_road", "kind_detail" to "residential", "name" to "Rue\n de\t\u0007la  Gare"),
                way("kind" to "path", "kind_detail" to "path", "name" to "\u0000\n"),
                way("kind" to "path", "kind_detail" to "track", "ref" to "FW\r\n3;" + "9".repeat(500)),
                way("kind" to "major_road", "kind_detail" to "primary", "ref" to "1\n2\n3\n4\n5;12"),
                // A right-to-left name keeps its direction marks.
                way("kind" to "minor_road", "kind_detail" to "residential", "name" to "\u200Fשדרות רוטשילד")
            ),
            language = "en"
        )

        assertThat(names(layers).map { it.label })
            .containsExactly("Rue de la Gare", "FW 3", "\u200Fשדרות רוטשילד")
        assertThat(plates(layers).map { it.label }).containsExactly("1 2 3 4 5\n12")
        val longFirst = OpenHikesLineLabelComposer.firstRoadNumber("9".repeat(500))!!
        assertThat(longFirst.length).isEqualTo(OpenHikesLabelTileComposer.MAX_NAME_CHARACTERS)
    }

    @Test
    fun readsANumbersCharactersNotItsUtf16Units() {
        assertThat(OpenHikesLineLabelComposer.roadNumbers("東名高速道路;E1"))
            .containsExactly("東名高速道路", "E1")
            .inOrder()
        assertThat(OpenHikesLineLabelComposer.roadNumbers("")).isEmpty()
        assertThat(OpenHikesLineLabelComposer.roadNumbers(null)).isEmpty()
        assertThat(OpenHikesLineLabelComposer.firstRoadNumber(";FW 3;FW 4")).isEqualTo("FW 3")
    }

    @Test
    fun namesWaterwaysAlongLinesInTheAppLanguageAndIgnoresWaterPolygons() {
        val water = MvtLayer(
            name = "water",
            features = listOf(
                way("kind" to "river", "name" to "Aare", "name:fr" to "Aar"),
                way("kind" to "canal", "name" to "Nidau-Büren-Kanal"),
                way("kind" to "stream", "name" to "Lütschine"),
                way("kind" to "river", "name" to " "),
                MvtFeature(
                    type = MvtGeometryType.POLYGON,
                    properties = mapOf("kind" to MvtValue.Text("lake"), "name" to MvtValue.Text("Thunersee")),
                    geometry = MvtGeometryCodec.encodePolygons(
                        listOf(MvtPolygon(listOf(MvtPoint(0, 0), MvtPoint(100, 0), MvtPoint(100, 100))))
                    )
                )
            )
        )

        val layers = OpenHikesLineLabelComposer.layers(roads = null, water = water, language = "fr")

        assertThat(names(layers)).containsExactly(
            Written("Aar", "river", 13, 6),
            Written("Nidau-Büren-Kanal", "canal", 14, 7),
            Written("Lütschine", "stream", 15, 8)
        )
    }

    @Test
    fun keepsAWaterwayNameOnItsRiverWhenTheWaterLayerUsesAnotherExtent() {
        val water = MvtLayer(
            name = "water",
            extent = 8_192,
            features = listOf(
                way(
                    "kind" to "river",
                    "name" to "Aare",
                    points = listOf(MvtPoint(4_096, 4_096), MvtPoint(8_000, 6_000))
                )
            )
        )
        val roads = MvtLayer(
            name = "roads",
            extent = 4_096,
            features = listOf(
                way(
                    "kind" to "minor_road",
                    "name" to "Weg"
                )
            )
        )

        val layer = OpenHikesLineLabelComposer.layers(roads = roads, water = water, language = "de")
            .single { it.name == OpenHikesLineLabelComposer.OUTPUT_LINE_LABELS }
        val river = layer.features.single { it.string(OpenHikesLineLabelComposer.PROP_LABEL) == "Aare" }

        assertThat(layer.extent).isEqualTo(4_096)
        assertThat(MvtGeometryCodec.decodeLines(river.geometry))
            .containsExactly(listOf(MvtPoint(2_048, 2_048), MvtPoint(4_000, 3_000)))
    }

    @Test
    fun theLabelTileCarriesTheLineNamesBesideThePlaceNames() {
        val basemap = MapboxVectorTile.encode(
            MapboxVectorTile(
                mapOf(
                    "roads" to roads(
                        way("kind" to "minor_road", "kind_detail" to "residential", "name" to "Gässli"),
                        way("kind" to "major_road", "kind_detail" to "primary", "ref" to "6")
                    )
                )
            )
        )

        val bytes = OpenHikesLabelTileComposer.compose(
            basemapBytes = basemap,
            extrasBytes = null,
            language = "en",
            heightText = { "" }
        )

        val layers = MapboxVectorTile.decode(bytes).layers
        assertThat(layers.keys).containsExactly(
            OpenHikesLineLabelComposer.OUTPUT_LINE_LABELS,
            OpenHikesLineLabelComposer.OUTPUT_ROAD_NUMBERS
        )
        assertThat(names(layers.values.toList()).map { it.label }).containsExactly("Gässli")
        assertThat(plates(layers.values.toList()).map { it.label }).containsExactly("6")
    }

    private fun MvtFeature.long(key: String): Long = (properties.getValue(key) as MvtValue.IntNum).value
}
