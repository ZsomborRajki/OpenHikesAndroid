package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapStyleCatalogTest {
    @Test
    fun openHikesIsDefaultAndItsStylesDrawDownloadedCountries() {
        assertThat(MapStyleCatalog.default).isEqualTo(MapStyleCatalog.openHikes)
        val openHikesStyles = listOf(
            MapStyleCatalog.openHikes,
            MapStyleCatalog.openHikesDark,
            MapStyleCatalog.openHikesTerrain,
            MapStyleCatalog.openHikesTerrainDark
        )
        for (style in openHikesStyles) {
            assertThat(style.kind).isEqualTo(MapStyleKind.OPENHIKES_VECTOR)
            assertThat(style.supportsOfflineCountries).isTrue()
        }
        assertThat(MapStyleCatalog.openHikes.chrome).isEqualTo(MapChrome.LIGHT)
        assertThat(MapStyleCatalog.openHikes.vectorPalette).isEqualTo(OpenHikesVectorPaletteId.CARTO_LIGHT)
        assertThat(MapStyleCatalog.openHikes.reliefStyle).isNull()

        assertThat(MapStyleCatalog.openHikesDark.chrome).isEqualTo(MapChrome.DARK)
        assertThat(MapStyleCatalog.openHikesDark.vectorPalette).isEqualTo(OpenHikesVectorPaletteId.DARK)
        assertThat(MapStyleCatalog.openHikesDark.reliefStyle).isNull()

        assertThat(MapStyleCatalog.openHikesTerrain.chrome).isEqualTo(MapChrome.LIGHT)
        assertThat(MapStyleCatalog.openHikesTerrain.vectorPalette).isEqualTo(OpenHikesVectorPaletteId.TERRAIN_LIGHT)
        assertThat(MapStyleCatalog.openHikesTerrain.reliefStyle).isEqualTo(MapReliefStyle.LIGHT)

        assertThat(MapStyleCatalog.openHikesTerrainDark.chrome).isEqualTo(MapChrome.DARK)
        assertThat(MapStyleCatalog.openHikesTerrainDark.vectorPalette).isEqualTo(OpenHikesVectorPaletteId.DARK)
        assertThat(MapStyleCatalog.openHikesTerrainDark.reliefStyle).isEqualTo(MapReliefStyle.DARK)

        assertThat(MapChrome.DARK.resolveDarkTheme(systemDarkTheme = false)).isTrue()
        assertThat(MapChrome.LIGHT.resolveDarkTheme(systemDarkTheme = true)).isFalse()
        assertThat(MapChrome.SYSTEM.resolveDarkTheme(systemDarkTheme = true)).isTrue()
        assertThat(MapChrome.SYSTEM.resolveDarkTheme(systemDarkTheme = false)).isFalse()
    }

    @Test
    fun onlyTheOpenHikesMapsHaveALightAndADarkSide() {
        assertThat(MapStyleCatalog.defaultFor(darkMode = false)).isEqualTo(MapStyleCatalog.openHikes)
        assertThat(MapStyleCatalog.defaultFor(darkMode = true)).isEqualTo(MapStyleCatalog.openHikesDark)

        for (darkMode in listOf(false, true)) {
            for (style in MapStyleCatalog.all.filter { it.kind == MapStyleKind.OPENHIKES_VECTOR }) {
                val counterpart = MapStyleCatalog.counterpartFor(style, darkMode)
                assertThat(counterpart.chrome).isEqualTo(if (darkMode) MapChrome.DARK else MapChrome.LIGHT)
                assertThat(counterpart.reliefStyle == null).isEqualTo(style.reliefStyle == null)
            }
            for (style in listOf(MapStyleCatalog.openFreeMap, MapStyleCatalog.openStreetMapRaster)) {
                assertThat(MapStyleCatalog.counterpartFor(style, darkMode)).isEqualTo(style)
            }
        }
    }

    @Test
    fun everyCatalogStyleHasHttpsAttributionsAndValidZoomBounds() {
        assertThat(MapStyleCatalog.all.map { it.id }).containsExactly(
            MapStyleId.OPENHIKES,
            MapStyleId.OPENHIKES_DARK,
            MapStyleId.OPENHIKES_TERRAIN,
            MapStyleId.OPENHIKES_TERRAIN_DARK,
            MapStyleId.OPENFREEMAP,
            MapStyleId.OSM_RASTER
        ).inOrder()

        for (style in MapStyleCatalog.all) {
            assertThat(style.id).isNotEmpty()
            assertThat(style.maximumZoom).isAtLeast(15)
            assertThat(style.attribution.credits).isNotEmpty()
            for (credit in style.attribution.credits) {
                assertThat(credit.url).startsWith("https://")
            }
        }
    }

    @Test
    fun anUnknownIdFallsBackToOpenHikes() {
        assertThat(MapStyleCatalog.style(null)).isEqualTo(MapStyleCatalog.openHikes)
        assertThat(MapStyleCatalog.style("")).isEqualTo(MapStyleCatalog.openHikes)
        assertThat(MapStyleCatalog.style("unknown-style")).isEqualTo(MapStyleCatalog.openHikes)

        assertThat(MapStyleCatalog.style(MapStyleId.OPENFREEMAP)).isEqualTo(MapStyleCatalog.openFreeMap)
        assertThat(MapStyleCatalog.style(MapStyleId.OSM_RASTER)).isEqualTo(MapStyleCatalog.openStreetMapRaster)
        assertThat(MapStyleCatalog.style(MapStyleId.OPENHIKES_DARK)).isEqualTo(MapStyleCatalog.openHikesDark)
        assertThat(MapStyleCatalog.style(MapStyleId.OPENHIKES_TERRAIN_DARK))
            .isEqualTo(MapStyleCatalog.openHikesTerrainDark)
    }

    @Test
    fun aStoredChoiceOfAStyleNoLongerOfferedDrawsTheDefaultMap() {
        // The ids of the Stadia Maps and Thunderforest styles, which Android no longer offers: a
        // device that chose one before keeps the id in its settings or on a hike.
        val removed = listOf("stadia_outdoors", "stadia_stamen_terrain", "thunderforest_outdoors")

        for (id in removed) {
            assertThat(MapStyleCatalog.style(id)).isEqualTo(MapStyleCatalog.default)
            assertThat(MapAttribution.forStyle(id, showsHikingRoutes = false))
                .isEqualTo(MapStyleCatalog.default.attribution)
        }
    }
}
