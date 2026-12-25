package app.openhikes.core.data

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.photos.PhotoAssetIdentity
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.SyncFailedException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** When the gallery shows a camera photo's copy, and what becomes of one it may not hold whole. */
@RunWith(RobolectricTestRunner::class)
class MediaStorePhotoLibraryMirrorTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val gallery =
        Robolectric.setupContentProvider(TestGallery::class.java, PhotoAssetIdentity.MEDIA_STORE_AUTHORITY)
    private lateinit var picture: File

    @Before
    fun setUp() {
        picture = temp.newFile()
        gallery.picture = picture
    }

    @Test
    fun aStoredCopyIsShown() = runTest {
        val identity = mirror().getOrThrow()

        assertThat(identity).isEqualTo(PhotoAssetIdentity.mediaStoreImage(ContentUris.parseId(TestGallery.ROW)))
        assertThat(PhotoBitmapDecoder.canOpen(picture.readBytes())).isTrue()
        assertThat(gallery.calls).containsExactly("insert, pending 1", "update, pending 0").inOrder()
    }

    /** As on a full phone, which takes every byte and tells only a sync that it had no room for them. */
    @Test
    fun aCopyThatCannotBeSyncedIsDeletedWithoutBeingShown() = runTest {
        val unsynced = UnsyncedOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(TestGallery.ROW, unsynced)

        val failure = mirror().exceptionOrNull()

        assertThat(failure).isInstanceOf(SyncFailedException::class.java)
        assertThat(unsynced.byteCount).isGreaterThan(0)
        assertThat(gallery.calls).containsExactly("insert, pending 1", "delete").inOrder()
    }

    private suspend fun TestScope.mirror(): Result<String> =
        MediaStorePhotoLibraryMirror(context, StandardTestDispatcher(testScheduler)).saveCameraPhoto(
            jpegBytes = SeededPhotoGenerator.generateJpeg(1),
            capturedAtEpochMillis = 1_780_000_000_000L,
            coordinate = null
        )

    /** Takes whatever is written to it, over a descriptor that names no open file, so its sync fails. */
    private class UnsyncedOutputStream : FileOutputStream(FileDescriptor()) {
        var byteCount = 0
            private set

        override fun write(bytes: ByteArray) {
            byteCount += bytes.size
        }

        override fun close() = Unit
    }

    /** The phone's gallery with room for one picture. */
    internal class TestGallery : ContentProvider() {
        lateinit var picture: File
        val calls = mutableListOf<String>()

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            calls += "insert, ${pending(values)}"
            return ROW
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(picture, ParcelFileDescriptor.parseMode(mode))

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int {
            calls += "update, ${pending(values)}"
            return 1
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            calls += "delete"
            return 1
        }

        override fun getType(uri: Uri): String = "image/jpeg"

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = null

        private fun pending(values: ContentValues?): String =
            "pending ${values?.getAsInteger(MediaStore.Images.Media.IS_PENDING)}"

        companion object {
            val ROW: Uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 7L)
        }
    }
}
