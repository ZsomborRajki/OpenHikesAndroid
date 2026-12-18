package app.openhikes.core.map

import androidx.compose.ui.graphics.Color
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

    @Test
    fun stadiaSatelliteDrawsItsImageryTilesOnADarkBackdrop() {
        val plan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.STADIA_SATELLITE, showsHikingRoutes = true),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.ENTITLED,
            mapProviderKeys = MapProviderKeys(stadiaApiKey = "demo-key")
        )
        assertThat(plan.usesOpenHikesVector).isFalse()
        assertThat(plan.baseRasterTileUrl)
            .isEqualTo("https://tiles.stadiamaps.com/tiles/alidade_satellite/{z}/{x}/{y}.jpg?api_key=demo-key")
        assertThat(plan.baseRasterMaxZoom).isEqualTo(20)
        assertThat(plan.remoteStyleId).isEqualTo(MapStyleId.STADIA_SATELLITE)
        assertThat(plan.showsHikingRoutes).isTrue()
        // Imagery is dark whatever the phone's theme: lines take the white outline of a dark map.
        assertThat(plan.backdrop.chrome).isEqualTo(MapChrome.DARK)
        assertThat(plan.backdrop.ground).isEqualTo(SatelliteImageryGround)
        for (phoneIsDark in listOf(false, true)) {
            val outline = MapLineOutline.over(plan.backdrop.chrome.resolveDarkTheme(systemDarkTheme = phoneIsDark))
            assertThat(outline.color).isEqualTo(Color.White)
        }

        val offline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.STADIA_SATELLITE, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.ENTITLED,
            mapProviderKeys = MapProviderKeys(stadiaApiKey = "demo-key")
        )
        assertThat(offline.baseRasterTileUrl).isNull()
        assertThat(offline.remoteStyleId).isNull()
    }

    @Test
    fun aLockedSatelliteStyleDrawsTheLightMapAndOutlinesForIt() {
        // Pro without the key, and the key without Pro.
        val locks = listOf(
            MapProviderKeys.Empty to ProEntitlement.ENTITLED,
            MapProviderKeys(stadiaApiKey = "stadia-secret") to ProEntitlement.NOT_ENTITLED
        )
        for ((keys, entitlement) in locks) {
            val plan = resolveMapStylePlan(
                overlayState = MapOverlayState(mapStyleId = MapStyleId.STADIA_SATELLITE, showsHikingRoutes = true),
                allowRemoteRequests = true,
                loadedRemoteStyleIds = emptySet(),
                entitlement = entitlement,
                mapProviderKeys = keys
            )
            assertThat(plan.baseRasterTileUrl).isNull()
            assertThat(plan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.CARTO_LIGHT)
            assertThat(plan.backdrop).isEqualTo(mapBackdropFor(MapStyleCatalog.default))
        }
    }

    private val keyedProStyleIds = listOf(
        MapStyleId.STADIA_OUTDOORS,
        MapStyleId.STAMEN_TERRAIN,
        MapStyleId.THUNDERFOREST_OUTDOORS,
        MapStyleId.STADIA_SATELLITE
    )

    private fun MapStylePlan.urls(): List<String> = listOfNotNull(
        baseRasterTileUrl,
        (baseStyle as? BaseStyle.Uri)?.uri
    )
}
