package app.openhikes

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.testing.android.FileProviderRootsRule
import app.openhikes.core.ui.share.PhotoShareSheet
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhotoShareSheetProviderTest {
    @get:Rule
    val fileProviderRoots = FileProviderRootsRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun openPreservesDisplayNameMimeReadOnlyUriAndClipAndHandlesMissingOrDeniedChooser() {
        val sharedDir = File(context.cacheDir, "shared_photos").apply { mkdirs() }
        val file = File(sharedDir, "card-1234.jpeg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte())) }
        val launched = mutableListOf<Intent>()

        val opened = PhotoShareSheet.open(
            context = context,
            file = file,
            displayName = "Ridge Loop-2027-01-15.jpeg",
            mimeType = "image/jpeg",
            chooserTitle = "Share hike",
            startActivity = { launched += it }
        )

        assertThat(opened).isTrue()
        assertThat(launched).hasSize(1)
        val chooser = launched.single()
        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        assertThat(chooser.getCharSequenceExtra(Intent.EXTRA_TITLE)).isEqualTo("Share hike")
        assertThat(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .isEqualTo(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(send.type).isEqualTo("image/jpeg")
        assertThat(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .isEqualTo(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val uri = checkNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertThat(send.clipData?.description?.label).isEqualTo("Ridge Loop-2027-01-15.jpeg")
        assertThat(send.clipData?.getItemAt(0)?.uri).isEqualTo(uri)
        val queriedName = context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
        assertThat(queriedName).isEqualTo("Ridge Loop-2027-01-15.jpeg")

        assertThat(
            PhotoShareSheet.open(
                context = context,
                file = file,
                displayName = "Ridge Loop-2027-01-15.jpeg",
                mimeType = "image/jpeg",
                chooserTitle = "Share hike",
                startActivity = { throw ActivityNotFoundException("no chooser") }
            )
        ).isFalse()

        assertThat(
            PhotoShareSheet.open(
                context = context,
                file = file,
                displayName = "Ridge Loop-2027-01-15.jpeg",
                mimeType = "image/jpeg",
                chooserTitle = "Share hike",
                startActivity = { throw SecurityException("denied") }
            )
        ).isFalse()
    }

    @Test
    fun openRefusesFileOutsideFileProviderRootsWithoutLaunching() {
        val outside = File(context.filesDir, "private-card.jpeg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        var launched = false

        val opened = PhotoShareSheet.open(
            context = context,
            file = outside,
            displayName = "Ridge Loop-2027-01-15.jpeg",
            mimeType = "image/jpeg",
            chooserTitle = "Share hike",
            startActivity = { launched = true }
        )

        assertThat(opened).isFalse()
        assertThat(launched).isFalse()
    }
}
