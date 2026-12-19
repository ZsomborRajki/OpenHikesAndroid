package app.openhikes.wear

import app.openhikes.core.testing.PlayManifestInventory
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Keeps `docs/google-play.md` true to the watch app Google Play receives: every permission, foreground
 * service type and exported component of the release build, libraries' entries included, has its row
 * in the watch inventory, and no row outlives what it describes.
 */
class GooglePlayRecordTest {
    @Test
    fun watchInventoryListsExactlyWhatTheReleaseManifestHolds() {
        assertWithMessage("docs/google-play.md, watch inventory, against the release build's merged manifest")
            .that(PlayManifestInventory.releaseBuildDifferences(section = "watch"))
            .isEmpty()
    }
}
