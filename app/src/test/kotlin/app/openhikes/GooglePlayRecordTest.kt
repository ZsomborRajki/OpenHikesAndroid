package app.openhikes

import app.openhikes.core.testing.PlayManifestInventory
import app.openhikes.core.testing.PlayManifestNetworkTrust
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Keeps `docs/google-play.md` true to the phone app Google Play receives: every permission, foreground
 * service type and exported component of the release build, libraries' entries included, has its row
 * in the phone inventory, so it is declared or explained to the Play Console, and no row outlives
 * what it describes. The release build also keeps the record's word that every request uses HTTPS
 * with no network security configuration: the one `benchmarkRelease` declares for the minified
 * release journey's test certificate never reaches it.
 */
class GooglePlayRecordTest {
    @Test
    fun phoneInventoryListsExactlyWhatTheReleaseManifestHolds() {
        assertWithMessage("docs/google-play.md, phone inventory, against the release build's merged manifest")
            .that(PlayManifestInventory.releaseBuildDifferences(section = "phone"))
            .isEmpty()
    }

    @Test
    fun releaseManifestHasNoCleartextTrafficAndNoNetworkSecurityConfig() {
        assertWithMessage("docs/google-play.md, Network hosts, against the release build's merged manifest")
            .that(PlayManifestNetworkTrust.releaseBuildDifferences())
            .isEmpty()
    }

    @Test
    fun releaseManifestUsesPickerGrantsWithoutMediaOrStoragePermissions() {
        val mediaPermissions = setOf(
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
            "android.permission.ACCESS_MEDIA_LOCATION",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.MANAGE_EXTERNAL_STORAGE"
        )
        val requested = PlayManifestInventory.releaseBuildInventory().permissions
        assertWithMessage("The merged phone release manifest must use Photo Picker grants")
            .that(requested intersect mediaPermissions)
            .isEmpty()
    }
}
