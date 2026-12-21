package app.openhikes.wear

import app.openhikes.core.testing.PlayManifestInventory
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.w3c.dom.Element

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

    /** The inventory cannot tell: the receiver is not exported, and WorkManager has the permission too. */
    @Test
    fun theRestartPermissionsRowNamesTheReceiverAndBroadcastsTheReleaseManifestHolds() {
        val receivers = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(file(PlayManifestInventory.RELEASE_MANIFEST_PROPERTY))
            .getElementsByTagName("receiver")
        val receiver = (0 until receivers.length).map { receivers.item(it) as Element }
            .single { it.getAttribute("android:name") == "app.openhikes.wear.surfaces.InterruptedHikeCheckReceiver" }
        val actions = receiver.getElementsByTagName("action")
            .let { found -> (0 until found.length).map { (found.item(it) as Element).getAttribute("android:name") } }
        assertThat(actions)
            .containsExactly("android.intent.action.BOOT_COMPLETED", "android.intent.action.MY_PACKAGE_REPLACED")

        val row = file(PlayManifestInventory.RECORD_PROPERTY).readText()
            .substringAfter("<!-- inventory:watch -->").lines()
            .first { "`android.permission.RECEIVE_BOOT_COMPLETED`" in it }
        for (name in listOf("InterruptedHikeCheckReceiver") + actions.map { it.substringAfterLast('.') }) {
            assertThat(row).contains("`$name`")
        }
    }

    private fun file(property: String) = File(checkNotNull(System.getProperty(property)) { "$property is not set" })
}
