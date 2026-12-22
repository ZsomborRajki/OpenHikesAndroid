package app.openhikes.core.common.photos

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Test

class ImageDataFormatTest {
    @Test
    fun detectsKnownImageMagicHeadersAndRejectsNonImages() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)
        val webp = "RIFF1234WEBP".toByteArray(Charsets.US_ASCII)
        val heic = byteArrayOf(0, 0, 0, 24) + "ftypheic".toByteArray(Charsets.US_ASCII)
        val gif = "GIF89a1234".toByteArray(Charsets.US_ASCII)
        val text = "not an image".toByteArray(Charsets.UTF_8)

        assertThat(ImageDataFormat.detectExtension(jpeg)).isEqualTo("jpeg")
        assertThat(ImageDataFormat.detectExtension(png)).isEqualTo("png")
        assertThat(ImageDataFormat.detectExtension(webp)).isEqualTo("webp")
        assertThat(ImageDataFormat.detectExtension(heic)).isEqualTo("heic")
        assertThat(ImageDataFormat.detectExtension(gif)).isEqualTo("gif")
        assertThat(ImageDataFormat.detectExtension(text)).isNull()
        assertThat(ImageDataFormat.detectExtension(byteArrayOf())).isNull()
    }

    @Test
    fun aPictureInAFormatAndroidDecodesIsNamedAsIosNamesIt() {
        assertThat(ImageDataFormat.detectExtension(isoMedia("avif"))).isEqualTo("avif")
        assertThat(ImageDataFormat.detectExtension(isoMedia("avis"))).isEqualTo("avif")
        assertThat(ImageDataFormat.detectExtension(isoMedia("mif1"))).isEqualTo("heic")
        assertThat(ImageDataFormat.detectExtension(bmp(infoHeaderSize = 40))).isEqualTo("bmp")
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            assertWithMessage("$order").that(ImageDataFormat.detectExtension(tiff(order, WIDTH_TAG, DNG_VERSION_TAG)))
                .isEqualTo("dng")
        }
    }

    @Test
    fun aFormatAndroidHasNoDecoderForOrAFileOnlyStartingLikeAPictureIsRefused() {
        val refused = mapOf(
            "TIFF" to tiff(ByteOrder.LITTLE_ENDIAN, WIDTH_TAG),
            "JPEG 2000" to byteArrayOf(0, 0, 0, 12) + "jP  \r\n".toByteArray(Charsets.US_ASCII) + ByteArray(8),
            "Photoshop" to "8BPS".toByteArray(Charsets.US_ASCII) + ByteArray(16),
            "a video" to isoMedia("qt  "),
            "text starting BM" to "BMI and other figures".toByteArray(Charsets.US_ASCII),
            "a cut BMP" to bmp(infoHeaderSize = 40).copyOf(17),
            "a TIFF header alone" to tiff(ByteOrder.LITTLE_ENDIAN, DNG_VERSION_TAG).copyOf(8),
            "a DNG cut before its version" to tiff(ByteOrder.LITTLE_ENDIAN, WIDTH_TAG, DNG_VERSION_TAG).copyOf(24),
            "a directory past the end" to tiff(ByteOrder.BIG_ENDIAN, DNG_VERSION_TAG, directory = Int.MAX_VALUE),
            "a directory before the start" to tiff(ByteOrder.BIG_ENDIAN, DNG_VERSION_TAG, directory = -1)
        )

        for ((what, bytes) in refused) {
            assertWithMessage(what).that(ImageDataFormat.detectExtension(bytes)).isNull()
        }
    }

    @Test
    fun eachDetectedFormatIsHandedOverWithItsOwnImageType() {
        assertThat(ImageDataFormat.mimeType("jpeg")).isEqualTo("image/jpeg")
        assertThat(ImageDataFormat.mimeType("JPG")).isEqualTo("image/jpeg")
        assertThat(ImageDataFormat.mimeType("png")).isEqualTo("image/png")
        assertThat(ImageDataFormat.mimeType("webp")).isEqualTo("image/webp")
        assertThat(ImageDataFormat.mimeType("heic")).isEqualTo("image/heic")
        assertThat(ImageDataFormat.mimeType("gif")).isEqualTo("image/gif")
        assertThat(ImageDataFormat.mimeType("avif")).isEqualTo("image/avif")
        assertThat(ImageDataFormat.mimeType("bmp")).isEqualTo("image/bmp")
        assertThat(ImageDataFormat.mimeType("dng")).isEqualTo("image/x-adobe-dng")
        assertThat(ImageDataFormat.mimeType("")).isEqualTo("image/jpeg")
    }

    private fun isoMedia(brand: String): ByteArray =
        byteArrayOf(0, 0, 0, 24) + "ftyp$brand".toByteArray(Charsets.US_ASCII)

    private fun bmp(infoHeaderSize: Int): ByteArray = ByteBuffer.allocate(54).order(ByteOrder.LITTLE_ENDIAN)
        .put("BM".toByteArray(Charsets.US_ASCII))
        .putInt(14, infoHeaderSize)
        .array()

    /** A TIFF whose one directory, right after the header, holds an entry for each of [tags]. */
    private fun tiff(order: ByteOrder, vararg tags: Int, directory: Int = 8): ByteArray {
        val isLittle = order == ByteOrder.LITTLE_ENDIAN
        val file = ByteBuffer.allocate(8 + 2 + tags.size * 12 + 4).order(order)
            .put((if (isLittle) "II" else "MM").toByteArray(Charsets.US_ASCII))
            .putShort(42)
            .putInt(directory)
            .putShort(tags.size.toShort())
        for (tag in tags) file.putShort(tag.toShort()).putShort(4).putInt(1).putInt(0)
        return file.array()
    }

    private companion object {
        const val WIDTH_TAG = 0x0100
        const val DNG_VERSION_TAG = 0xC612
    }
}
