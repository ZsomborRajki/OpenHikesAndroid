package app.openhikes.core.data

import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CommonsRouteProgress
import app.openhikes.core.model.CommonsRouteUnansweredException
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.HikeCommonsPhotos
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Asks Wikimedia Commons for photos along a hike that has none and copies each onto it as it
 * lands, so the hike's photo strip and map pins fill in one by one. See [HikeCommonsPhotos] for
 * when a hike is owed the question; the hike's screen decides when to ask and withdraws a question
 * by cancelling it.
 */
interface HikeCommonsPhotoSearch {
    /**
     * Whether this launch may ask Commons at all. An automated test never reaches Wikimedia: it
     * asks only when it opts into seeded photos (`LaunchConfig.seedsHikeCommonsPhotos`).
     */
    val isAvailable: Boolean

    /**
     * Asks along [route], [hikeId]'s line as its screen read it, and keeps each photo found while
     * [keeps] says yes and the hike still holds that line. Returns whether Commons answered:
     * `false` when it could not be asked about the whole line (offline, Data Saver, busy), which
     * leaves the hike owed the question for its next open.
     */
    suspend fun search(hikeId: HikeId, route: List<RouteCoordinate>, keeps: () -> Boolean): Boolean
}

/**
 * [HikeCommonsPhotoSearch] over the app's [CommonsPhotoSource], the one a curated trail preview
 * asks, staging downloads beside the preview's and copying them through [HikeCommonsPhotoStore].
 */
internal class DefaultHikeCommonsPhotoSearch @Inject constructor(
    private val source: CommonsPhotoSource,
    private val store: HikeCommonsPhotoStore,
    private val stagingManager: CommunityStagingManager,
    private val launchConfigHolder: LaunchConfigHolder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : HikeCommonsPhotoSearch {
    override val isAvailable: Boolean
        get() = launchConfigHolder.current.value.let { !it.isUiTesting || it.seedsHikeCommonsPhotos }

    override suspend fun search(hikeId: HikeId, route: List<RouteCoordinate>, keeps: () -> Boolean): Boolean {
        val lineRevision = withContext(defaultDispatcher) { HikeCommonsPhotos.lineRevision(route) }
        val directory = withContext(ioDispatcher) { stagingManager.createVisitDirectory(STAGING_PREFIX) }
        // The Commons pages dealt with so far: a photo is copied once at most, and one the hiker
        // deletes after it landed is not copied again from the final answer.
        val handled = HashSet<String>()
        val add: suspend (CommonsTrailPhoto) -> Unit = { photo ->
            if (keeps() && handled.add(photo.id)) store.addPhoto(hikeId, lineRevision, photo)
        }
        return try {
            val found = source.photosAlongRoute(route, directory.absolutePath) { progress ->
                if (progress is CommonsRouteProgress.Landed) add(progress.photo)
            }
            // Each one again, for a source that reports nothing as it goes.
            found.forEach { add(it) }
            // Asked about whole and none found: an answer too.
            if (found.isEmpty() && keeps()) store.markAnswered(hikeId, lineRevision)
            true
        } catch (_: CommonsRouteUnansweredException) {
            false
        } finally {
            withContext(NonCancellable) { stagingManager.deleteDirectory(directory) }
        }
    }

    private companion object {
        const val STAGING_PREFIX = "hike"
    }
}
