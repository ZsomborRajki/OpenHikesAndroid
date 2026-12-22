package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class OpenHikesPointCatalogTest {
    @Test
    fun namedAndUnnamedWaterfallsHaveDifferentZoomsAndTheNameIsLocalized() {
        val falls = point("waterfall", "name" to "Wasserfall", "name:en" to "Falls")
        val tile = compose(base = listOf(falls, point("waterfall")))
        assertThat(tile.icons.map { it.number("min_zoom") }).containsExactly(14.0, 15.0)
        assertThat(tile.labels.single().string("label")).isEqualTo("Falls")
        assertThat(tile.icons.first().string("dark_icon")).isEqualTo("dark-carto-natural-waterfall")
    }

    @Test
    fun archiveZoomRanksCartoPointsWithoutDelayingTheInnsbruckBusStop() {
        val tile = compose(
            base = listOf(
                point("bus_stop", "name" to "Polizeidirektion", "min_zoom" to 18),
                point("castle", "name" to "Castle", "min_zoom" to 15)
            )
        )
        val (small, bus, castle) = tile.icons
        assertThat(small.number("min_zoom")).isEqualTo(15.0)
        assertThat(small.number("max_zoom")).isEqualTo(bus.number("min_zoom"))
        assertThat(bus.string("icon")).isEqualTo("carto-highway-bus_stop")
        assertThat(bus.number("min_zoom")).isEqualTo(16.0)
        assertThat(bus.number("sort")).isEqualTo(18.0)
        assertThat(castle.number("sort")).isEqualTo(15.0)
        assertThat(castle.number("min_zoom")).isEqualTo(14.0)
        assertThat(tile.labels.map { it.number("min_zoom") }).containsExactly(16.0, 15.0)
    }

    @Test
    fun largerAreasClaimRoomBeforeSmallerAreasAndPoints() {
        val tile = compose(
            base = listOf(point("castle", "min_zoom" to 14)),
            extras = listOf(point("parking", "area" to 0.0001), point("parking", "area" to 0.0002))
        )
        val (small, large, castle) = tile.icons.map { it.number("sort")!! }
        assertThat(large).isLessThan(small)
        assertThat(small).isLessThan(castle)
    }

    @Test
    fun aShopDotGivesWayToThePictogramAndNameOnTheSameOfflineTile() {
        val tile = compose(base = listOf(point("bakery", "name" to "Bread", "min_zoom" to 16)))
        val (dot, bakery) = tile.icons.sortedBy { it.number("min_zoom") }
        assertThat(tile.icons).hasSize(2)
        assertThat(dot.string("icon")).startsWith("carto-dot")
        assertThat(dot.number("min_zoom")).isEqualTo(16.0)
        assertThat(dot.number("max_zoom")).isEqualTo(bakery.number("min_zoom"))
        assertThat(bakery.string("icon")).isEqualTo("carto-shop-bakery")
        assertThat(bakery.number("min_zoom")).isEqualTo(17.0)
        val name = tile.labels.single()
        assertThat(name.number("min_zoom")).isEqualTo(17.0)
        assertThat(name.string("ink")).isEqualTo("#993399")
        assertThat(name.string("dark_ink")).isEqualTo("#DDA0DD")
    }

    @Test
    fun aPrivateBusStopFadesTheNameAndKeepsTheSymbolLegible() {
        val tile = compose(base = listOf(point("bus_stop", "name" to "Station", "access" to "private")))
        assertThat(tile.icons.map { it.number("opacity") }).containsExactly(1.0, 1.0)
        assertThat(tile.labels.single().number("opacity")!!.toFloat()).isEqualTo(0.33f)
    }

    @Test
    fun distinctFoodAndLodgingIconsStillNameTheirAndroidCategories() {
        val kinds = listOf("restaurant", "fast_food", "bar", "cafe", "hotel", "hostel", "pharmacy")
        val tile = compose(base = kinds.map { point(it, "min_zoom" to 17, "name" to it) })
        val fullIcons = tile.icons.filter { it.number("max_zoom")!! > 17 }
        assertThat(fullIcons.map { it.string("icon") }).containsExactly(
            "carto-amenity-restaurant",
            "carto-amenity-fast_food",
            "carto-amenity-bar",
            "carto-amenity-cafe",
            "carto-tourism-hotel",
            "carto-tourism-hostel",
            "carto-amenity-pharmacy"
        )
        assertThat(tile.labels.map { it.string("category") })
            .containsExactly("food", "food", "food", "food", "lodging", "lodging", "medical")
    }

    @Test
    fun detailedParkingSupersedesAnUnnamedBasemapPointByElementAcrossExtents() {
        val base = point("parking", id = (2L shl 44) + 123)
        val extra = point("parking", "kind_detail" to "street_side", "access" to "private", id = 1232)
        val tile = compose(base = listOf(base), extras = listOf(extra), extrasExtent = 2048)
        val icon = tile.icons.single()
        assertThat(icon.string("icon")).isEqualTo("carto-amenity-parking_subtle")
        assertThat(icon.number("opacity")!!.toFloat()).isEqualTo(0.33f)
        assertThat(icon.geometry.toList()).containsExactly(9, 2048, 2048).inOrder()
        assertThat(tile.labels).isEmpty()
    }

    @Test
    fun hiddenExtrasSuppressTheirBasemapCopyButUnknownKindsLeaveItAlone() {
        val tile = compose(
            base = listOf(
                point("elevator", id = (1L shl 44) + 71),
                point("bakery", "min_zoom" to 17, id = (1L shl 44) + 72)
            ),
            extras = listOf(
                point("elevator", "access" to "private", id = 711),
                point("unrecognized", id = 721)
            )
        )
        assertThat(tile.icons.map { it.string("icon") }).containsExactly("carto-dot-4x4-AC39AC", "carto-shop-bakery")
    }

    @Test
    fun privateElevatorsDisappearAndBenchesYieldToOtherSymbols() {
        val tile = compose(
            extras = listOf(
                point("elevator", "access" to "no"),
                point("bench"),
                point("picnic_table"),
                point("unknown"),
                point("information", "kind_detail" to "guidepost")
            )
        )
        val icons = tile.icons.associateBy { it.string("icon") }
        assertThat(
            icons.keys
        ).containsExactly("carto-amenity-bench", "carto-tourism-picnic-14x14-666666", "carto-tourism-guidepost")
        assertThat(icons.getValue("carto-amenity-bench").string("turn")).isEqualTo("low")
        assertThat(icons.getValue("carto-tourism-guidepost").string("turn")).isEqualTo("main")
    }

    @Test
    fun trailSignsBoardsAndBinsComeInAtTheZoomsIosShowsThem() {
        // Carto zooms in iOS's VectorTilePointStyle.trailIcons. The camera is one zoom behind.
        val signs = listOf(
            Triple("guidepost", "carto-tourism-guidepost", 17),
            Triple("map", "carto-tourism-map", 17),
            Triple("tactile_map", "carto-tourism-map", 17),
            Triple("board", "carto-tourism-board", 18)
        ).map { (detail, icon, zoom) ->
            Triple(point("information", "kind_detail" to detail, "name" to "Sign"), icon, zoom)
        }
        val bin = Triple(point("waste_basket", "name" to "Bin", "min_zoom" to 17), "carto-amenity-waste_basket", 18)
        for ((feature, icon, cartoZoom) in signs + bin) {
            val tile = compose(extras = listOf(feature))
            val (early, regular) = tile.icons
            val sign = feature.string("kind_detail") ?: feature.string("kind")
            for (mark in tile.icons) {
                assertWithMessage("$sign icon").that(mark.string("icon")).isEqualTo(icon)
                assertWithMessage("$sign opacity").that(mark.number("opacity")).isEqualTo(1.0)
            }
            assertWithMessage("$sign turn").that(early.string("turn")).isEqualTo("early")
            assertWithMessage("$sign first zoom").that(early.number("min_zoom")).isEqualTo(cartoZoom - 1.0)
            assertWithMessage("$sign handover").that(early.number("max_zoom")).isEqualTo(18.0)
            assertWithMessage("$sign Carto zoom").that(regular.number("min_zoom")).isEqualTo(18.0)
            assertWithMessage("$sign regular turn").that(regular.string("turn")).isNotEqualTo("early")
            // The name waits for Carto's own zoom. Carto never names a board or a bin.
            val names = if (sign == "board" || sign == "waste_basket") emptyList() else listOf(18.0)
            assertWithMessage("$sign name zooms").that(tile.labels.map { it.number("min_zoom") }).isEqualTo(names)
        }
    }

    @Test
    fun pointsIosDoesNotBringForwardKeepTheirZooms() {
        val others = listOf(
            point("information", "kind_detail" to "terminal") to 18.0,
            point("information", "kind_detail" to "audioguide") to 18.0,
            point("information", "kind_detail" to "office") to 16.0,
            point("waste_disposal") to 18.0,
            point("gate") to 16.0,
            // Android has shown benches one zoom before iOS since the point rules came in.
            point("bench") to 15.0
        )
        for ((feature, zoom) in others) {
            val icon = compose(extras = listOf(feature)).icons.single()
            val kind = feature.string("kind_detail") ?: feature.string("kind")
            assertWithMessage("$kind zoom").that(icon.number("min_zoom")).isEqualTo(zoom)
            assertWithMessage("$kind turn").that(icon.string("turn")).isNotEqualTo("early")
        }
    }

    @Test
    fun aBinOrSignNotOpenToEveryoneWaitsForCartosZoom() {
        for (access in listOf("private", "customers")) {
            val bin = compose(extras = listOf(point("waste_basket", "access" to access))).icons.single()
            assertWithMessage("$access bin").that(bin.number("min_zoom")).isEqualTo(18.0)
            assertWithMessage("$access bin").that(bin.number("opacity")!!.toFloat()).isEqualTo(0.33f)
            val board = point("information", "kind_detail" to "board", "access" to access)
            val sign = compose(extras = listOf(board)).icons.single()
            assertWithMessage("$access board").that(sign.number("min_zoom")).isEqualTo(18.0)
        }
    }

    @Test
    fun gatesClaimRoomBeforeBenchesAndGuidepostsBeforeBoardsAndBins() {
        // Archive ranks that would settle every pair the other way round.
        val tile = compose(
            base = listOf(point("waste_basket", "min_zoom" to 15), point("bench", "min_zoom" to 17), point("gate")),
            extras = listOf(
                point("information", "kind_detail" to "board", "min_zoom" to 15),
                point("information", "kind_detail" to "guidepost")
            )
        )
        fun turn(key: String) = tile.icons.filter { it.string("turn") == key }
            .sortedBy { it.number("sort") }.map { it.string("icon")?.substringAfterLast('-') }
        assertThat(turn("low")).containsExactly("gate", "bench", "waste_basket").inOrder()
        assertThat(turn("early").first()).isEqualTo("guidepost")
        assertThat(turn("early")).containsExactly("guidepost", "board", "waste_basket")
    }

    @Test
    fun sizedAreasGainNamesAtScaleAndLoseThemWhenTheyOutgrowThePoint() {
        val school = point("school", "name" to "Campus", "area" to 0.0001)
        val tile = compose(extras = listOf(school))
        val label = tile.labels.single()
        assertThat(label.string("category")).isEqualTo("area")
        assertThat(label.number("min_zoom")).isEqualTo(12.0)
        assertThat(label.number("max_zoom")).isEqualTo(16.0)
        assertThat(tile.icons).isEmpty()
    }

    @Test
    fun areaThresholdsUseCartoPixelsAndOnlyTheUpperLimitIncludesEquality() {
        fun campus(area: Double) = compose(extras = listOf(point("school", "name" to "Campus", "area" to area)))
            .labels.single()
        val threshold = Math.scalb(3000.0, -30) // Carto z15, camera z14.
        assertThat(campus(threshold).number("min_zoom")).isEqualTo(15.0)
        assertThat(campus(Math.nextUp(threshold)).number("min_zoom")).isEqualTo(14.0)
        val limit = Math.scalb(768000.0, -34)
        assertThat(campus(limit).number("max_zoom")).isEqualTo(16.0)
        assertThat(campus(Math.nextDown(limit)).number("max_zoom")).isEqualTo(17.0)
    }

    @Test
    fun extrasFromAParentTileOnlyAppearInTheChildThatContainsThem() {
        val parent = TileAddress(14, 100, 100)
        val guide = point("information", "kind_detail" to "office")
        val inside = compose(extras = listOf(guide), parent = parent, target = TileAddress(15, 200, 200))
        val outside = compose(extras = listOf(guide), parent = parent, target = TileAddress(15, 201, 200))
        assertThat(inside.icons.single().geometry.toList()).containsExactly(9, 2048, 2048).inOrder()
        assertThat(outside.icons).isEmpty()
    }

    private val MapboxVectorTile.icons get() = layers[OpenHikesLabelTileComposer.ICON_LAYER]?.features.orEmpty()
    private val MapboxVectorTile.labels get() = layers[OpenHikesLabelTileComposer.OUTPUT_LAYER]?.features.orEmpty()

    private fun point(kind: String, vararg fields: Pair<String, Any>, id: Long? = null): MvtFeature {
        val properties = fields.associate { (key, value) ->
            key to when (value) {
                is Int -> MvtValue.IntNum(value.toLong())
                is Double -> MvtValue.DoubleNum(value)
                else -> MvtValue.Text(value.toString())
            }
        }
        return MvtFeature(
            MvtGeometryType.POINT,
            properties + ("kind" to MvtValue.Text(kind)),
            intArrayOf(9, 1024, 1024),
            id
        )
    }

    private fun compose(
        base: List<MvtFeature> = emptyList(),
        extras: List<MvtFeature> = emptyList(),
        extrasExtent: Int = 4096,
        parent: TileAddress? = null,
        target: TileAddress? = null
    ): MapboxVectorTile {
        fun encode(points: List<MvtFeature>, extent: Int) =
            MapboxVectorTile.encode(MapboxVectorTile(mapOf("pois" to MvtLayer("pois", extent, points))))
        val bytes = OpenHikesLabelTileComposer.compose(
            basemapBytes = encode(base, 4096),
            extrasBytes = encode(extras, extrasExtent),
            language = "en",
            heightText = { "" },
            extrasTile = parent,
            targetTile = target
        )
        return MapboxVectorTile.decode(bytes)
    }
}
