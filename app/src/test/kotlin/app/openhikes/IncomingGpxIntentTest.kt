package app.openhikes

import android.content.ClipData
import android.content.Context
import android.content.Intent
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

    private fun contentUri(intent: Intent): Uri? =
        IncomingGpxIntent.contentUri(intent) { authority -> IncomingGpxIntent.isOwnAuthority(context, authority) }
}
