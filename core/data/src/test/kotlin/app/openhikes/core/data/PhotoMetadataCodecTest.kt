package app.openhikes.core.data

import androidx.exifinterface.media.ExifInterface
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.OrderedHikePhotos
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoMetadataCodecTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val second = Instant.parse("2026-01-02T00:01:00Z").toEpochMilli()

    @Test
    fun directImportAndMatchingKeepBurstOrderEvenWhenIdsSortBackwards() {
        val photos = listOf("a" to second + 900, "z" to second + 25).map { (id, time) ->
            val file = jpeg()
            check(PhotoMetadataCodec.stampCaptureMetadata(file, time, null, ZoneOffset.ofHours(-8)))
            val bytes = file.readBytes()
            val direct = PhotoMetadataCodec.readMetadata(bytes, ZoneOffset.UTC)
            val matched = PhotoMetadataCodec.readMatchingMetadata(bytes, ZoneOffset.UTC)
            assertThat(matched.capturedAtEpochMillis).isEqualTo(time)
            assertThat(direct.capturedAtEpochMillis).isEqualTo(time)
            HikePhoto(id, HikeId("burst"), checkNotNull(direct.capturedAtEpochMillis))
        }

        assertThat(OrderedHikePhotos.from(photos).photos.map { it.id }).containsExactly("z", "a").inOrder()
    }

    @Test
    fun missingOriginalUsesDigitizedOffsetAndFractionOnlyForDirectImport() {
        val bytes = taggedJpeg {
            setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, "999")
            setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, "2026:01:02 02:01:00")
            setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, "+02:00")
            setAttribute(ExifInterface.TAG_SUBSEC_TIME_DIGITIZED, "4")
            setAttribute(ExifInterface.TAG_DATETIME, "2026:01:02 00:01:00")
            setAttribute(ExifInterface.TAG_SUBSEC_TIME, "111")
        }

        assertThat(PhotoMetadataCodec.readMetadata(bytes, ZoneOffset.UTC).capturedAtEpochMillis).isEqualTo(second + 400)
        assertThat(PhotoMetadataCodec.readMatchingMetadata(bytes, ZoneOffset.UTC).capturedAtEpochMillis).isNull()
    }

    @Test
    fun invalidDigitizedDateFallsBackToTiffFractionTruncatedToMillis() {
        val bytes = taggedJpeg {
            setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, "2026:02:30 00:01:00")
            setAttribute(ExifInterface.TAG_SUBSEC_TIME_DIGITIZED, "4")
            setAttribute(ExifInterface.TAG_DATETIME, "2026:01:02 00:01:00")
            setAttribute(ExifInterface.TAG_SUBSEC_TIME, "0129")
        }

        assertThat(PhotoMetadataCodec.readMetadata(bytes, ZoneOffset.UTC).capturedAtEpochMillis).isEqualTo(second + 12)
    }

    @Test
    fun absentOrMalformedOriginalFractionKeepsWholeSecondsWithoutBorrowingOtherFractions() {
        for (fraction in listOf(null, "123x")) {
            val bytes = taggedJpeg {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:01:02 00:01:00")
                setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, fraction)
                setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, "2026:01:02 00:01:00")
                setAttribute(ExifInterface.TAG_SUBSEC_TIME_DIGITIZED, "6")
            }

            assertThat(PhotoMetadataCodec.readMetadata(bytes, ZoneOffset.UTC).capturedAtEpochMillis).isEqualTo(second)
            assertThat(PhotoMetadataCodec.readMatchingMetadata(bytes, ZoneOffset.UTC).capturedAtEpochMillis)
                .isEqualTo(second)
        }
    }

    private fun jpeg() = temp.newFile().apply { writeBytes(SeededPhotoGenerator.generateJpeg(0)) }

    private fun taggedJpeg(tags: ExifInterface.() -> Unit): ByteArray {
        val file = jpeg()
        ExifInterface(file).apply(tags).saveAttributes()
        return file.readBytes()
    }
}
