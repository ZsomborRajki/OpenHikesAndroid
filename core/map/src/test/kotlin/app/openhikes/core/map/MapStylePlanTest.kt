package app.openhikes.core.map

import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.maplibre.compose.style.BaseStyle

class MapStylePlanTest {
    @Test
    fun openHikesUsesCustomVectorLayersAndDrawsHikingRoutesOfflineAndOnline() {
        val offlinePlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet()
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
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(onlinePlan.usesOpenHikesVector).isTrue()
        assertThat(onlinePlan.showsHikingRoutes).isTrue()
    }

    @Test
    fun openHikesDarkTerrainAndTerrainDarkResolvePalettesAndReliefStyles() {
        val darkPlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES_DARK, showsHikingRoutes = false),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(darkPlan.usesOpenHikesVector).isTrue()
        assertThat(darkPlan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.DARK)
        assertThat(darkPlan.reliefStyle).isNull()
        assertThat(darkPlan.showsHikingRoutes).isFalse()

        val terrainPlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES_TERRAIN, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(terrainPlan.usesOpenHikesVector).isTrue()
        assertThat(terrainPlan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.TERRAIN_LIGHT)
        assertThat(terrainPlan.reliefStyle).isEqualTo(MapReliefStyle.LIGHT)

        val terrainDarkPlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES_TERRAIN_DARK, showsHikingRoutes = false),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet()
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
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(online.usesOpenHikesVector).isFalse()
        assertThat(online.baseStyle).isEqualTo(BaseStyle.Uri(OPENFREEMAP_LIBERTY_STYLE_URL))
        assertThat(online.baseRasterTileUrl).isNull()
        assertThat(online.showsHikingRoutes).isFalse()

        val offline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENFREEMAP, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(offline.baseStyle).isEqualTo(BaseStyle.Empty)
        assertThat(offline.showsHikingRoutes).isTrue()
    }

    @Test
    fun osmRasterAndKeyGatedRasterStylesResolveRasterUrlOnlyWhenAllowedAndKeyed() {
        val osmOnline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OSM_RASTER, showsHikingRoutes = true),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet()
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
            mapProviderKeys = MapProviderKeys.Empty
        )
        assertThat(stadiaWithoutKey.usesOpenHikesVector).isTrue()
        assertThat(stadiaWithoutKey.baseRasterTileUrl).isNull()

        val stadiaWithKey = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.STADIA_OUTDOORS, showsHikingRoutes = false),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet(),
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
            mapProviderKeys = keys
        )
        val kept = resolveMapStylePlan(
            overlayState = overlay,
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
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
            keptStyleIds = setOf(MapStyleId.OSM_RASTER)
        )

        assertThat(osmOffline.baseRasterTileUrl).isNull()
    }
}
