package app.openhikes.core.common.photos

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-JVM magic-byte detector identifying image container formats so imported photos are stored
 * byte-for-byte with an accurate filename extension and non-image payloads are rejected safely.
 *
 * It recognizes the photo formats Android's `ImageDecoder` opens, which is what draws every photo in
 * the app, and names each as iOS does. iOS also keeps formats Android has no decoder for, among them
 * TIFF, JPEG 2000 and Photoshop files; those, and the raw formats of single camera makers, which start
 * like any TIFF, are not recognized, so an import leaves them out and says so.
 *
 * A recognized header is no proof that the file opens: an importer asks the decoder too.
 */
object ImageDataFormat {
    private const val MIN_HEADER_BYTES = 12
    private const val JPEG_HEADER_LENGTH = 3
    private const val GIF_HEADER_LENGTH = 6
    private const val BYTE_MASK = 0xFF
    private const val JPEG_MARKER_0 = 0xFF
    private const val JPEG_MARKER_1 = 0xD8
    private const val JPEG_MARKER_2 = 0xFF
    private const val FTYP_OFFSET = 4
    private const val BRAND_OFFSET = 8
    private const val BRAND_LENGTH = 4
    private const val BMP_INFO_SIZE_OFFSET = 14
    private const val BMP_MIN_BYTES = 18
    private const val TIFF_DIRECTORY_OFFSET = 4
    private const val TIFF_COUNT_BYTES = 2
    private const val TIFF_ENTRY_BYTES = 12
    private const val SHORT_MASK = 0xFFFF
    private const val DNG_VERSION_TAG = 0xC612

    private val PNG_SIGNATURE = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val HEIF_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1")
    private val AVIF_BRANDS = setOf("avif", "avis")

    /** The sizes a BMP's info header comes in: "BM" alone could start any text. */
    private val BMP_INFO_SIZES = setOf(12, 40, 52, 56, 64, 108, 124)

    /**
     * Returns the canonical lowercase file extension (`"jpeg"`, `"png"`, `"webp"`, `"heic"`,
     * `"avif"`, `"gif"`, `"bmp"`, `"dng"`) for [bytes], or `null` if [bytes] does not start with a
     * recognized image header.
     */
    fun detectExtension(bytes: ByteArray): String? = when {
        isJpeg(bytes) -> "jpeg"
        isPng(bytes) -> "png"
        isWebp(bytes) -> "webp"
        hasBrand(bytes, HEIF_BRANDS) -> "heic"
        hasBrand(bytes, AVIF_BRANDS) -> "avif"
        isGif(bytes) -> "gif"
        isBmp(bytes) -> "bmp"
        isDng(bytes) -> "dng"
        else -> null
    }

    /**
     * The MIME type a file with the canonical [extension] ([detectExtension]) is handed to
     * another app with; `image/jpeg` for anything else, the format every OpenHikes photo falls
     * back to.
     */
    fun mimeType(extension: String): String = when (extension.lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heic"
        "avif" -> "image/avif"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "dng" -> "image/x-adobe-dng"
        else -> "image/jpeg"
    }

    private fun isJpeg(bytes: ByteArray): Boolean = bytes.size >= JPEG_HEADER_LENGTH &&
        (bytes[0].toInt() and BYTE_MASK) == JPEG_MARKER_0 &&
        (bytes[1].toInt() and BYTE_MASK) == JPEG_MARKER_1 &&
        (bytes[2].toInt() and BYTE_MASK) == JPEG_MARKER_2

    private fun isPng(bytes: ByteArray): Boolean = bytes.size >= PNG_SIGNATURE.size &&
        PNG_SIGNATURE.indices.all { index -> (bytes[index].toInt() and BYTE_MASK) == PNG_SIGNATURE[index] }

    private fun isWebp(bytes: ByteArray): Boolean = bytes.size >= MIN_HEADER_BYTES &&
        ascii(bytes, 0, BRAND_LENGTH) == "RIFF" &&
        ascii(bytes, BRAND_OFFSET, BRAND_LENGTH) == "WEBP"

    private fun hasBrand(bytes: ByteArray, brands: Set<String>): Boolean = bytes.size >= MIN_HEADER_BYTES &&
        ascii(bytes, FTYP_OFFSET, BRAND_LENGTH) == "ftyp" &&
        ascii(bytes, BRAND_OFFSET, BRAND_LENGTH).lowercase() in brands

    private fun isGif(bytes: ByteArray): Boolean {
        if (bytes.size < GIF_HEADER_LENGTH) return false
        val header = ascii(bytes, 0, GIF_HEADER_LENGTH)
        return header == "GIF87a" || header == "GIF89a"
    }

    private fun isBmp(bytes: ByteArray): Boolean = bytes.size >= BMP_MIN_BYTES &&
        ascii(bytes, 0, 2) == "BM" &&
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(BMP_INFO_SIZE_OFFSET) in BMP_INFO_SIZES

    /** A DNG is a TIFF whose first directory carries the DNG version; Android opens no other TIFF. */
    private fun isDng(bytes: ByteArray): Boolean {
        val order = tiffByteOrder(bytes) ?: return false
        val tiff = ByteBuffer.wrap(bytes).order(order)
        val directory = tiff.getInt(TIFF_DIRECTORY_OFFSET)
        val isInFile = directory in 0..bytes.size - TIFF_COUNT_BYTES
        val entryCount = if (isInFile) tiff.getShort(directory).toInt() and SHORT_MASK else 0
        val firstEntry = directory + TIFF_COUNT_BYTES
        return (0 until minOf(entryCount, (bytes.size - firstEntry) / TIFF_ENTRY_BYTES)).any { index ->
            (tiff.getShort(firstEntry + index * TIFF_ENTRY_BYTES).toInt() and SHORT_MASK) == DNG_VERSION_TAG
        }
    }

    private fun tiffByteOrder(bytes: ByteArray): ByteOrder? =
        when (if (bytes.size < MIN_HEADER_BYTES) "" else ascii(bytes, 0, TIFF_DIRECTORY_OFFSET)) {
            "II*\u0000" -> ByteOrder.LITTLE_ENDIAN
            "MM\u0000*" -> ByteOrder.BIG_ENDIAN
            else -> null
        }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String =
        bytes.copyOfRange(offset, offset + length).toString(Charsets.US_ASCII)
}
