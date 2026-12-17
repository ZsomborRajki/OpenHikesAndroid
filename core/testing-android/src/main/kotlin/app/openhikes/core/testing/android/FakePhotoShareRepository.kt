package app.openhikes.core.testing.android

import app.openhikes.core.common.photos.PhotoCreditNotice
import app.openhikes.core.data.PhotoShareRepository
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.testing.TestPhotoCreditWording
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [PhotoShareRepository] fake that copies each picture into a folder of its own under [shareRoot],
 * the way the share cache does, or fails with [failure] when one is set (an [IOException] such as
 * a full disk). A Community photo whose picture is not on the device fails with
 * [FileNotFoundException], as the real repository does. Credits are worded in English.
 */
class FakePhotoShareRepository(private val shareRoot: File) : PhotoShareRepository {
    @Volatile
    var failure: IOException? = null

    /** Every Community photo asked for, in order. */
    val requestedCommonsPhotos: MutableList<CommonsTrailPhoto> = CopyOnWriteArrayList()

    private var shareCount = 0

    override suspend fun prepareCommonsPhoto(photo: CommonsTrailPhoto): Result<PreparedSharePhoto> {
        requestedCommonsPhotos += photo
        val source = photo.localFilePath?.let(::File)?.takeIf(File::isFile)
            ?: return Result.failure(FileNotFoundException("Photo is not on this device"))
        return write("Commons-${photo.pageId}.jpeg", "image/jpeg", source.readBytes())
            .map { prepared -> prepared.copy(creditText = creditText(photo.credit)) }
    }

    override fun creditText(credit: CommonsPhotoCredit): String? =
        PhotoCreditNotice.of(credit, TestPhotoCreditWording)?.text

    override suspend fun prepareImage(
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): Result<PreparedSharePhoto> = write(fileName, mimeType, bytes)

    @Synchronized
    private fun write(fileName: String, mimeType: String, bytes: ByteArray): Result<PreparedSharePhoto> {
        failure?.let { return Result.failure(it) }
        shareCount += 1
        val target = File(File(shareRoot, "share-$shareCount"), fileName)
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
        return Result.success(PreparedSharePhoto(file = target, displayName = fileName, mimeType = mimeType))
    }
}
