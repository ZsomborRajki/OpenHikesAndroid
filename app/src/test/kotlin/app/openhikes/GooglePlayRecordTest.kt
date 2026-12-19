package app.openhikes

import app.openhikes.core.testing.PlayManifestInventory
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Keeps `docs/google-play.md` true to the phone app Google Play receives: every permission, foreground
 * service type and exported component of the release build, libraries' entries included, has its row
 * in the phone inventory, so it is declared or explained to the Play Console, and no row outlives
 * what it describes.
 */
class GooglePlayRecordTest {
    @Test
    fun phoneInventoryListsExactlyWhatTheReleaseManifestHolds() {
        assertWithMessage("docs/google-play.md, phone inventory, against the release build's merged manifest")
            .that(PlayManifestInventory.releaseBuildDifferences(section = "phone"))
            .isEmpty()
    }
}
