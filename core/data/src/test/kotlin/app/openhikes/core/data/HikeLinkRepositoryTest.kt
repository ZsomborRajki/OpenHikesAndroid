package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.common.links.SharedHikeDocumentRead
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.entity.HikeLinkEntity
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLinkAnswer
import app.openhikes.core.model.HikeLinkKey
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.FakeHikeLinkPublisher
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeRepository
import com.google.common.truth.Truth.assertThat
import java.security.SecureRandom
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A hike's links, against a site that keeps the real one's rules and never the site itself. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikeLinkRepositoryTest {
    private lateinit var localDb: OpenHikesLocalDatabase
    private val applicationJob = SupervisorJob()
    private val site = FakeHikeLinkPublisher()
    private val place = TrailPoint(id = "p", hikeId = HIKE_ID, coordinate = GeoCoordinate(47.71, 12.81), name = "")
    private val hike = Hike(
        id = HIKE_ID,
        title = "Thumsee Loop",
        distanceMeters = 2_000.0,
        dateEpochMillis = 1_781_251_200_000L,
        route = listOf(RouteCoordinate(47.70, 12.80), RouteCoordinate(47.71, 12.81), RouteCoordinate(47.72, 12.82)),
        places = listOf(place)
    )
    private val library = FakeHikeRepository(listOf(hike))
    private val links get() = localDb.hikeLinkDao()

    @Before
    fun setUp() {
        localDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            OpenHikesLocalDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        applicationJob.cancel()
        localDb.close()
    }

    @Test
    fun aSharedHikeOpensAsItIsNow() = runTest {
        val shared = repository().shared()

        val id = checkNotNull(SharedHikeLinkId.fromLink(shared.url))
        assertThat(shared.title).isEqualTo("Thumsee Loop")
        val read = SharedHikeDocument.read(site.open.getValue(id)) as SharedHikeDocumentRead.Read
        assertThat(read.hike.title).isEqualTo("Thumsee Loop")
        assertThat(read.hike.places.map { it.name }).containsExactly("Named")
        assertThat(repository().observeHasLinks(HIKE_ID).first()).isTrue()
        assertThat(links.getAll().single().isConfirmed).isTrue()
    }

    @Test
    fun anUnchangedHikeIsGivenTheLinkItHasAndAChangedOneANewLink() = runTest {
        val repository = repository()
        val first = repository.shared()

        assertThat(repository.shared().url).isEqualTo(first.url)
        assertThat(links.getAll()).hasSize(1)

        library.renameHike(HIKE_ID, "Another Name").getOrThrow()
        assertThat(repository.shared().url).isNotEqualTo(first.url)
        // The first link was sent to someone, and still shows the hike as it was then.
        assertThat(site.open).hasSize(2)
    }

    @Test
    fun aLinkTheOwnerTookDownIsNeverHandedOutAgain() = runTest {
        val repository = repository()
        val first = repository.shared()
        site.takeDown(checkNotNull(SharedHikeLinkId.fromLink(first.url)))

        assertThat(repository.shared().url).isNotEqualTo(first.url)
        assertThat(links.getAll()).hasSize(1)
        // The rejected save already confirmed removal. Only the three saves reached the site.
        assertThat(site.requestCount).isEqualTo(3)
    }

    @Test
    fun stoppingStopsEveryLinkOfTheHikeAndForgetsItsKeys() = runTest {
        val repository = repository()
        repository.shared()
        library.renameHike(HIKE_ID, "Another Name").getOrThrow()
        repository.shared()

        assertThat(repository.stop(HIKE_ID)).isNull()

        assertThat(site.open).isEmpty()
        assertThat(links.getAll()).isEmpty()
        assertThat(repository.observeHasLinks(HIKE_ID).first()).isFalse()
    }

    @Test
    fun aGoneVersionCompletesItsStopAndDoesNotBlockTheOlderVersion() = runTest {
        val repository = repository()
        savedLink(HIKE_ID)
        val gone = savedLink(HIKE_ID, createdAt = 1L)
        site.takeDown(gone.linkId)

        assertThat(repository.stop(HIKE_ID)).isNull()
        assertThat(site.open).isEmpty()
        assertThat(links.getAll()).isEmpty()
        val requests = site.requestCount
        repository.onAppForegrounded().join()
        assertThat(site.requestCount).isEqualTo(requests)
    }

    @Test
    fun aRefusedKeyStaysPendingWithoutBlockingOtherVersionsOrOtherHikes() = runTest {
        val repository = repository()
        savedLink(HIKE_ID)
        val refused = savedLink(HIKE_ID, createdAt = 2L)
        site.stopFailures = mapOf(refused.linkId to HikeLinkAnswer.REFUSED)

        assertThat(repository.stop(HIKE_ID)).isEqualTo(HikeLinkFailure.UNAVAILABLE)
        assertThat(site.open.keys).containsExactly(refused.linkId)
        assertThat(links.getAll().single().isStopping).isTrue()

        savedLink(HikeId("deleted"))
        val gone = savedLink(HikeId("deleted"), createdAt = 1L)
        site.takeDown(gone.linkId)
        repository.onAppForegrounded().join()
        assertThat(site.open.keys).containsExactly(refused.linkId)
        assertThat(links.getAll().single().linkKey).isEqualTo(refused.value)

        site.stopFailures = emptyMap()
        repository.onAppForegrounded().join()
        assertThat(links.getAll()).isEmpty()
        assertThat(site.open).isEmpty()
    }

    @Test
    fun aServiceOrNetworkFailurePausesTheBatchAndReportsWhatHeldItBack() = runTest {
        val repository = repository()
        savedLink(HIKE_ID)
        val paused = savedLink(HIKE_ID, createdAt = 1L)
        val refused = savedLink(HIKE_ID, createdAt = 2L)
        val failures = mapOf(
            HikeLinkAnswer.OFFLINE to HikeLinkFailure.OFFLINE,
            HikeLinkAnswer.DATA_SAVER to HikeLinkFailure.DATA_SAVER,
            HikeLinkAnswer.BUSY to HikeLinkFailure.BUSY,
            HikeLinkAnswer.UNAVAILABLE to HikeLinkFailure.UNAVAILABLE
        )
        for ((answer, failure) in failures) {
            site.stopFailures = mapOf(refused.linkId to HikeLinkAnswer.REFUSED, paused.linkId to answer)
            val before = site.requestCount
            assertThat(repository.stop(HIKE_ID)).isEqualTo(failure)
            assertThat(site.requestCount - before).isEqualTo(2)
            assertThat(links.getAll().count { it.isStopping }).isEqualTo(3)
        }

        site.stopFailures = emptyMap()
        repository.onAppForegrounded().join()
        assertThat(site.open).isEmpty()
        assertThat(links.getAll()).isEmpty()
    }

    @Test
    fun deletingOfflineLeavesBothVersionsPendingUntilARetryReachesTheSite() = runTest {
        val original = repository()
        original.shared()
        library.renameHike(HIKE_ID, "Edited").getOrThrow()
        original.shared()
        site.refusal = HikeLinkAnswer.OFFLINE
        val deleting = LinkAwareHikeRepository(library, original)
        assertThat(original.pendingStops.first()).isFalse()

        deleting.deleteHike(HIKE_ID).getOrThrow()
        applicationJob.children.toList().forEach { it.join() }
        assertThat(library.observeHike(HIKE_ID).first()).isNull()
        assertThat(site.open).hasSize(2)
        assertThat(original.pendingStops.first()).isTrue()

        val reopened = repository()
        reopened.onAppForegrounded().join()
        assertThat(reopened.pendingStops.first()).isTrue()
        site.refusal = null
        reopened.retryPendingStops().join()
        assertThat(site.open).isEmpty()
        assertThat(links.getAll()).isEmpty()
        assertThat(reopened.pendingStops.first()).isFalse()
    }

    @Test
    fun aStopThatCouldNotReachTheSiteIsMadeAtTheNextReturn() = runTest {
        val repository = repository()
        repository.shared()
        site.refusal = HikeLinkAnswer.OFFLINE

        assertThat(repository.stop(HIKE_ID)).isEqualTo(HikeLinkFailure.OFFLINE)
        assertThat(repository.observeHasLinks(HIKE_ID).first()).isTrue()
        repository.onAppForegrounded().join()
        assertThat(site.open).hasSize(1)

        site.refusal = null
        repository.onAppForegrounded().join()
        assertThat(site.open).isEmpty()
        assertThat(links.getAll()).isEmpty()
    }

    @Test
    fun aLinkBeingStoppedIsNotHandedOutAgain() = runTest {
        val repository = repository()
        val first = repository.shared()
        site.refusal = HikeLinkAnswer.UNAVAILABLE
        repository.stop(HIKE_ID)
        site.refusal = null

        assertThat(repository.shared().url).isNotEqualTo(first.url)
    }

    @Test
    fun aSaveWhoseAnswerWasLostIsStoppedLater() = runTest {
        val repository = repository()
        site.refusal = HikeLinkAnswer.UNAVAILABLE
        site.landsAnyway = true

        assertThat(repository.share(HIKE_ID) { "Named" })
            .isEqualTo(HikeLinkShare.Failed(HikeLinkFailure.UNAVAILABLE))
        assertThat(site.open).hasSize(1)
        // Never handed out, so there is nothing for the hiker to stop.
        assertThat(repository.observeHasLinks(HIKE_ID).first()).isFalse()

        site.refusal = null
        repository.onAppForegrounded().join()
        assertThat(site.open).isEmpty()
        assertThat(links.getAll()).isEmpty()
    }

    @Test
    fun aNewLinkThatWasNeverSentLeavesNothingToStop() = runTest {
        val repository = repository()
        for (heldBack in listOf(HikeLinkAnswer.OFFLINE, HikeLinkAnswer.DATA_SAVER)) {
            site.refusal = heldBack
            val before = site.requestCount

            repository.share(HIKE_ID) { "Named" }

            assertThat(links.getAll()).isEmpty()
            assertThat(repository.pendingStops.first()).isFalse()
            // The save alone: a stop would have been held back as well.
            assertThat(site.requestCount - before).isEqualTo(1)
        }
    }

    @Test
    fun aNewLinkThatMayHaveBeenSavedIsStillToBeStopped() = runTest {
        val repository = repository()
        for (unsure in listOf(HikeLinkAnswer.UNAVAILABLE, HikeLinkAnswer.BUSY, HikeLinkAnswer.REFUSED)) {
            site.refusal = unsure

            repository.share(HIKE_ID) { "Named" }

            assertThat(links.getAll().single().isStopping).isTrue()
            assertThat(repository.pendingStops.first()).isTrue()
            site.refusal = null
            repository.onAppForegrounded().join()
            assertThat(links.getAll()).isEmpty()
        }
    }

    @Test
    fun aLinkHandedOutBeforeIsKeptWhenSharingItAgainIsHeldBack() = runTest {
        val repository = repository()
        val first = repository.shared()
        for (heldBack in listOf(HikeLinkAnswer.OFFLINE, HikeLinkAnswer.DATA_SAVER)) {
            site.refusal = heldBack
            repository.share(HIKE_ID) { "Named" }
            assertThat(repository.observeHasLinks(HIKE_ID).first()).isTrue()
            assertThat(repository.pendingStops.first()).isFalse()
        }

        site.refusal = null
        assertThat(repository.shared().url).isEqualTo(first.url)
    }

    @Test
    fun aKeyAnEarlierVersionKeptForALinkNeverSentGoesWithTheFirstConnection() = runTest {
        // Nothing in its row tells it from a link that may be online, so the site is asked.
        links.insert(
            HikeLinkEntity(
                linkKey = HikeLinkKey.make(SecureRandom()).value,
                hikeId = HIKE_ID.value,
                digest = "",
                createdAtEpochMillis = 0L,
                isStopping = true
            )
        )
        val repository = repository()
        site.refusal = HikeLinkAnswer.OFFLINE
        repository.onAppForegrounded().join()
        assertThat(repository.pendingStops.first()).isTrue()

        site.refusal = null
        repository.onAppForegrounded().join()
        assertThat(repository.pendingStops.first()).isFalse()
        assertThat(links.getAll()).isEmpty()
    }

    @Test
    fun whatHeldAShareBackIsSaid() = runTest {
        val repository = repository()
        val failures = mapOf(
            HikeLinkAnswer.OFFLINE to HikeLinkFailure.OFFLINE,
            HikeLinkAnswer.DATA_SAVER to HikeLinkFailure.DATA_SAVER,
            HikeLinkAnswer.BUSY to HikeLinkFailure.BUSY,
            HikeLinkAnswer.REFUSED to HikeLinkFailure.UNAVAILABLE
        )
        for ((answer, failure) in failures) {
            site.refusal = answer
            assertThat(repository.share(HIKE_ID) { "" }).isEqualTo(HikeLinkShare.Failed(failure))
        }
    }

    @Test
    fun aHikeWithNoLineIsNotSent() = runTest {
        val bare = FakeHikeRepository(listOf(hike.copy(route = emptyList())))

        assertThat(repository(hikes = bare).share(HIKE_ID) { "" })
            .isEqualTo(HikeLinkShare.Failed(HikeLinkFailure.NOTHING_TO_SHARE))
        assertThat(site.requestCount).isEqualTo(0)
    }

    @Test
    fun deletingAHikeStopsItsLinks() = runTest {
        val repository = repository()
        repository.shared()
        val deleting = LinkAwareHikeRepository(library, repository)

        library.nextDeleteFailure = IllegalStateException("disk")
        assertThat(deleting.deleteHike(HIKE_ID).isFailure).isTrue()
        assertThat(site.open).hasSize(1)

        assertThat(deleting.deleteHike(HIKE_ID).isSuccess).isTrue()
        applicationJob.children.toList().forEach { it.join() }
        assertThat(site.open).isEmpty()
    }

    @Test
    fun aHikeDeletedWhileItsLinkIsMadeLeavesNoLink() = runTest {
        deleteDuringShare(repository())
    }

    @Test
    fun aHikeDeletedWhileItsLinkIsReusedLeavesNoLink() = runTest {
        val repository = repository()
        val first = repository.shared()
        deleteDuringShare(repository)
        assertThat(site.stopped).containsExactly(SharedHikeLinkId.fromLink(first.url))
    }

    @Test
    fun aLinkGoneDuringReuseDoesNotCauseAnotherUploadAfterDeletion() = runTest {
        val repository = repository()
        val id = checkNotNull(SharedHikeLinkId.fromLink(repository.shared().url))
        site.takeDown(id)

        deleteDuringShare(repository)

        // The first save and the refused reuse only. The site already confirmed removal.
        assertThat(site.requestCount).isEqualTo(2)
        assertThat(site.stopped).containsExactly(id)
    }

    @Test
    fun aRefusedReuseCannotSendADeletedHikeUnderANewKey() = runTest {
        val repository = repository()
        repository.shared()
        val gate = CompletableDeferred<Unit>()
        site.gate = gate
        val share = async { repository.share(HIKE_ID) { "Named" } }
        site.awaitHeldSave()
        LinkAwareHikeRepository(library, repository).deleteHike(HIKE_ID).getOrThrow()
        site.refusal = HikeLinkAnswer.REFUSED
        gate.complete(Unit)

        assertThat(share.await()).isEqualTo(HikeLinkShare.Failed(HikeLinkFailure.UNAVAILABLE))
        applicationJob.children.toList().forEach { it.join() }
        // Every failed attempt still owns its key until removal can be confirmed.
        assertThat(links.getAll().single().isStopping).isTrue()
        site.refusal = null
        repository.retryPendingStops().join()
        assertThat(site.stopped).hasSize(1)
        assertThat(site.open).isEmpty()
        assertThat(links.getAll()).isEmpty()
    }

    private suspend fun TestScope.deleteDuringShare(repository: HikeLinkRepository) {
        val gate = CompletableDeferred<Unit>()
        site.gate = gate
        val share = async { repository.share(HIKE_ID) { "Named" } }
        site.awaitHeldSave()

        LinkAwareHikeRepository(library, repository).deleteHike(HIKE_ID).getOrThrow()
        gate.complete(Unit)

        assertThat(share.await()).isEqualTo(HikeLinkShare.Failed(HikeLinkFailure.UNAVAILABLE))
        applicationJob.children.toList().forEach { it.join() }
        assertThat(site.open).isEmpty()
        assertThat(links.getAll()).isEmpty()
    }

    @Test
    fun aLinkIsKeptWhenTheScreenGoesAwayWhileItIsMade() = runTest {
        val repository = repository()
        val gate = CompletableDeferred<Unit>()
        site.gate = gate
        val screen = launch { repository.share(HIKE_ID) { "" } }
        site.awaitHeldSave()
        // Its key is written down before the hike is sent.
        assertThat(links.getAll().single().isConfirmed).isFalse()

        screen.cancelAndJoin()
        gate.complete(Unit)
        applicationJob.children.toList().forEach { it.join() }

        assertThat(links.getAll().single().isConfirmed).isTrue()
        assertThat(site.open).hasSize(1)
    }

    @Test
    fun theFirstReturnOfALaunchStopsLinksOfHikesThatAreGone() = runTest {
        val orphan = savedLink(HikeId("gone"))
        val kept = savedLink(HIKE_ID)
        val repository = repository()

        repository.onAppForegrounded().join()
        assertThat(site.open.keys).containsExactly(kept.linkId)
        assertThat(site.stopped).containsExactly(orphan.linkId)

        val later = savedLink(HikeId("being-restored"))
        repository.onAppForegrounded().join()
        assertThat(site.open.keys).containsExactly(kept.linkId, later.linkId)
    }

    @Test
    fun aLaunchOnTemporaryStorageSharesAndStopsNothing() = runTest {
        savedLink(HikeId("on-disk"))
        val before = site.requestCount
        val repository = repository(LibraryStorage { LibraryStorageState.TEMPORARY })

        repository.onAppForegrounded().join()

        assertThat(repository.share(HIKE_ID) { "" }).isEqualTo(HikeLinkShare.Failed(HikeLinkFailure.UNAVAILABLE))
        assertThat(repository.stop(HIKE_ID)).isEqualTo(HikeLinkFailure.UNAVAILABLE)
        assertThat(site.requestCount).isEqualTo(before)
        assertThat(links.getAll()).hasSize(1)
    }

    private suspend fun HikeLinkRepository.shared(): HikeLinkShare.Shared =
        share(HIKE_ID) { "Named" } as HikeLinkShare.Shared

    private suspend fun savedLink(hikeId: HikeId, createdAt: Long = 0L): HikeLinkKey {
        val key = HikeLinkKey.make(SecureRandom())
        links.insert(
            HikeLinkEntity(key.value, hikeId.value, digest = "", createdAtEpochMillis = createdAt, isConfirmed = true)
        )
        site.publish(key, ByteArray(0))
        return key
    }

    private fun TestScope.repository(
        libraryStorage: LibraryStorage = LibraryStorage.Durable,
        hikes: HikeRepository = library
    ): HikeLinkRepository {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return DefaultHikeLinkRepository(
            publisher = site,
            linkDao = links,
            hikes = hikes,
            titleWords = EnglishHikeTitleWords,
            clock = TestClock(),
            applicationScope = CoroutineScope(applicationJob + dispatcher),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            libraryStorage = libraryStorage
        )
    }

    private companion object {
        val HIKE_ID = HikeId("h1")
    }
}
