package app.openhikes

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IncomingGpxIntentTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fileUri = Uri.parse("content://com.android.externalstorage.documents/document/primary%3AHike.gpx")

    @Test
    fun readsTheFileOpenedFromFilesOrSharedToOpenHikes() {
        val opened = Intent(Intent.ACTION_VIEW).setDataAndType(fileUri, "application/gpx+xml")
        assertThat(contentUri(opened)).isEqualTo(fileUri)

        val shared = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, fileUri)
        }
        assertThat(contentUri(shared)).isEqualTo(fileUri)

        val sharedAsClipOnly = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            clipData = ClipData.newRawUri(null, fileUri)
        }
        assertThat(contentUri(sharedAsClipOnly)).isEqualTo(fileUri)
    }

    @Test
    fun ignoresLaunchesThatHandOverNoFile() {
        assertThat(contentUri(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))).isNull()
        assertThat(contentUri(Intent(Intent.ACTION_VIEW, Uri.parse("openhikes://hike/abc")))).isNull()
        assertThat(contentUri(Intent(Intent.ACTION_SEND).setType("application/gpx+xml"))).isNull()
    }

    @Test
    fun neverReadsFilePathsOrOpenHikesOwnProviders() {
        val ownFileProvider = "content://${context.packageName}.fileprovider/exports/hike.gpx"
        val crossUserOwnProvider = "content://0@${context.packageName}.fileprovider/exports/hike.gpx"
        val filePath = "file:///data/data/${context.packageName}/databases/openhikes.db"

        for (uriString in listOf(ownFileProvider, crossUserOwnProvider, filePath)) {
            assertThat(contentUri(Intent(Intent.ACTION_VIEW, Uri.parse(uriString)))).isNull()
            val shared = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Uri.parse(uriString))
            assertThat(contentUri(shared)).isNull()
        }
    }

    @Test
    fun ignoresTheFileAgainWhenOpenHikesIsReopenedFromRecents() {
        val reopened = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(fileUri, "application/gpx+xml")
            addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        }
        assertThat(contentUri(reopened)).isNull()
    }

    @Test
    fun genericallyTypedFileWhoseUriNamesNoGpxNeedsItsDisplayNameChecked() {
        val downloads = Uri.parse("content://com.android.providers.downloads.documents/document/msf%3A1234")
        val generic = Intent(Intent.ACTION_VIEW).setDataAndType(downloads, "application/octet-stream")
        assertThat(contentUri(generic)).isEqualTo(downloads)
        assertThat(IncomingGpxIntent.needsGpxFileName(generic, downloads)).isTrue()

        val typedGpx = Intent(Intent.ACTION_VIEW).setDataAndType(downloads, "application/gpx+xml")
        assertThat(IncomingGpxIntent.needsGpxFileName(typedGpx, downloads)).isFalse()
        val namedGpx = Intent(Intent.ACTION_VIEW).setDataAndType(fileUri, "application/octet-stream")
        assertThat(IncomingGpxIntent.needsGpxFileName(namedGpx, fileUri)).isFalse()
    }

    @Test
    fun filesManagersReachTheRunningMapSessionForEveryShapeOfGpxDocument() {
        val downloads = Uri.parse("content://com.android.providers.downloads.documents/document/msf%3A1234")
        val shapes = listOf(
            downloads to "application/octet-stream",
            downloads to "text/xml",
            downloads to "application/gpx+xml",
            fileUri to "application/octet-stream"
        )
        for ((uri, type) in shapes) {
            val opened = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).setPackage(context.packageName)
            val resolved = context.packageManager.queryIntentActivities(opened, PackageManager.ResolveInfoFlags.of(0))
            val main = resolved.single { it.activityInfo.name == MainActivity::class.java.name }.activityInfo
            assertThat(main.launchMode).isEqualTo(ActivityInfo.LAUNCH_SINGLE_TASK)
        }
    }

    private fun contentUri(intent: Intent): Uri? =
        IncomingGpxIntent.contentUri(intent) { authority -> IncomingGpxIntent.isOwnAuthority(context, authority) }
}
