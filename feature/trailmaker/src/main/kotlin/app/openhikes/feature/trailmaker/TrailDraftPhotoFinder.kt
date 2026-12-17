package app.openhikes.feature.trailmaker

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.model.CommonsAreaPhotoAnswer
import app.openhikes.core.model.CommonsAreaPhotoGroup
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TrailDraftFoundPhotos
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Where Trail Maker keeps the Commons photos *Search This Area* downloads: one directory per
 * drawing, under the cache the Community tab stages its own in, so a directory a killed process
 * left behind is swept with theirs.
 */
interface TrailDraftPhotoStaging {
    suspend fun createDirectory(): File

    /**
     * Deletes [directory] once [pending], a search that may still be writing into it, has stopped.
     * Outlives the screen that asks, which may be going away as it does.
     */
    fun discard(directory: File, pending: Job?)
}

/**
 * The directories this process made and has not discarded yet are remembered, so making one also
 * deletes any other a killed process left behind: nothing about them is kept with the drawing, so
 * nothing could ever show them again.
 */
@Singleton
internal class CommunityTrailDraftPhotoStaging @Inject constructor(
    private val stagingManager: CommunityStagingManager,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : TrailDraftPhotoStaging {
    private val lock = Mutex()
    private val live = HashSet<File>()

    override suspend fun createDirectory(): File = withContext(ioDispatcher) {
        lock.withLock {
            stagingManager.deleteVisitDirectories(DIRECTORY_PREFIX, keep = live)
            stagingManager.createVisitDirectory(DIRECTORY_PREFIX).also { live += it }
        }
    }

    override fun discard(directory: File, pending: Job?) {
        applicationScope.launch {
            pending?.cancelAndJoin()
            lock.withLock {
                stagingManager.deleteDirectory(directory)
                live -= directory
            }
        }
    }

    private companion object {
        const val DIRECTORY_PREFIX = "maker"
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface TrailDraftPhotoStagingModule {
    @Binds
    fun bindTrailDraftPhotoStaging(impl: CommunityTrailDraftPhotoStaging): TrailDraftPhotoStaging
}

/**
 * The Wikimedia Commons photos of the areas a Trail Maker drawing searched, with the *Photos* chip
 * on: asked by the same tap of *Search This Area* that asks for places, never by a pan or a timer,
 * through the Commons source the Community tab's map asks (the app's network policy, one request
 * to Wikimedia at a time, and its cooldown).
 *
 * A second tap over another valley adds that valley's photos to the ones already found, each once,
 * keeping the newest [TrailDraftFoundPhotos.MAXIMUM_HELD]. A second tap while one is out is refused.
 * Nothing here is written down with the drawing: see [TrailDraftFoundPhotos].
 */
internal class TrailDraftPhotoFinder(
    private val scope: CoroutineScope,
    private val source: CommonsPhotoSource,
    private val staging: TrailDraftPhotoStaging,
    private val onChanged: () -> Unit
) {
    private var job: Job? = null
    private var directory: File? = null

    /** What the searches found, oldest first. */
    var photos: List<CommonsTrailPhoto> = emptyList()
        private set

    /** [photos] one entry per spot; see [TrailDraftFoundPhotos.spots]. */
    var spots: List<CommonsAreaPhotoGroup> = emptyList()
        private set

    var isSearching: Boolean = false
        private set

    /** What the last search said, or `null` before one and while one is out. */
    var answer: TrailPhotoSearchAnswer? = null
        private set

    /** Whether this launch can ask at all; a chip that could find nothing would be a promise. */
    val isAvailable: Boolean
        get() = source.searchesAreas

    fun photo(photoId: String): CommonsTrailPhoto? = photos.firstOrNull { it.id == photoId }

    fun spotOf(photoId: String): CommonsAreaPhotoGroup? = spots.firstOrNull { spot ->
        spot.photos.any { it.id == photoId }
    }

    fun spot(groupId: String): CommonsAreaPhotoGroup? = spots.firstOrNull { it.id == groupId }

    /** Asks about [area]. Answers whether a request went out: none while one is out. */
    fun search(area: CommunitySearchArea): Boolean {
        if (isSearching || !isAvailable) return false
        isSearching = true
        answer = null
        onChanged()
        job = scope.launch {
            val target = directory ?: staging.createDirectory().also { directory = it }
            val result = try {
                source.areaPhotos(area, target.absolutePath)
            } catch (_: IOException) {
                CommonsAreaPhotoAnswer.Unanswered(PlaceSearchOutage.UNAVAILABLE)
            }
            isSearching = false
            when (result) {
                is CommonsAreaPhotoAnswer.Photos -> {
                    val added = TrailDraftFoundPhotos.unknown(held = photos, found = result.photos)
                    if (added.isNotEmpty()) {
                        photos = TrailDraftFoundPhotos.kept(held = photos, added = added)
                        spots = TrailDraftFoundPhotos.spots(photos)
                    }
                    answer =
                        if (result.photos.isEmpty()) TrailPhotoSearchAnswer.NoneFound else TrailPhotoSearchAnswer.Found
                }
                is CommonsAreaPhotoAnswer.Unanswered -> answer = TrailPhotoSearchAnswer.Unanswered(result.outage)
            }
            onChanged()
        }
        return true
    }

    /** Withdraws a search still out and keeps what was found: on save, and while the drawing is busy. */
    fun cancel() {
        job?.cancel()
        job = null
        isSearching = false
    }

    /**
     * Forgets every photo and deletes their files: the *Photos* chip turned off, the drawing
     * discarded or saved, and the screen gone.
     */
    fun clear() {
        val pending = job
        job = null
        isSearching = false
        answer = null
        photos = emptyList()
        spots = emptyList()
        directory?.let { staging.discard(it, pending) } ?: pending?.cancel()
        directory = null
    }
}

/** What the last photo search in Trail Maker said for itself. */
sealed interface TrailPhotoSearchAnswer {
    data object Found : TrailPhotoSearchAnswer

    data object NoneFound : TrailPhotoSearchAnswer

    data class Unanswered(val outage: PlaceSearchOutage) : TrailPhotoSearchAnswer
}
