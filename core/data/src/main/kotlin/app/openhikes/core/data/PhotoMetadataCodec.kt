package app.openhikes.core.data

import androidx.exifinterface.media.ExifInterface
import app.openhikes.core.common.photos.PhotoCaptureDate
import app.openhikes.core.common.photos.PhotoCreditNotice
import app.openhikes.core.common.photos.PhotoCreditXmp
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PickedPhotoMetadata
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.ZoneId

/**
 * Reads and losslessly stamps EXIF capture time, GPS coordinates, and attribution metadata using
 * AndroidX [ExifInterface].
 */
object PhotoMetadataCodec {
    fun readMetadata(bytes: ByteArray, fallbackZone: ZoneId = ZoneId.systemDefault()): PickedPhotoMetadata =
        readMetadata(ByteArrayInputStream(bytes), fallbackZone)

    fun readMetadata(inputStream: InputStream, fallbackZone: ZoneId = ZoneId.systemDefault()): PickedPhotoMetadata =
        readMetadataSafely(fallbackZone) { ExifInterface(inputStream) }

    /** Matching needs the camera's capture time. TIFF modification and digitization dates can come later. */
    internal fun readMatchingMetadata(bytes: ByteArray, fallbackZone: ZoneId): PickedPhotoMetadata =
        readMetadataSafely(fallbackZone, requireOriginalDate = true) { ExifInterface(ByteArrayInputStream(bytes)) }

    private inline fun readMetadataSafely(
        fallbackZone: ZoneId,
        requireOriginalDate: Boolean = false,
        openExif: () -> ExifInterface
    ): PickedPhotoMetadata {
        val exif = try {
            openExif()
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
        return if (exif != null) readMetadata(exif, fallbackZone, requireOriginalDate) else PickedPhotoMetadata()
    }

    private fun readMetadata(
        exif: ExifInterface,
        fallbackZone: ZoneId,
        requireOriginalDate: Boolean
    ): PickedPhotoMetadata {
        val originalDate = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
        val originalOffset = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
        val capturedAt = if (requireOriginalDate) {
            PhotoCaptureDate.parseExifTimestamp(originalDate, originalOffset, fallbackZone)
                ?.plus(originalSubsecondMillis(exif))
        } else {
            PhotoCaptureDate.resolveCaptureTimestamp(
                dateTimeOriginal = originalDate,
                offsetTimeOriginal = originalOffset,
                dateTimeDigitized = exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED),
                offsetTimeDigitized = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED),
                tiffDateTime = exif.getAttribute(ExifInterface.TAG_DATETIME),
                offsetTime = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME),
                fallbackZone = fallbackZone
            )
        }
        val latLong = exif.latLong
        val coordinate = if (latLong != null) {
            runCatching { GeoCoordinate(latitude = latLong[0], longitude = latLong[1]) }.getOrNull()
        } else {
            null
        }
        return PickedPhotoMetadata(
            capturedAtEpochMillis = capturedAt,
            coordinate = coordinate
        )
    }

    private fun originalSubsecondMillis(exif: ExifInterface): Long {
        val fraction = exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL)?.trim().orEmpty()
        if (fraction.isEmpty() || fraction.any { it !in '0'..'9' }) return 0L
        return fraction.take(MILLISECOND_DIGITS).padEnd(MILLISECOND_DIGITS, '0').toLong()
    }

    /**
     * Stamps capture wall-clock time, offset, and optional GPS coordinates directly into [file]
     * without re-encoding image pixels.
     */
    fun stampCaptureMetadata(
        file: File,
        capturedAtEpochMillis: Long,
        coordinate: GeoCoordinate?,
        zone: ZoneId = ZoneId.systemDefault()
    ): Boolean = runCatching {
        val exif = ExifInterface(file)
        val wallClock = PhotoCaptureDate.formatExifWallClock(capturedAtEpochMillis, zone)
        val offset = PhotoCaptureDate.formatExifOffset(capturedAtEpochMillis, zone)
        val fraction = Math.floorMod(capturedAtEpochMillis, MILLIS_PER_SECOND)
            .toString()
            .padStart(MILLISECOND_DIGITS, '0')
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, wallClock)
        exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, wallClock)
        exif.setAttribute(ExifInterface.TAG_DATETIME, wallClock)
        exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, fraction)
        exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_DIGITIZED, fraction)
        exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME, fraction)
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset)
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset)
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset)
        if (coordinate != null) {
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, formatDms(kotlin.math.abs(coordinate.latitude)))
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, if (coordinate.latitude >= 0.0) "N" else "S")
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, formatDms(kotlin.math.abs(coordinate.longitude)))
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, if (coordinate.longitude >= 0.0) "E" else "W")
            exif.setAttribute(
                ExifInterface.TAG_GPS_DATESTAMP,
                PhotoCaptureDate.formatGpsDateStamp(capturedAtEpochMillis)
            )
            exif.setAttribute(
                ExifInterface.TAG_GPS_TIMESTAMP,
                PhotoCaptureDate.formatGpsTimeStamp(capturedAtEpochMillis)
            )
        }
        exif.saveAttributes()
        true
    }.getOrDefault(false)

    /** Whether [stampCreditMetadata] can write to a file of [pathExtension]: [ExifInterface] saves to these alone. */
    fun canStampCredit(pathExtension: String): Boolean = pathExtension.lowercase() in STAMPABLE_EXTENSIONS

    /**
     * Losslessly writes a Wikimedia Commons copy's [credit] into an exported copy [file], never
     * into an original, and returns false when it could not be written.
     *
     * EXIF's artist, copyright and user comment fields hold ASCII only, and anything else written
     * there turns into question marks. So they get the credit's ASCII form
     * ([PhotoCreditNotice.asciiText], [PhotoCreditNotice.asciiAuthor]), and an artist that can't
     * be written whole is cleared rather than left to contradict the credit. The whole notice, in
     * any script, goes into the file's XMP ([PhotoCreditXmp]), which replaces any XMP the copy had:
     * the Commons file page is the authority on its license.
     */
    fun stampCreditMetadata(file: File, credit: PhotoCreditNotice): Boolean = runCatching {
        val exif = ExifInterface(file)
        if (credit.author != null) {
            exif.setAttribute(ExifInterface.TAG_ARTIST, credit.asciiAuthor)
        }
        val asciiText = credit.asciiText.ifEmpty { null }
        exif.setAttribute(ExifInterface.TAG_COPYRIGHT, asciiText)
        exif.setAttribute(ExifInterface.TAG_USER_COMMENT, asciiText)
        exif.setAttribute(ExifInterface.TAG_XMP, PhotoCreditXmp.packet(credit))
        exif.saveAttributes()
        true
    }.getOrDefault(false)

    private fun formatDms(absDegrees: Double): String {
        val degrees = absDegrees.toInt()
        val minutesFloat = (absDegrees - degrees) * MINUTES_PER_DEGREE
        val minutes = minutesFloat.toInt()
        val secondsScaled = kotlin.math.round((minutesFloat - minutes) * SECONDS_PER_MINUTE * DMS_SCALE).toLong()
        return "$degrees/1,$minutes/1,$secondsScaled/$DMS_SCALE"
    }

    private val STAMPABLE_EXTENSIONS = setOf("jpeg", "jpg", "png", "webp")
    private const val MILLISECOND_DIGITS = 3
    private const val MILLIS_PER_SECOND = 1_000L
    private const val MINUTES_PER_DEGREE = 60.0
    private const val SECONDS_PER_MINUTE = 60.0
    private const val DMS_SCALE = 10_000L
}
