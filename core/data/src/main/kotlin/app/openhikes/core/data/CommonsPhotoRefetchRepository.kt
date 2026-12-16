package app.openhikes.core.data

import android.database.SQLException
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.model.CommonsCopy
import app.openhikes.core.model.CommonsPhotoRefetchOutcome
import app.openhikes.core.model.CommonsPhotoRefetchSource
import app.openhikes.core.model.CommonsPictureAnswer
import app.openhikes.core.model.CommonsRefetchHold
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.network.HttpCommonsPhotoRefetch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/**
 * Downloads a saved hike's Wikimedia Commons photo again when this device no longer holds its file,
 * for the photo viewer's Try Again.
 */
interface CommonsPhotoRefetchRepository {
    /**
     * Asks Commons again for [photo]'s picture and saves it under the photo's own row. Never asks
     * about a photo that is no Commons copy (the hiker's own, or a place-only GPX marker).
     */
    suspend fun refetch(photo: HikePhoto): CommonsPhotoRefetchOutcome
}

/**
 * [CommonsPhotoRefetchRepository] over [CommonsPhotoRefetchSource] and [HikePhotoStore].
 *
 * - **One request per photo.** Taps on the same photo while a request is out share it.
 * - **Outlives the viewer.** The request runs in the application scope, so leaving the viewer
 *   only stops waiting for it: a picture that arrives is kept and shows the next time.
 * - **Whole or nothing.** The picture arrives as bytes, is checked to be an image, and is written
 *   with [HikePhotoStore.writeOriginal]'s temporary-file-and-rename, so a partial file is never
 *   shown or kept.
 * - **Attribution unchanged.** Only the file is written. The row, with the author and license the
 *   copy was saved under, is never touched, so the photo is never duplicated.
 * - **A deleted photo stays deleted.** The row is checked before and after the write; a picture
 *   that lands for a photo deleted meanwhile is removed again.
 */
@Singleton
internal class DefaultCommonsPhotoRefetchRepository @Inject constructor(
    private val source: CommonsPhotoRefetchSource,
    private val hikePhotoDao: HikePhotoDao,
    private val photoStore: HikePhotoStore,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : CommonsPhotoRefetchRepository {
    private val inFlight = ConcurrentHashMap<String, Deferred<CommonsPhotoRefetchOutcome>>()

    override suspend fun refetch(photo: HikePhoto): CommonsPhotoRefetchOutcome {
        val copy = CommonsCopy.of(photo) ?: return CommonsPhotoRefetchOutcome.NotACommonsCopy
        val request = inFlight.computeIfAbsent(photo.id) {
            applicationScope.async(start = CoroutineStart.LAZY) {
                try {
                    restore(photo, copy)
                } catch (_: SQLException) {
                    CommonsPhotoRefetchOutcome.NotNow(CommonsRefetchHold.UNANSWERED)
                } finally {
                    inFlight.remove(photo.id)
                }
            }
        }
        request.start()
        return request.await()
    }

    private suspend fun restore(photo: HikePhoto, copy: CommonsCopy): CommonsPhotoRefetchOutcome {
        if (!rowExists(photo)) return CommonsPhotoRefetchOutcome.PhotoRemoved
        if (photoStore.hasOriginalFile(photo)) return CommonsPhotoRefetchOutcome.Restored
        return when (val answer = source.picture(copy)) {
            CommonsPictureAnswer.Refused -> CommonsPhotoRefetchOutcome.GoneFromCommons
            is CommonsPictureAnswer.Unanswered -> CommonsPhotoRefetchOutcome.NotNow(answer.hold)
            is CommonsPictureAnswer.Picture -> save(photo, answer.bytes)
        }
    }

    private suspend fun save(photo: HikePhoto, bytes: ByteArray): CommonsPhotoRefetchOutcome {
        val failed = CommonsPhotoRefetchOutcome.NotNow(CommonsRefetchHold.UNANSWERED)
        return when {
            ImageDataFormat.detectExtension(bytes) == null -> failed
            !rowExists(photo) -> CommonsPhotoRefetchOutcome.PhotoRemoved
            // Written under the row's own file name, which every surface reads it by.
            photoStore.writeOriginal(photo.id, bytes, photo.pathExtension).isFailure -> failed
            !rowExists(photo) -> {
                photoStore.deleteFiles(photo)
                CommonsPhotoRefetchOutcome.PhotoRemoved
            }
            else -> CommonsPhotoRefetchOutcome.Restored
        }
    }

    private suspend fun rowExists(photo: HikePhoto): Boolean = withContext(ioDispatcher) {
        hikePhotoDao.getById(photo.id)?.hikeId == photo.hikeId.value
    }
}

/**
 * Production and launch-aware [CommonsPhotoRefetchSource]: launches under test never reach
 * Wikimedia, and answer as if Commons could not be reached.
 */
@Singleton
internal class LaunchAwareCommonsPhotoRefetchSource @Inject constructor(
    private val httpSource: HttpCommonsPhotoRefetch,
    private val launchConfigHolder: LaunchConfigHolder
) : CommonsPhotoRefetchSource {
    override suspend fun picture(copy: CommonsCopy): CommonsPictureAnswer {
        val config = launchConfigHolder.current.value
        return if (config.isUiTesting || config.communityScenarioName != null) {
            CommonsPictureAnswer.Unanswered(CommonsRefetchHold.UNANSWERED)
        } else {
            httpSource.picture(copy)
        }
    }
}
