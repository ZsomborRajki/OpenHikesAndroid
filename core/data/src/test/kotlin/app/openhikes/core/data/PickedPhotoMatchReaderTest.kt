package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.photos.PhotoAssetIdentity
import app.openhikes.core.model.GeoCoordinate
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PickedPhotoMatchReaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun selectedPickerUriUsesOriginalTimeOffsetFractionsCoordinatesAndExistingMediaIdentity() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val user = AndroidPhotoFileIo.currentUserId()
        val authority = PhotoAssetIdentity.PHOTO_PICKER_LOCAL_AUTHORITY
        val uri = Uri.parse("content://media/picker/$user/$authority/media/42")
        val coordinate = GeoCoordinate(latitude = 47.7215, longitude = 12.8345)
        val captured = Instant.parse("2026-01-02T00:01:00.500Z").toEpochMilli()
        val file = jpeg()
        assertThat(PhotoMetadataCodec.stampCaptureMetadata(file, captured, coordinate, ZoneOffset.ofHours(-8))).isTrue()
        ExifInterface(file).apply {
            assertThat(getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL)).isEqualTo("500")
            setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, "5")
            saveAttributes()
        }
        val bytes = file.readBytes()
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        val reader = PickedPhotoMatchReader(AndroidPhotoFileIo(context, dispatcher), dispatcher)

        val read = reader.inspect(uri.toString(), ZoneOffset.ofHours(5)) as PickedPhotoRead.Candidate

        assertThat(read.asset.localIdentifier).isEqualTo(PhotoAssetIdentity.mediaStoreImage(42L))
        assertThat(read.asset.createdAtEpochMillis).isEqualTo(captured)
        val actual = checkNotNull(read.asset.coordinate)
        assertThat(actual.latitude).isWithin(0.00001).of(coordinate.latitude)
        assertThat(actual.longitude).isWithin(0.00001).of(coordinate.longitude)
        assertThat(read.thumbnailBytes).isNotNull()
        val opened = reader.readForImport(uri.toString(), read.asset.localIdentifier, read.contentDigest)
        assertThat(opened).isEqualTo(bytes)
    }

    @Test
    fun modificationDateAndGpsDoNotSubstituteForMissingCaptureTime() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = jpeg()
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME, "2026:01:02 00:01:00")
            setLatLong(47.7215, 12.8345)
            saveAttributes()
        }
        val reader = PickedPhotoMatchReader(AndroidPhotoFileIo(context, dispatcher), dispatcher)

        assertThat(reader.inspect(Uri.fromFile(file).toString(), ZoneOffset.UTC))
            .isEqualTo(PickedPhotoRead.NoCaptureTime)
    }

    @Test
    fun revocationAndBoundedReadsFailOnlyThatItem() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = Uri.parse("content://media/picker/0/provider/media/revoked")
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { throw SecurityException("revoked") }
        val file = jpeg()
        assertThat(PhotoMetadataCodec.stampCaptureMetadata(file, 1_767_312_060_000L, null)).isTrue()
        val exact = Uri.fromFile(file).toString()
        val same = Uri.fromFile(tempFolder.newFile().apply { writeBytes(file.readBytes()) }).toString()
        val oversized = Uri.fromFile(jpeg().apply { appendBytes(ByteArray(file.length().toInt())) }).toString()
        val photoIo = AndroidPhotoFileIo(context, dispatcher, maxImageBytes = file.length().toInt())
        val reader = PickedPhotoMatchReader(photoIo, dispatcher)

        assertThat(reader.inspect(oversized, ZoneOffset.UTC)).isEqualTo(PickedPhotoRead.Unreadable)
        assertThat(reader.inspect(uri.toString(), ZoneOffset.UTC)).isEqualTo(PickedPhotoRead.Unreadable)

        val candidate = reader.inspect(exact, ZoneOffset.UTC) as PickedPhotoRead.Candidate
        val repeated = reader.inspect(same, ZoneOffset.UTC) as PickedPhotoRead.Candidate
        assertThat(candidate.asset.coordinate).isNull()
        assertThat(candidate.asset.localIdentifier).isEqualTo(repeated.asset.localIdentifier)
    }

    private fun jpeg(): File = tempFolder.newFile().apply { writeBytes(SeededPhotoGenerator.generateJpeg(0)) }
}
