package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.SharedHikeAddOutcome
import app.openhikes.core.model.SharedHikeCopies
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.model.SharedHikeLinkSource
import app.openhikes.core.model.SharedHikeLoad
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Hikes other people shared as `openhikes.app` links, opened here to look at and, only when the
 * hiker asks, to add to My Hikes. Nothing is ever saved by opening a link.
 */
interface SharedHikeRepository {
    /** Asks for the hike behind [id]. Every failure is a [SharedHikeLoad], never an exception. */
    suspend fun load(id: SharedHikeLinkId): SharedHikeLoad

    /** The copy of [id]'s hike already in My Hikes, if there is one, as the library changes. */
    fun observeSavedCopy(id: SharedHikeLinkId): Flow<HikeId?>

    /**
     * Adds [hike], opened from [id], to My Hikes. While a copy from this link is there, nothing
     * is written unless [asAnotherCopy] says the hiker asked for one more.
     */
    suspend fun addToMyHikes(
        id: SharedHikeLinkId,
        hike: SharedHike,
        asAnotherCopy: Boolean = false,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): SharedHikeAddOutcome
}

/**
 * The [SharedHikeRepository] the app uses: [SharedHikeLinkSource] for the document, and the
 * library for the copy. A UI test never reaches the site: under one, a link answers as if the
 * site could not be asked.
 */
@Singleton
internal class DefaultSharedHikeRepository @Inject constructor(
    private val source: SharedHikeLinkSource,
    private val hikeRepository: HikeRepository,
    private val launchConfigHolder: LaunchConfigHolder
) : SharedHikeRepository {
    override suspend fun load(id: SharedHikeLinkId): SharedHikeLoad =
        if (launchConfigHolder.current.value.isUiTesting) {
            SharedHikeLoad.Unavailable
        } else {
            source.load(id)
        }

    override fun observeSavedCopy(id: SharedHikeLinkId): Flow<HikeId?> =
        hikeRepository.observeHike(SharedHikeCopies.firstCopyId(id))
            .map { hike -> hike?.id }
            .distinctUntilChanged()

    override suspend fun addToMyHikes(
        id: SharedHikeLinkId,
        hike: SharedHike,
        asAnotherCopy: Boolean,
        zoneId: ZoneId
    ): SharedHikeAddOutcome {
        val date = hike.savedDateEpochMillis(zoneId)
        val firstCopy = SharedHikeCopies.firstCopyId(id)
        // The link's own id first, even for another copy: once the first is deleted, the next
        // one added is the copy a later visit finds.
        val first = hikeRepository.saveSharedHike(hike, firstCopy, date).getOrElse {
            return SharedHikeAddOutcome.Failed
        }
        return when {
            first != null -> SharedHikeAddOutcome.Added(first.id)
            !asAnotherCopy -> SharedHikeAddOutcome.AlreadyInMyHikes(firstCopy)
            else -> hikeRepository.saveSharedHike(hike, HikeId(UUID.randomUUID().toString()), date).fold(
                onSuccess = { another ->
                    another?.let { SharedHikeAddOutcome.Added(it.id) }
                        ?: SharedHikeAddOutcome.Failed
                },
                onFailure = { SharedHikeAddOutcome.Failed }
            )
        }
    }
}
