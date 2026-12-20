package app.openhikes.core.map

import app.openhikes.core.model.MapStyleId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.maplibre.compose.style.BaseStyle

class MapNetworkPolicyTest {
    @Test
    fun stylePlanUsesOpenHikesVectorOfflineAndOpenFreeMapWhenSelectedOnline() {
        val openHikesOffline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(openHikesOffline.usesOpenHikesVector).isTrue()
        assertThat(openHikesOffline.baseStyle).isEqualTo(OpenHikesGlyphs.baseStyle)
        assertThat(openHikesOffline.showsHikingRoutes).isTrue()

        val openHikesOnline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES, showsHikingRoutes = true),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(openHikesOnline.usesOpenHikesVector).isTrue()
        assertThat(openHikesOnline.showsHikingRoutes).isTrue()

        val openFreeMapOffline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENFREEMAP, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(openFreeMapOffline.usesOpenHikesVector).isFalse()
        assertThat(openFreeMapOffline.baseStyle).isEqualTo(BaseStyle.Empty)
        assertThat(openFreeMapOffline.showsHikingRoutes).isTrue()

        val openFreeMapOnline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENFREEMAP, showsHikingRoutes = false),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = setOf(MapStyleId.OPENFREEMAP)
        )
        assertThat(openFreeMapOnline.usesOpenHikesVector).isFalse()
        assertThat(openFreeMapOnline.baseStyle).isEqualTo(BaseStyle.Uri(OPENFREEMAP_LIBERTY_STYLE_URL))
        assertThat(openFreeMapOnline.showsHikingRoutes).isFalse()
    }
}
