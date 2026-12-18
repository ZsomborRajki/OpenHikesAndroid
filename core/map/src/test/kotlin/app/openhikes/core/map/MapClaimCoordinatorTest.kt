package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapClaimCoordinatorTest {
    @Test
    fun deepestBackStackEntryAlwaysWinsRegardlessOfRegistrationOrder() {
        val coordinator = MapClaimCoordinator()

        coordinator.registerClaim(MapClaim(routeKey = "home", depth = 0))
        coordinator.registerClaim(MapClaim(routeKey = "detail", depth = 2))
        coordinator.registerClaim(MapClaim(routeKey = "list", depth = 1))

        assertThat(coordinator.activeClaim.value?.routeKey).isEqualTo("detail")

        // Releasing a shallower claim never clears or steals ownership from the deeper entry.
        coordinator.releaseClaim("list")
        assertThat(coordinator.activeClaim.value?.routeKey).isEqualTo("detail")
    }

    @Test
    fun syncBackStackUpdatesDepthsAndDropsRemovedRoutesAtomically() {
        val coordinator = MapClaimCoordinator()

        coordinator.registerClaim(MapClaim(routeKey = "home", depth = 0))
        coordinator.registerClaim(MapClaim(routeKey = "hike-1", depth = 1))
        coordinator.registerClaim(MapClaim(routeKey = "hike-1-photo", depth = 2))
        assertThat(coordinator.activeClaim.value?.routeKey).isEqualTo("hike-1-photo")

        coordinator.syncBackStack(listOf("home"))
        assertThat(coordinator.activeClaim.value?.routeKey).isEqualTo("home")
        assertThat(coordinator.activeClaim.value?.depth).isEqualTo(0)

        coordinator.registerClaim(MapClaim(routeKey = "settings", depth = 0))
        coordinator.syncBackStack(listOf("home", "settings"))
        assertThat(coordinator.activeClaim.value?.routeKey).isEqualTo("settings")
        assertThat(coordinator.activeClaim.value?.depth).isEqualTo(1)
    }

    @Test
    fun requestCameraCommandFiltersByOwnerAllowsRootKeyAndAdvancesMonotonicIds() {
        val coordinator = MapClaimCoordinator()
        val id1 = coordinator.nextCommandId()
        val id2 = coordinator.nextCommandId()
        assertThat(id2).isGreaterThan(id1)

        coordinator.registerClaim(MapClaim(routeKey = "detail", depth = 1, selectedHikeId = HikeId("h1")))

        val ignored = MapCameraCommand.MoveTo(id = id1, center = GeoCoordinate(47.0, 12.0))
        coordinator.requestCameraCommand("other", ignored)
        assertThat(coordinator.pendingCameraCommand.value).isNull()

        val ownerCmd = MapCameraCommand.MoveTo(id = id2, center = GeoCoordinate(47.7, 12.8))
        coordinator.requestCameraCommand("detail", ownerCmd)
        assertThat(coordinator.pendingCameraCommand.value).isEqualTo(ownerCmd)

        val rootId = coordinator.nextCommandId()
        val rootCmd = MapCameraCommand.ZoomIn(id = rootId)
        coordinator.requestCameraCommand(MapClaimCoordinator.ROOT_CAMERA_KEY, rootCmd)
        assertThat(coordinator.pendingCameraCommand.value).isEqualTo(rootCmd)

        coordinator.consumeCameraCommand(rootId)
        assertThat(coordinator.pendingCameraCommand.value).isNull()
    }

    @Test
    fun claimBeneathIsTheNearestShallowerClaimAndNullWithoutOne() {
        val coordinator = MapClaimCoordinator()
        coordinator.registerClaim(MapClaim(routeKey = "home", depth = 0))
        coordinator.registerClaim(MapClaim(routeKey = "hike", depth = 1))
        coordinator.registerClaim(MapClaim(routeKey = "photo", depth = 3))

        // A route between them that claims nothing is skipped.
        assertThat(coordinator.claimBeneath("photo")?.routeKey).isEqualTo("hike")
        assertThat(coordinator.claimBeneath("hike")?.routeKey).isEqualTo("home")
        assertThat(coordinator.claimBeneath("home")).isNull()
        assertThat(coordinator.claimBeneath("unclaimed")).isNull()

        coordinator.syncBackStack(listOf("home", "photo"))
        assertThat(coordinator.claimBeneath("photo")?.routeKey).isEqualTo("home")
    }

    @Test
    fun theScreenAPhotoClosesOntoKeepsItsFramingOverTheOneItOpensWith() {
        val coordinator = MapClaimCoordinator()
        // Restored after process death with the photo on top: the hike beneath has no claim yet.
        coordinator.syncBackStack(listOf("home", "hike", "photo"))
        coordinator.registerClaim(MapClaim(routeKey = "photo", depth = 2))
        val photoSpot = MapCameraCommand.MoveTo(id = coordinator.nextCommandId(), center = GeoCoordinate(47.5, 10.7))
        coordinator.requestCameraCommand("photo", photoSpot)
        coordinator.handCameraBeneath("photo")

        // The photo closes, and the hike is created only now.
        coordinator.syncBackStack(listOf("home", "hike"))
        coordinator.registerClaim(MapClaim(routeKey = "hike", depth = 1))
        val wholeHike = MapCameraCommand.MoveTo(id = coordinator.nextCommandId(), center = GeoCoordinate(47.0, 11.0))
        coordinator.requestOpeningCameraCommand("hike", wholeHike)
        assertThat(coordinator.pendingCameraCommand.value).isEqualTo(photoSpot)

        // Only that once: anything the hike asks for afterwards moves the map.
        coordinator.requestOpeningCameraCommand("hike", wholeHike)
        assertThat(coordinator.pendingCameraCommand.value).isEqualTo(wholeHike)
    }

    @Test
    fun aFramingHandedToAScreenThatLeftTheBackStackHoldsNothingBack() {
        val coordinator = MapClaimCoordinator()
        coordinator.syncBackStack(listOf("home", "hike", "photo"))
        coordinator.registerClaim(MapClaim(routeKey = "photo", depth = 2))
        coordinator.handCameraBeneath("photo")

        coordinator.syncBackStack(listOf("home"))
        coordinator.syncBackStack(listOf("home", "hike"))
        coordinator.registerClaim(MapClaim(routeKey = "hike", depth = 1))
        val wholeHike = MapCameraCommand.MoveTo(id = coordinator.nextCommandId(), center = GeoCoordinate(47.0, 11.0))
        coordinator.requestOpeningCameraCommand("hike", wholeHike)

        assertThat(coordinator.pendingCameraCommand.value).isEqualTo(wholeHike)
    }
}
