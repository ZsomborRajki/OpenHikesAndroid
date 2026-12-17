package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.common.photos.PhotoCreditNotice
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URLDecoder
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Prepares the pictures OpenHikes hands to Android's share sheet outside a saved hike's gallery
 * (which goes through [HikeRepository.prepareSharePhotoFile]): each is a copy of its own in the
 * share cache, written off the main thread, named and typed for what it is, and readable for as
 * long as [ShareFileStore.RETENTION_MILLIS] whatever happens to the file it was made from.
 */
interface PhotoShareRepository {
    /**
     * Copies a Community photo's downloaded picture ([CommonsTrailPhoto.localFilePath]) for the
     * share sheet, named for its Commons file and typed by its bytes. Fails with
     * [FileNotFoundException] when the picture is not on the device, and with another
     * [IOException] when the copy can't be written, such as on a full disk.
     *
     * The copy goes as Commons served it; its credit comes back as
     * [PreparedSharePhoto.creditText], for the share's message.
     */
    suspend fun prepareCommonsPhoto(photo: CommonsTrailPhoto): Result<PreparedSharePhoto>

    /**
     * The Commons credit for [credit] in the app's language (`PhotoCreditNotice.text`), the
     * message a Community photo goes out with, with its picture or alone when only the link can
     * go; `null` when the credit holds nothing usable.
     */
    fun creditText(credit: CommonsPhotoCredit): String?

    /** Writes a picture OpenHikes drew, such as a walk's share card, as [fileName] of [mimeType]. */
    suspend fun prepareImage(fileName: String, mimeType: String, bytes: ByteArray): Result<PreparedSharePhoto>
}

@Singleton
internal class DefaultPhotoShareRepository @Inject constructor(
    private val shareCache: ShareCache,
    private val creditWording: ResourcePhotoCreditWording,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : PhotoShareRepository {
    override suspend fun prepareCommonsPhoto(photo: CommonsTrailPhoto): Result<PreparedSharePhoto> =
        withContext(ioDispatcher) {
            val source = photo.localFilePath?.let(::File)?.takeIf(File::isFile)
                ?: return@withContext Result.failure(FileNotFoundException("Photo is not on this device"))
            val bytes = try {
                source.readBytes()
            } catch (error: IOException) {
                return@withContext Result.failure(error)
            }
            val extension = ImageDataFormat.detectExtension(bytes)
                ?: return@withContext Result.failure(IOException("Not a picture"))
            val fileName = "${ShareFileNames.commonsStem(photo)}.$extension"
            shareCache.photos
                .write(fileName, ImageDataFormat.mimeType(extension)) { output -> output.write(bytes) }
                .map { prepared -> prepared.toSharePhoto().copy(creditText = creditText(photo.credit)) }
        }

    override fun creditText(credit: CommonsPhotoCredit): String? = PhotoCreditNotice.of(credit, creditWording)?.text

    override suspend fun prepareImage(
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): Result<PreparedSharePhoto> = shareCache.photos
        .write(fileName, mimeType) { output -> output.write(bytes) }
        .map(PreparedShareFile::toSharePhoto)
}

internal fun PreparedShareFile.toSharePhoto(): PreparedSharePhoto =
    PreparedSharePhoto(file = file, displayName = displayName, mimeType = mimeType)

/** The names shared pictures go by: sanitized, grapheme-safe, and bounded like a hike's file. */
internal object ShareFileNames {
    private const val COMMONS_FILE_PREFIX = "File:"
    private const val FALLBACK_STEM = "Hike"

    /** A file-name stem for [title], cut on whole graphemes with room left for a suffix. */
    fun stem(title: String): String {
        val gpxName = GpxExporter.fileName(
            hike = Hike(
                id = HikeId("share"),
                title = title.ifBlank { FALLBACK_STEM },
                distanceMeters = 0.0,
                dateEpochMillis = 0L
            ),
            zoneId = ZoneOffset.UTC
        )
        return gpxName.substringBeforeLast("-1970-01-01.gpx").ifBlank { FALLBACK_STEM }
    }

    /**
     * The stem of a Commons photo's file name, from the `File:` page its credit links to
     * (`File:Thumsee_in_autumn.jpg` gives `Thumsee in autumn`), or `Wikimedia Commons <page>` when
     * the page names no file.
     */
    fun commonsStem(photo: CommonsTrailPhoto): String {
        val title = photo.credit.license.sourceUrl
            .substringAfterLast('/')
            .substringBefore('?')
            .substringBefore('#')
            .let { encoded -> runCatching { URLDecoder.decode(encoded, Charsets.UTF_8) }.getOrNull() }
            ?.takeIf { it.startsWith(COMMONS_FILE_PREFIX, ignoreCase = true) }
            ?.substring(COMMONS_FILE_PREFIX.length)
            ?.substringBeforeLast('.')
            ?.replace('_', ' ')
            ?.trim()
            .orEmpty()
        return stem(title.ifEmpty { "Wikimedia Commons ${photo.pageId}" })
    }
}
