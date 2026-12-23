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
import kotlinx.coroutines.withContext

/**
 * Where Trail Maker keeps the Commons photos *Search This Area* downloads: one directory per
 * drawing, under the cache the Community tab stages its own in, so a directory a killed process
 * left behind is swept with theirs.
 */
interface TrailDraftPhotoStaging {
    suspend fun createDirectory(): File

    /**
     * Deletes [directory] once [pending], a search that may still be writing into it, has stopped,
     * and [save], which may still be copying out of it, has ended by itself. Outlives the screen
     * that asks, which may be going away as it does.
     */
    fun discard(directory: File, pending: Job?, save: Job?)
}

/**
 * [CommunityStagingManager] keeps a directory until it is discarded here, and deletes one a killed
 * process left behind at the next launch: nothing about it is kept with the drawing, so nothing
 * could ever show it again.
 */
@Singleton
internal class CommunityTrailDraftPhotoStaging @Inject constructor(
    private val stagingManager: CommunityStagingManager,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : TrailDraftPhotoStaging {
    override suspend fun createDirectory(): File = withContext(ioDispatcher) {
        stagingManager.createVisitDirectory(DIRECTORY_PREFIX)
    }

    override fun discard(directory: File, pending: Job?, save: Job?) {
        applicationScope.launch {
            pending?.cancelAndJoin()
            save?.join()
            stagingManager.deleteDirectory(directory)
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
    private var save: Job? = null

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

    /** Keeps the files for [save], which copies them into the library, whatever [clear]s meanwhile. */
    fun keepFilesFor(save: Job) {
        this.save = save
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
        directory?.let { staging.discard(it, pending, save) } ?: pending?.cancel()
        directory = null
    }
}

/** What the last photo search in Trail Maker said for itself. */
sealed interface TrailPhotoSearchAnswer {
    data object Found : TrailPhotoSearchAnswer

    data object NoneFound : TrailPhotoSearchAnswer

    data class Unanswered(val outage: PlaceSearchOutage) : TrailPhotoSearchAnswer
}
