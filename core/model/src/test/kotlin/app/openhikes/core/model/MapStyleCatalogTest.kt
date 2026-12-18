package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapStyleCatalogTest {
    @Test
    fun openHikesIsDefaultAndOsmProvidersForbidBulkDownload() {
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
            assertThat(style.supportsBulkDownload).isFalse()
            assertThat(style.requiresApiKey).isFalse()
            assertThat(style.isUsable(MapProviderKeys.Empty)).isTrue()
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

        assertThat(MapStyleCatalog.openStreetMapRaster.supportsBulkDownload).isFalse()
        assertThat(MapStyleCatalog.thunderforestOutdoors.supportsBulkDownload).isFalse()
    }

    @Test
    fun everyCatalogStyleHasHttpsAttributionsAndValidZoomBounds() {
        assertThat(MapStyleCatalog.all.map { it.id }).containsExactly(
            MapStyleId.OPENHIKES,
            MapStyleId.OPENHIKES_DARK,
            MapStyleId.OPENHIKES_TERRAIN,
            MapStyleId.OPENHIKES_TERRAIN_DARK,
            MapStyleId.OPENFREEMAP,
            MapStyleId.OSM_RASTER,
            MapStyleId.STADIA_OUTDOORS,
            MapStyleId.STAMEN_TERRAIN,
            MapStyleId.THUNDERFOREST_OUTDOORS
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
    fun renderableFallsBackToOpenHikesWhenUnknownOrMissingApiKey() {
        val entitled = ProEntitlement.ENTITLED
        val empty = MapProviderKeys.Empty
        assertThat(MapStyleCatalog.renderable(null, empty, entitled)).isEqualTo(MapStyleCatalog.openHikes)
        assertThat(MapStyleCatalog.renderable("", empty, entitled)).isEqualTo(MapStyleCatalog.openHikes)
        assertThat(MapStyleCatalog.renderable("unknown-style", empty, entitled)).isEqualTo(MapStyleCatalog.openHikes)

        assertThat(MapStyleCatalog.renderable(MapStyleId.OPENFREEMAP, empty, entitled))
            .isEqualTo(MapStyleCatalog.openFreeMap)
        assertThat(MapStyleCatalog.renderable(MapStyleId.OSM_RASTER, empty, entitled))
            .isEqualTo(MapStyleCatalog.openStreetMapRaster)
        assertThat(MapStyleCatalog.renderable(MapStyleId.STADIA_OUTDOORS, empty, entitled))
            .isEqualTo(MapStyleCatalog.openHikes)
        assertThat(MapStyleCatalog.renderable(MapStyleId.STAMEN_TERRAIN, empty, entitled))
            .isEqualTo(MapStyleCatalog.openHikes)
        assertThat(MapStyleCatalog.renderable(MapStyleId.THUNDERFOREST_OUTDOORS, empty, entitled))
            .isEqualTo(MapStyleCatalog.openHikes)
    }

    @Test
    fun providerKeysUnlockMatchingStylesAndResolveUrlTemplates() {
        val keys = MapProviderKeys(stadiaApiKey = " stadia-secret ", thunderforestApiKey = "tf-secret")
        val entitled = ProEntitlement.ENTITLED

        assertThat(MapStyleCatalog.renderable(MapStyleId.STADIA_OUTDOORS, keys, entitled))
            .isEqualTo(MapStyleCatalog.stadiaOutdoors)
        assertThat(MapStyleCatalog.renderable(MapStyleId.STAMEN_TERRAIN, keys, entitled))
            .isEqualTo(MapStyleCatalog.stamenTerrain)
        assertThat(MapStyleCatalog.renderable(MapStyleId.THUNDERFOREST_OUTDOORS, keys, entitled))
            .isEqualTo(MapStyleCatalog.thunderforestOutdoors)

        assertThat(MapStyleCatalog.stadiaOutdoors.resolvedUrl(keys))
            .isEqualTo("https://tiles.stadiamaps.com/tiles/outdoors/{z}/{x}/{y}.png?api_key=stadia-secret")
        assertThat(MapStyleCatalog.thunderforestOutdoors.resolvedUrl(keys))
            .isEqualTo("https://tile.thunderforest.com/outdoors/{z}/{x}/{y}.png?apikey=tf-secret")
        assertThat(MapStyleCatalog.stadiaOutdoors.resolvedUrl(MapProviderKeys.Empty)).isNull()
        assertThat(keys.hasMissingKeys()).isFalse()
        assertThat(MapProviderKeys.Empty.hasMissingKeys()).isTrue()
    }

    @Test
    fun proIsTheDarkMapsAndThePaidProvidersAndEverythingElseIsFree() {
        assertThat(MapStyleCatalog.all.filter { it.requiresPro }).containsExactly(
            MapStyleCatalog.openHikesDark,
            MapStyleCatalog.openHikesTerrainDark,
            MapStyleCatalog.stadiaOutdoors,
            MapStyleCatalog.stamenTerrain,
            MapStyleCatalog.thunderforestOutdoors
        ).inOrder()
        assertThat(MapStyleCatalog.default.requiresPro).isFalse()
    }

    @Test
    fun aLockedProStyleDrawsTheFreeMapWithoutLosingTheChoice() {
        val keys = MapProviderKeys(stadiaApiKey = "stadia", thunderforestApiKey = "tf")
        for (style in MapStyleCatalog.all.filter { it.requiresPro }) {
            assertThat(MapStyleCatalog.renderable(style.id, keys, ProEntitlement.NOT_ENTITLED))
                .isEqualTo(MapStyleCatalog.default)
            assertThat(MapStyleCatalog.renderable(style.id, keys, ProEntitlement.ENTITLED)).isEqualTo(style)
            // Before Play answers on a device never told "no", a subscriber's chosen map keeps drawing.
            assertThat(MapStyleCatalog.renderable(style.id, keys, ProEntitlement.UNKNOWN)).isEqualTo(style)
        }
        for (style in MapStyleCatalog.all.filterNot { it.requiresPro }) {
            assertThat(MapStyleCatalog.renderable(style.id, keys, ProEntitlement.NOT_ENTITLED)).isEqualTo(style)
        }
    }

    @Test
    fun theProListIsWhatThisBuildCanDraw() {
        assertThat(MapStyleCatalog.proStyles(MapProviderKeys.Empty)).containsExactly(
            MapStyleCatalog.openHikesDark,
            MapStyleCatalog.openHikesTerrainDark
        ).inOrder()
        assertThat(MapStyleCatalog.proStyles(MapProviderKeys(stadiaApiKey = "stadia"))).containsExactly(
            MapStyleCatalog.openHikesDark,
            MapStyleCatalog.openHikesTerrainDark,
            MapStyleCatalog.stadiaOutdoors,
            MapStyleCatalog.stamenTerrain
        ).inOrder()
        val allKeys = MapProviderKeys(stadiaApiKey = "stadia", thunderforestApiKey = "tf")
        // Everything the gate locks and the build can draw is listed, and nothing else.
        assertThat(MapStyleCatalog.proStyles(allKeys)).containsExactlyElementsIn(
            MapStyleCatalog.all.filter { !ProEntitlement.NOT_ENTITLED.allows(it) }
        )
    }
}
