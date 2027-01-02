package app.openhikes.core.data

import android.content.Context
import android.database.SQLException
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.HikeTitleWords
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.links.HikeLinkDocument
import app.openhikes.core.common.links.HikeLinkSource
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.database.dao.HikeLinkDao
import app.openhikes.core.database.entity.HikeLinkEntity
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLinkAnswer
import app.openhikes.core.model.HikeLinkKey
import app.openhikes.core.model.HikeLinkPublisher
import app.openhikes.core.model.TrailPlaceOrder
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailWalkEndReason
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.security.SecureRandom
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Why a hike could not be shared by link, or its links could not all be stopped yet. */
enum class HikeLinkFailure {
    OFFLINE,
    DATA_SAVER,

    /** The site has taken as much from this network as it does in a minute. */
    BUSY,

    /** The hike has no line a link could show. */
    NOTHING_TO_SHARE,
    UNAVAILABLE
}

/** What asking to share a hike by link came to. */
sealed interface HikeLinkShare {
    data class Shared(val url: String, val title: String) : HikeLinkShare

    data class Failed(val failure: HikeLinkFailure) : HikeLinkShare
}

/** The `openhikes.app` links this device shared its hikes by. */
interface HikeLinkRepository {
    /** Pending removals outlive the local hike, including across launches. */
    val pendingStops: Flow<Boolean>

    /** Whether [hikeId] has a link that was handed out and is not stopped yet. */
    fun observeHasLinks(hikeId: HikeId): Flow<Boolean>

    /**
     * A link to [hikeId] as it is now: the one it already has when the hike has not changed since
     * and the site still has it, or a new one. It is finished even if the caller goes away.
     *
     * @param placeName The name a place is shown by on the hike's screen, in the hiker's language.
     */
    suspend fun share(hikeId: HikeId, placeName: (TrailPoint) -> String): HikeLinkShare

    /**
     * Stops every link of [hikeId]. `null` once they are all stopped; otherwise why some are not
     * yet, and those are stopped at a later return to the foreground without being asked again.
     */
    suspend fun stop(hikeId: HikeId): HikeLinkFailure?

    /** Stops the links of [hikeId], which was just deleted, in the background. */
    fun onHikeDeleted(hikeId: HikeId): Job

    /**
     * Stops what is still to be stopped, at each return to the foreground.
     *
     * @return The job doing it, for a test to wait on.
     */
    fun onAppForegrounded(): Job = retryPendingStops()

    /** Retries the same pending removals when the hiker asks from My Hikes. */
    fun retryPendingStops(): Job
}

/**
 * The links in the device-local database, and the site's answers about them.
 *
 * ## No link this device cannot stop
 *
 * A link's key is written down before its hike is sent, and forgotten only once the site says the
 * link is stopped, or when the hike never left the phone ([HikeLinkAnswer.sentNothing]). So
 * whatever happens between, a process that ended or an answer that was lost, the key is still here
 * to stop it with.
 *
 * ## A save that did not succeed is stopped
 *
 * A save with no answer may have landed all the same. The hiker was told the hike was not shared,
 * so the link is stopped, now or at the next return to the foreground, and the next *Share Link*
 * makes a new one. The site never fills a stopped link again, so it does not matter whether the
 * save or the stop reaches it first.
 *
 * ## A deleted hike takes its links with it
 *
 * They are marked to be stopped once the deletion landed. A process that ended between the two
 * leaves links of a hike the library no longer has, so the first pass of each launch stops those
 * as well: with the hike gone, no screen is left to stop them from. Only the first, because a
 * restore under way later could show a library that is not whole.
 *
 * On a launch whose library could not be opened ([LibraryStorage]) nothing is shared, stopped, or
 * taken for deleted: the hikes and the links there are a stand-in's.
 */
@Singleton
@Suppress("LongParameterList")
internal class DefaultHikeLinkRepository(
    private val publisher: HikeLinkPublisher,
    private val linkDao: HikeLinkDao,
    private val hikes: HikeRepository,
    private val titleWords: HikeTitleWords,
    private val clock: OpenHikesClock,
    private val applicationScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val libraryStorage: LibraryStorage
) : HikeLinkRepository {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        publisher: HikeLinkPublisher,
        linkDao: HikeLinkDao,
        hikes: OfflineFirstHikeRepository,
        clock: OpenHikesClock,
        @ApplicationScope applicationScope: CoroutineScope,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
        libraryStorage: LibraryStorage
    ) : this(
        publisher,
        linkDao,
        hikes as HikeRepository,
        AndroidHikeTitleWords(context),
        clock,
        applicationScope,
        ioDispatcher,
        defaultDispatcher,
        libraryStorage
    )

    private val random = SecureRandom()

    /** One save or stop at a time, so a stop asked for during a save finds its link. */
    private val turn = Mutex()
    private var hasLookedForOrphans = false

    override val pendingStops: Flow<Boolean> = linkDao.observePendingStops().catch { failure ->
        if (failure is SQLException || failure is IllegalStateException) emit(false) else throw failure
    }

    override fun observeHasLinks(hikeId: HikeId): Flow<Boolean> =
        linkDao.observeHasLinks(hikeId.value).catch { failure ->
            if (failure is SQLException || failure is IllegalStateException) emit(false) else throw failure
        }

    override suspend fun share(hikeId: HikeId, placeName: (TrailPoint) -> String): HikeLinkShare =
        applicationScope.async {
            if (!libraryStorage.isDurable()) return@async HikeLinkShare.Failed(HikeLinkFailure.UNAVAILABLE)
            turn.withLock { storage { shareInTurn(hikeId, placeName) } }
                ?: HikeLinkShare.Failed(HikeLinkFailure.UNAVAILABLE)
        }.await()

    private suspend fun shareInTurn(hikeId: HikeId, placeName: (TrailPoint) -> String): HikeLinkShare {
        val source = withContext(defaultDispatcher) { sourceOf(hikeId, placeName) }
        val document = source?.let { withContext(defaultDispatcher) { HikeLinkDocument.of(it) } }
        return when {
            source == null -> HikeLinkShare.Failed(HikeLinkFailure.UNAVAILABLE)

            document == null -> HikeLinkShare.Failed(HikeLinkFailure.NOTHING_TO_SHARE)

            else ->
                linkDao.getByHikeId(hikeId.value)
                    .filter { it.isConfirmed && !it.isStopping && it.digest == document.digest }
                    .firstNotNullOfOrNull { shareAgain(it, source.title, document) }
                    ?: shareNew(hikeId, source, document)
        }
    }

    /**
     * What handing out [link] again came to, or `null` when the site no longer has it. The hike is
     * saved again rather than looked up: the site answers whether this very link is there.
     */
    private suspend fun shareAgain(link: HikeLinkEntity, title: String, document: HikeLinkDocument): HikeLinkShare? {
        val key = HikeLinkKey.parse(link.linkKey) ?: return null
        return when (val answer = publisher.publish(key, document.bytes)) {
            HikeLinkAnswer.DONE -> published(link, key, title)

            HikeLinkAnswer.GONE, HikeLinkAnswer.REFUSED -> {
                stopAfterPublish(link, answer)
                // Either the save or its cleanup could outlast the hike. A missing source stops
                // the search here, before another key can put a deleted route back online.
                if (hikes.shareableHike(HikeId(link.hikeId)) == null) {
                    HikeLinkShare.Failed(HikeLinkFailure.UNAVAILABLE)
                } else {
                    null
                }
            }

            else -> HikeLinkShare.Failed(failureOf(answer))
        }
    }

    private suspend fun shareNew(hikeId: HikeId, source: HikeLinkSource, document: HikeLinkDocument): HikeLinkShare {
        val key = HikeLinkKey.make(random)
        val link = HikeLinkEntity(
            linkKey = key.value,
            hikeId = hikeId.value,
            digest = document.digest,
            createdAtEpochMillis = clock.nowEpochMillis()
        )
        linkDao.insert(link)
        val answer = publisher.publish(key, document.bytes)
        if (answer == HikeLinkAnswer.DONE) return published(link, key, source.title)
        // The key is a moment old and was never sent, so there is no link for it to stop.
        if (answer.sentNothing) linkDao.forget(link.linkKey) else stopAfterPublish(link, answer)
        return HikeLinkShare.Failed(failureOf(answer))
    }

    /** A save can itself confirm that the link is permanently gone, without a second request. */
    private suspend fun stopAfterPublish(link: HikeLinkEntity, answer: HikeLinkAnswer) {
        if (answer == HikeLinkAnswer.GONE) {
            linkDao.forget(link.linkKey)
        } else {
            linkDao.markStopping(link.linkKey)
            stopInTurn(link)
        }
    }

    private suspend fun published(link: HikeLinkEntity, key: HikeLinkKey, title: String): HikeLinkShare {
        // The hike may have been deleted while the site was answering, even for an existing link.
        if (hikes.shareableHike(HikeId(link.hikeId)) == null) {
            stopAfterPublish(link, HikeLinkAnswer.DONE)
            return HikeLinkShare.Failed(HikeLinkFailure.UNAVAILABLE)
        }
        if (!link.isConfirmed) linkDao.confirm(link.linkKey)
        return HikeLinkShare.Shared(key.linkId.url, title)
    }

    private suspend fun sourceOf(hikeId: HikeId, placeName: (TrailPoint) -> String): HikeLinkSource? {
        val hike = hikes.shareableHike(hikeId) ?: return null
        val walks = hikes.observeWalks(hikeId).first()
        return HikeLinkSource(
            title = hike.displayTitle.ifBlank(titleWords::importedHike),
            dateEpochMillis = hike.dateEpochMillis,
            zoneId = ZoneId.systemDefault(),
            recorded = walks.any { it.endReason == TrailWalkEndReason.RECORDED },
            tintHex = hike.tintHex,
            route = hike.route,
            distanceMeters = hike.distanceMeters,
            places = TrailPlaceOrder.ordered(hike.places, hike.route).map { it.place to placeName(it.place) },
            untitled = titleWords.importedHike()
        )
    }

    override suspend fun stop(hikeId: HikeId): HikeLinkFailure? = applicationScope.async {
        if (!libraryStorage.isDurable()) return@async HikeLinkFailure.UNAVAILABLE
        turn.withLock {
            val answer = storage {
                linkDao.markHikeStopping(hikeId.value)
                stopAll(linkDao.getByHikeId(hikeId.value))
            } ?: HikeLinkAnswer.UNAVAILABLE
            failureOf(answer).takeIf { answer != HikeLinkAnswer.DONE }
        }
    }.await()

    override fun onHikeDeleted(hikeId: HikeId): Job = applicationScope.launch { stop(hikeId) }

    override fun retryPendingStops(): Job = applicationScope.launch {
        if (!libraryStorage.isDurable()) return@launch
        turn.withLock {
            storage {
                // A link neither confirmed nor stopping was being saved when the process ended.
                val links = linkDao.getAll()
                val orphans = if (hasLookedForOrphans) emptySet() else hikesGone(links)
                hasLookedForOrphans = true
                stopAll(links.filter { it.isStopping || !it.isConfirmed || it.hikeId in orphans })
            }
        }
    }

    private suspend fun hikesGone(links: List<HikeLinkEntity>): Set<String> =
        links.map { it.hikeId }.distinct().filter { hikes.observeHike(HikeId(it)).first() == null }.toSet()

    /** A refused key stays pending but only a connection, policy or service failure pauses the batch. */
    private suspend fun stopAll(links: List<HikeLinkEntity>): HikeLinkAnswer {
        links.forEach { linkDao.markStopping(it.linkKey) }
        var result = HikeLinkAnswer.DONE
        for (link in links) {
            when (val answer = stopInTurn(link)) {
                HikeLinkAnswer.DONE -> Unit
                HikeLinkAnswer.REFUSED -> result = answer
                else -> return answer
            }
        }
        return result
    }

    /** Asks the site to stop [link], and forgets its key once it has. */
    private suspend fun stopInTurn(link: HikeLinkEntity): HikeLinkAnswer {
        val key = HikeLinkKey.parse(link.linkKey)
        val answer = if (key == null) HikeLinkAnswer.DONE else publisher.stop(key)
        if (answer != HikeLinkAnswer.DONE && answer != HikeLinkAnswer.GONE) return answer
        linkDao.forget(link.linkKey)
        return HikeLinkAnswer.DONE
    }

    /** Runs a call that needs the databases, answering `null` when they could not be used. */
    private suspend fun <T> storage(block: suspend () -> T): T? = withContext(ioDispatcher) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SQLException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }
}

private suspend fun HikeRepository.shareableHike(hikeId: HikeId): Hike? =
    observeHike(hikeId).first()?.takeIf { !it.isRecording }

private fun failureOf(answer: HikeLinkAnswer): HikeLinkFailure = when (answer) {
    HikeLinkAnswer.OFFLINE -> HikeLinkFailure.OFFLINE
    HikeLinkAnswer.DATA_SAVER -> HikeLinkFailure.DATA_SAVER
    HikeLinkAnswer.BUSY -> HikeLinkFailure.BUSY
    else -> HikeLinkFailure.UNAVAILABLE
}
