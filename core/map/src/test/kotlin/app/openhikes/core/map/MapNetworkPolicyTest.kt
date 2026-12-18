package app.openhikes.core.map

import android.net.ConnectivityManager
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.ProEntitlement
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.maplibre.compose.style.BaseStyle

class MapNetworkPolicyTest {
    @Test
    fun interactiveRequestsBlockedWhenSimulatesOfflineOrNoActiveNetwork() {
        assertThat(
            shouldAllowInteractiveMapRequests(
                hasActiveNetwork = true,
                isMetered = false,
                restrictBackgroundStatus = ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED,
                simulatesOffline = true
            )
        ).isFalse()

        assertThat(
            shouldAllowInteractiveMapRequests(
                hasActiveNetwork = false,
                isMetered = false,
                restrictBackgroundStatus = ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED,
                simulatesOffline = false
            )
        ).isFalse()
    }

    @Test
    fun interactiveRequestsBlockedUnderDataSaverOnMeteredConnection() {
        assertThat(
            shouldAllowInteractiveMapRequests(
                hasActiveNetwork = true,
                isMetered = true,
                restrictBackgroundStatus = ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
                simulatesOffline = false
            )
        ).isFalse()
    }

    @Test
    fun interactiveRequestsAllowedWhenUnmeteredOrWhitelistedOrDataSaverOff() {
        assertThat(
            shouldAllowInteractiveMapRequests(
                hasActiveNetwork = true,
                isMetered = false,
                restrictBackgroundStatus = ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
                simulatesOffline = false
            )
        ).isTrue()

        assertThat(
            shouldAllowInteractiveMapRequests(
                hasActiveNetwork = true,
                isMetered = true,
                restrictBackgroundStatus = ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED,
                simulatesOffline = false
            )
        ).isTrue()

        assertThat(
            shouldAllowInteractiveMapRequests(
                hasActiveNetwork = true,
                isMetered = true,
                restrictBackgroundStatus = ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED,
                simulatesOffline = false
            )
        ).isTrue()
    }

    @Test
    fun stylePlanUsesOpenHikesVectorOfflineAndOpenFreeMapWhenSelectedOnline() {
        val openHikesOffline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.NOT_ENTITLED
        )
        assertThat(openHikesOffline.usesOpenHikesVector).isTrue()
        assertThat(openHikesOffline.baseStyle).isEqualTo(OpenHikesGlyphs.baseStyle)
        assertThat(openHikesOffline.showsHikingRoutes).isTrue()

        val openHikesOnline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES, showsHikingRoutes = true),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.NOT_ENTITLED
        )
        assertThat(openHikesOnline.usesOpenHikesVector).isTrue()
        assertThat(openHikesOnline.showsHikingRoutes).isTrue()

        val openFreeMapOffline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENFREEMAP, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.NOT_ENTITLED
        )
        assertThat(openFreeMapOffline.usesOpenHikesVector).isFalse()
        assertThat(openFreeMapOffline.baseStyle).isEqualTo(BaseStyle.Empty)
        assertThat(openFreeMapOffline.showsHikingRoutes).isTrue()

        val openFreeMapOnline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENFREEMAP, showsHikingRoutes = false),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = setOf(MapStyleId.OPENFREEMAP),
            entitlement = ProEntitlement.NOT_ENTITLED
        )
        assertThat(openFreeMapOnline.usesOpenHikesVector).isFalse()
        assertThat(openFreeMapOnline.baseStyle).isEqualTo(BaseStyle.Uri(OPENFREEMAP_LIBERTY_STYLE_URL))
        assertThat(openFreeMapOnline.showsHikingRoutes).isFalse()
    }
}
