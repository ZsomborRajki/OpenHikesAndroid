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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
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
    private val consent: CommonsPhotosConsent,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : HikeCommonsPhotoSearch {
    override val isAvailable: Boolean
        get() = launchConfigHolder.current.value.let { !it.isUiTesting || it.seedsHikeCommonsPhotos }

    override suspend fun search(hikeId: HikeId, route: List<RouteCoordinate>, keeps: () -> Boolean): Boolean {
        // Asked before reaching Wikimedia and again as each write commits: the hiker's switch, as
        // stored, is the say. The search must still be active even inside the store's atomic copy.
        val searchContext = currentCoroutineContext()
        val permits: suspend () -> Boolean = {
            searchContext.isActive && keeps() && consent.isGranted() && searchContext.isActive
        }
        if (!permits()) return false
        val lineRevision = withContext(defaultDispatcher) { HikeCommonsPhotos.lineRevision(route) }
        return withContext(ioDispatcher) {
            val directory = stagingManager.createVisitDirectory(STAGING_PREFIX)
            // A photo the hiker deletes after it landed is not copied again from the final answer.
            val handled = HashSet<String>()
            val add: suspend (CommonsTrailPhoto) -> Unit = { photo ->
                if (handled.add(photo.id)) store.addPhoto(hikeId, lineRevision, photo, permits)
            }
            try {
                val found = source.photosAlongRoute(route, directory.absolutePath) { progress ->
                    if (progress is CommonsRouteProgress.Landed) add(progress.photo)
                }
                // A source may return photos without reporting them as they go.
                found.forEach { add(it) }
                if (found.isEmpty()) store.markAnswered(hikeId, lineRevision, permits)
                true
            } catch (_: CommonsRouteUnansweredException) {
                false
            } finally {
                withContext(NonCancellable) { stagingManager.deleteDirectory(directory) }
            }
        }
    }

    private companion object {
        const val STAGING_PREFIX = "hike"
    }
}

/**
 * Whether the hiker's *Add Photos from Wikimedia Commons* switch, as stored, lets a photo land now.
 * Asked as each write commits, so turning the switch off stops what is already on its way.
 */
fun interface CommonsPhotosConsent {
    suspend fun isGranted(): Boolean
}

/**
 * [CommonsPhotosConsent] read from the stored settings. An unreadable store reads as off (see
 * `OpenHikesPreferencesDataSource`), so a failed read never sends or keeps anything.
 */
internal class StoredCommonsPhotosConsent @Inject constructor(
    private val userSettingsRepository: UserSettingsRepository
) : CommonsPhotosConsent {
    override suspend fun isGranted(): Boolean = userSettingsRepository.userSettings.first().commonsPhotosEnabled
}
