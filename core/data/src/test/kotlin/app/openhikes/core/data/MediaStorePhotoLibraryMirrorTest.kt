package app.openhikes.core.data

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.photos.PhotoAssetIdentity
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MediaStorePhotoLibraryMirrorTest {
    @get:Rule
    val gallery = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** The first photo after a process ended can be saved before the launch has swept, or while it does. */
    @Test
    fun aPhotoOnItsWayToTheGalleryClearsTheLeftoversAndIsNeverSweptItself() = runTest {
        val stagingManager = PhotoStagingManager(context, UnconfinedTestDispatcher(testScheduler))
        val leftBehind = File(context.cacheDir, "mirror-of-an-ended-process.jpeg").apply { writeText("x") }
        val saved = gallery.newFile("saved.jpeg")
        val copiesAfterSweep = mutableListOf<File>()
        Robolectric.setupContentProvider(GalleryProvider::class.java, PhotoAssetIdentity.MEDIA_STORE_AUTHORITY).apply {
            file = saved
            onInsert = {
                runBlocking { stagingManager.sweepAbandoned() }
                copiesAfterSweep += galleryCopies()
            }
        }
        val mirror = MediaStorePhotoLibraryMirror(context, stagingManager, StandardTestDispatcher(testScheduler))

        val identity = mirror.saveCameraPhoto(
            jpegBytes = SeededPhotoGenerator.generateJpeg(1),
            capturedAtEpochMillis = CAPTURED_AT_MILLIS,
            coordinate = null
        ).getOrThrow()

        assertThat(identity).isEqualTo(PhotoAssetIdentity.mediaStoreImage(GalleryProvider.ROW_ID))
        assertThat(copiesAfterSweep).hasSize(1)
        assertThat(copiesAfterSweep).doesNotContain(leftBehind)
        assertThat(galleryCopies()).isEmpty()
        assertThat(PhotoMetadataCodec.readMetadata(saved.readBytes()).capturedAtEpochMillis)
            .isEqualTo(CAPTURED_AT_MILLIS)
    }

    private fun galleryCopies(): List<File> =
        context.cacheDir.listFiles { file -> file.name.startsWith("mirror-") }.orEmpty().toList()

    /** The device's gallery, taking one photo into [file]. */
    class GalleryProvider : ContentProvider() {
        lateinit var file: File
        var onInsert: () -> Unit = {}

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            onInsert()
            return ContentUris.withAppendedId(uri, ROW_ID)
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = 1

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = null

        override fun getType(uri: Uri): String = "image/jpeg"

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        companion object {
            const val ROW_ID = 42L
        }
    }

    private companion object {
        const val CAPTURED_AT_MILLIS = 1_767_225_600_000L
    }
}
