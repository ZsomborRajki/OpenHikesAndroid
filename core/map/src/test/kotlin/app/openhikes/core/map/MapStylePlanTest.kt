package app.openhikes.core.map

import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.ProEntitlement
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.maplibre.compose.style.BaseStyle

class MapStylePlanTest {
    @Test
    fun openHikesUsesCustomVectorLayersAndDrawsHikingRoutesOfflineAndOnline() {
        val offlinePlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.NOT_ENTITLED
        )
        assertThat(offlinePlan.usesOpenHikesVector).isTrue()
        assertThat(offlinePlan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.CARTO_LIGHT)
        assertThat(offlinePlan.reliefStyle).isNull()
        // The OpenHikes map's names are written from glyphs drawn on the phone, never a font server.
        assertThat(offlinePlan.baseStyle).isEqualTo(OpenHikesGlyphs.baseStyle)
        assertThat((offlinePlan.baseStyle as BaseStyle.Json).json)
            .contains("\"glyphs\":\"openhikes-glyphs://v1/{fontstack}/{range}.pbf\"")
        assertThat(offlinePlan.baseRasterTileUrl).isNull()
        assertThat(offlinePlan.showsHikingRoutes).isTrue()

        val onlinePlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES, showsHikingRoutes = true),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.NOT_ENTITLED
        )
        assertThat(onlinePlan.usesOpenHikesVector).isTrue()
        assertThat(onlinePlan.showsHikingRoutes).isTrue()
    }

    @Test
    fun openHikesDarkTerrainAndTerrainDarkResolvePalettesAndReliefStyles() {
        val darkPlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES_DARK, showsHikingRoutes = false),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.ENTITLED
        )
        assertThat(darkPlan.usesOpenHikesVector).isTrue()
        assertThat(darkPlan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.DARK)
        assertThat(darkPlan.reliefStyle).isNull()
        assertThat(darkPlan.showsHikingRoutes).isFalse()

        val terrainPlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES_TERRAIN, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.NOT_ENTITLED
        )
        assertThat(terrainPlan.usesOpenHikesVector).isTrue()
        assertThat(terrainPlan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.TERRAIN_LIGHT)
        assertThat(terrainPlan.reliefStyle).isEqualTo(MapReliefStyle.LIGHT)

        val terrainDarkPlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES_TERRAIN_DARK, showsHikingRoutes = false),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.ENTITLED
        )
        assertThat(terrainDarkPlan.usesOpenHikesVector).isTrue()
        assertThat(terrainDarkPlan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.DARK)
        assertThat(terrainDarkPlan.reliefStyle).isEqualTo(MapReliefStyle.DARK)
    }

    @Test
    fun openFreeMapUsesRemoteStyleWhenOnlineAndEmptyWhenOffline() {
        val online = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENFREEMAP, showsHikingRoutes = false),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.NOT_ENTITLED
        )
        assertThat(online.usesOpenHikesVector).isFalse()
        assertThat(online.baseStyle).isEqualTo(BaseStyle.Uri(OPENFREEMAP_LIBERTY_STYLE_URL))
        assertThat(online.baseRasterTileUrl).isNull()
        assertThat(online.showsHikingRoutes).isFalse()

        val offline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENFREEMAP, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.NOT_ENTITLED
        )
        assertThat(offline.baseStyle).isEqualTo(BaseStyle.Empty)
        assertThat(offline.showsHikingRoutes).isTrue()
    }

    @Test
    fun osmRasterAndKeyGatedRasterStylesResolveRasterUrlOnlyWhenAllowedAndKeyed() {
        val osmOnline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OSM_RASTER, showsHikingRoutes = true),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.NOT_ENTITLED
        )
        assertThat(osmOnline.usesOpenHikesVector).isFalse()
        assertThat(osmOnline.baseStyle).isEqualTo(OpenHikesGlyphs.baseStyle)
        assertThat(osmOnline.baseRasterTileUrl).isEqualTo(MapStyleCatalog.OSM_RASTER_URL_TEMPLATE)
        assertThat(osmOnline.baseRasterMaxZoom).isEqualTo(19)
        assertThat(osmOnline.showsHikingRoutes).isTrue()

        val stadiaWithoutKey = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.STADIA_OUTDOORS, showsHikingRoutes = false),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.ENTITLED,
            mapProviderKeys = MapProviderKeys.Empty
        )
        assertThat(stadiaWithoutKey.usesOpenHikesVector).isTrue()
        assertThat(stadiaWithoutKey.baseRasterTileUrl).isNull()

        val stadiaWithKey = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.STADIA_OUTDOORS, showsHikingRoutes = false),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.ENTITLED,
            mapProviderKeys = MapProviderKeys(stadiaApiKey = "demo-key")
        )
        assertThat(stadiaWithKey.usesOpenHikesVector).isFalse()
        assertThat(stadiaWithKey.baseRasterTileUrl)
            .isEqualTo("https://tiles.stadiamaps.com/tiles/outdoors/{z}/{x}/{y}.png?api_key=demo-key")
        assertThat(stadiaWithKey.baseRasterMaxZoom).isEqualTo(20)
    }

    @Test
    fun aRasterStyleWithKeptTilesKeepsItsTilesOnAColdLaunchWithNoSignal() {
        val keys = MapProviderKeys(thunderforestApiKey = "demo-key")
        val overlay = MapOverlayState(mapStyleId = MapStyleId.THUNDERFOREST_OUTDOORS)

        val nothingKept = resolveMapStylePlan(
            overlayState = overlay,
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.ENTITLED,
            mapProviderKeys = keys
        )
        val kept = resolveMapStylePlan(
            overlayState = overlay,
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.ENTITLED,
            mapProviderKeys = keys,
            keptStyleIds = setOf(MapStyleId.THUNDERFOREST_OUTDOORS)
        )

        assertThat(nothingKept.baseRasterTileUrl).isNull()
        assertThat(kept.baseRasterTileUrl)
            .isEqualTo("https://tile.thunderforest.com/outdoors/{z}/{x}/{y}.png?apikey=demo-key")
        assertThat(kept.baseRasterMaxZoom).isEqualTo(22)
    }

    @Test
    fun keptTilesNeverOpenAMapWhoseTermsForbidKeeping() {
        val osmOffline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OSM_RASTER),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.ENTITLED,
            keptStyleIds = setOf(MapStyleId.OSM_RASTER)
        )

        assertThat(osmOffline.baseRasterTileUrl).isNull()
    }

    @Test
    fun tilesKeptForAProStyleNeverDrawWhileProIsLapsedAndDrawAgainWithIt() {
        val keys = MapProviderKeys(thunderforestApiKey = "demo-key")
        val overlay = MapOverlayState(mapStyleId = MapStyleId.THUNDERFOREST_OUTDOORS)
        fun offlinePlan(entitlement: ProEntitlement) = resolveMapStylePlan(
            overlayState = overlay,
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = entitlement,
            mapProviderKeys = keys,
            keptStyleIds = setOf(MapStyleId.THUNDERFOREST_OUTDOORS)
        )

        val lapsed = offlinePlan(ProEntitlement.NOT_ENTITLED)
        val renewed = offlinePlan(ProEntitlement.ENTITLED)

        assertThat(lapsed.baseRasterTileUrl).isNull()
        assertThat(lapsed.usesOpenHikesVector).isTrue()
        assertThat(renewed.baseRasterTileUrl)
            .isEqualTo("https://tile.thunderforest.com/outdoors/{z}/{x}/{y}.png?apikey=demo-key")
    }

    @Test
    fun aKeyedProStyleWithKeysButNoProAsksForNoKeyedTile() {
        val keys = MapProviderKeys(stadiaApiKey = "stadia-secret", thunderforestApiKey = "thunder-secret")
        for (styleId in keyedProStyleIds) {
            val plan = resolveMapStylePlan(
                overlayState = MapOverlayState(mapStyleId = styleId, showsHikingRoutes = true),
                allowRemoteRequests = true,
                loadedRemoteStyleIds = setOf(styleId),
                entitlement = ProEntitlement.NOT_ENTITLED,
                mapProviderKeys = keys
            )
            assertThat(plan.urls().none { "secret" in it }).isTrue()
            assertThat(plan.remoteStyleId).isNull()
            assertThat(plan.usesOpenHikesVector).isTrue()
        }
    }

    @Test
    fun proWithoutKeysAndNeitherAskForNoKeyedTile() {
        for (entitlement in listOf(ProEntitlement.ENTITLED, ProEntitlement.NOT_ENTITLED)) {
            for (styleId in keyedProStyleIds) {
                val plan = resolveMapStylePlan(
                    overlayState = MapOverlayState(mapStyleId = styleId, showsHikingRoutes = true),
                    allowRemoteRequests = true,
                    loadedRemoteStyleIds = emptySet(),
                    entitlement = entitlement,
                    mapProviderKeys = MapProviderKeys.Empty
                )
                assertThat(plan.baseRasterTileUrl).isNull()
                assertThat(plan.remoteStyleId).isNull()
                assertThat(plan.usesOpenHikesVector).isTrue()
            }
        }
    }

    @Test
    fun aSubscriberWithKeysGetsTheKeyedTiles() {
        val keys = MapProviderKeys(stadiaApiKey = "stadia-secret", thunderforestApiKey = "thunder-secret")
        for (styleId in keyedProStyleIds) {
            val plan = resolveMapStylePlan(
                overlayState = MapOverlayState(mapStyleId = styleId, showsHikingRoutes = false),
                allowRemoteRequests = true,
                loadedRemoteStyleIds = emptySet(),
                entitlement = ProEntitlement.ENTITLED,
                mapProviderKeys = keys
            )
            assertThat(plan.baseRasterTileUrl).contains("secret")
        }
    }

    @Test
    fun aLockedDarkStyleDrawsTheLightMapAndOutlinesForIt() {
        // Over the light map drawn in a dark map's place, hike lines take the light map's outline.
        for (styleId in listOf(MapStyleId.OPENHIKES_DARK, MapStyleId.OPENHIKES_TERRAIN_DARK)) {
            val plan = resolveMapStylePlan(
                overlayState = MapOverlayState(mapStyleId = styleId, showsHikingRoutes = true),
                allowRemoteRequests = true,
                loadedRemoteStyleIds = emptySet(),
                entitlement = ProEntitlement.NOT_ENTITLED
            )
            assertThat(plan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.CARTO_LIGHT)
            assertThat(plan.backdrop.chrome).isEqualTo(MapChrome.LIGHT)
            assertThat(plan.backdrop).isEqualTo(mapBackdropFor(MapStyleCatalog.default))
        }
    }

    private val keyedProStyleIds = listOf(
        MapStyleId.STADIA_OUTDOORS,
        MapStyleId.STAMEN_TERRAIN,
        MapStyleId.THUNDERFOREST_OUTDOORS
    )

    private fun MapStylePlan.urls(): List<String> = listOfNotNull(
        baseRasterTileUrl,
        (baseStyle as? BaseStyle.Uri)?.uri
    )
}
