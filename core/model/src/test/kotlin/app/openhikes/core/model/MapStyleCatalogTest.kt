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
            MapStyleId.THUNDERFOREST_OUTDOORS,
            MapStyleId.STADIA_SATELLITE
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
            MapStyleCatalog.thunderforestOutdoors,
            MapStyleCatalog.stadiaSatellite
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
            MapStyleCatalog.stamenTerrain,
            MapStyleCatalog.stadiaSatellite
        ).inOrder()
        val allKeys = MapProviderKeys(stadiaApiKey = "stadia", thunderforestApiKey = "tf")
        // Everything the gate locks and the build can draw is listed, and nothing else.
        assertThat(MapStyleCatalog.proStyles(allKeys)).containsExactlyElementsIn(
            MapStyleCatalog.all.filter { !ProEntitlement.NOT_ENTITLED.allows(it) }
        )
    }

    @Test
    fun stadiaSatelliteIsAProImageryStyleOnTheStadiaKey() {
        val satellite = MapStyleCatalog.stadiaSatellite
        val keys = MapProviderKeys(stadiaApiKey = " stadia-secret ")

        assertThat(satellite.id).isEqualTo(MapStyleId.STADIA_SATELLITE)
        assertThat(satellite.kind).isEqualTo(MapStyleKind.RASTER_TILES)
        assertThat(satellite.apiKeySlot).isEqualTo(MapApiKeySlot.STADIA)
        assertThat(satellite.requiresPro).isTrue()
        assertThat(satellite.drawsImagery).isTrue()
        // Stadia serves the style's raster tiles up to zoom 20, as JPEG.
        assertThat(satellite.maximumZoom).isEqualTo(20)
        assertThat(satellite.resolvedUrl(keys))
            .isEqualTo("https://tiles.stadiamaps.com/tiles/alidade_satellite/{z}/{x}/{y}.jpg?api_key=stadia-secret")
        // Imagery is dark at every hour, whatever the phone's theme.
        assertThat(satellite.chrome).isEqualTo(MapChrome.DARK)
        assertThat(satellite.vectorPalette).isNull()
        assertThat(satellite.reliefStyle).isNull()
        assertThat(satellite.attribution).isEqualTo(MapAttribution.forStadiaSatellite(showsHikingRoutes = false))
    }

    @Test
    fun stadiaSatelliteDrawsOnlyWithItsKeyAndPro() {
        val id = MapStyleId.STADIA_SATELLITE
        val keys = MapProviderKeys(stadiaApiKey = "stadia")

        // A build without the key neither draws nor shows nor sells it.
        assertThat(MapStyleCatalog.stadiaSatellite.resolvedUrl(MapProviderKeys.Empty)).isNull()
        assertThat(MapStyleCatalog.renderable(id, MapProviderKeys.Empty, ProEntitlement.ENTITLED))
            .isEqualTo(MapStyleCatalog.openHikes)
        assertThat(MapStyleCatalog.usableStyles(MapProviderKeys.Empty)).doesNotContain(MapStyleCatalog.stadiaSatellite)
        assertThat(MapStyleCatalog.proStyles(MapProviderKeys.Empty)).doesNotContain(MapStyleCatalog.stadiaSatellite)
        // The Thunderforest key alone is not its key.
        assertThat(MapStyleCatalog.stadiaSatellite.isUsable(MapProviderKeys(thunderforestApiKey = "tf"))).isFalse()

        assertThat(MapStyleCatalog.renderable(id, keys, ProEntitlement.NOT_ENTITLED))
            .isEqualTo(MapStyleCatalog.openHikes)
        assertThat(MapStyleCatalog.renderable(id, keys, ProEntitlement.ENTITLED))
            .isEqualTo(MapStyleCatalog.stadiaSatellite)
        assertThat(MapStyleCatalog.renderable(id, keys, ProEntitlement.UNKNOWN))
            .isEqualTo(MapStyleCatalog.stadiaSatellite)
    }

    @Test
    fun imageryIsNeverBulkDownloadedNorKeptForOfflineUse() {
        // Stadia's Satellite Imagery Addendum forbids bulk downloading imagery, with none of the
        // offline allowance its terms give a mobile app for its maps: unlike Stadia's other styles,
        // the satellite style is never downloaded ahead or kept on the device.
        val imagery = MapStyleCatalog.all.filter { it.drawsImagery }
        assertThat(imagery).containsExactly(MapStyleCatalog.stadiaSatellite)
        for (style in imagery) {
            assertThat(style.supportsBulkDownload).isFalse()
            assertThat(style.supportsOfflineCountries).isFalse()
            assertThat(style.chrome).isEqualTo(MapChrome.DARK)
        }
    }
}
