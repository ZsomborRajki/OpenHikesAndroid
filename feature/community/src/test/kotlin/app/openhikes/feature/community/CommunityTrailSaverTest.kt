package app.openhikes.feature.community

import app.openhikes.core.model.CommunityListing
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.android.FakeHikeLandings
import app.openhikes.core.testing.android.FakeHikeRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommunityTrailSaverTest {
    private val listing = CommunityTestFixtures.almbachklammTrail().toListing()
    private val otherListing = CommunityTestFixtures.gruensteinTrail().toListing()
    private val repository = FakeHikeRepository()
    private val landings = FakeHikeLandings()

    @Test
    fun aTrailBeingSavedIsNotSavedTwiceAndOneAlreadySavedIsRecognized() = runTest {
        val saver = createSaver()
        val gate = CompletableDeferred<Unit>()
        repository.communityImportGate = gate

        val save = checkNotNull(saver.save(listing))
        advanceUntilIdle()
        assertThat(saver.isSaving(listing.id).first()).isTrue()
        assertThat(saver.isSaving(otherListing.id).first()).isFalse()
        assertThat(saver.save(listing)).isNull()

        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(saver.isSaving(listing.id).first()).isFalse()
        val savedId = save.await().getOrThrow().hikeId

        val again = checkNotNull(saver.save(listing))
        advanceUntilIdle()
        assertThat(again.await().getOrThrow().hikeId).isEqualTo(savedId)
        assertThat(repository.hikes.first().map { it.id }).containsExactly(savedId)
    }

    @Test
    fun howASaveEndedIsSaidOnce() = runTest {
        val saver = createSaver()
        val save = checkNotNull(saver.save(listing))
        advanceUntilIdle()

        saver.sayElsewhere(save)
        saver.sayElsewhere(save)
        advanceUntilIdle()

        assertThat(landings.landed.map { it.displayTitle }).containsExactly(listing.title)
        assertThat(save.markSeen()).isFalse()
    }

    @Test
    fun anErrorTheLibraryThrowsIsAFailureLikeOneItAnswers() = runTest {
        val saver = createSaver()
        repository.communityImportGate = CompletableDeferred<Unit>().apply {
            completeExceptionally(IOException("disk full"))
        }
        saver.sayElsewhere(checkNotNull(saver.save(listing)))
        advanceUntilIdle()
        repository.communityImportGate = null
        repository.nextCommunityImportFailure = IOException("disk full")
        saver.sayElsewhere(checkNotNull(saver.save(otherListing)))
        advanceUntilIdle()

        val failures = saver.failures.value
        assertThat(failures.map { it.title }).containsExactly(listing.title, otherListing.title).inOrder()
        assertThat(saver.isSaving(listing.id).first()).isFalse()

        saver.onFailureDismissed(failures.first().token)
        assertThat(saver.failures.value.map { it.title }).containsExactly(otherListing.title)
    }

    private fun TestScope.createSaver() = CommunityTrailSaver(
        hikeRepository = repository,
        landings = landings,
        applicationScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
    )

    private fun CommunityTrailSaver.save(listing: CommunityListing) =
        save(listing.id, listing.title, photoSearch = null) {
            CommunityTrailToSave(listing = listing, route = listing.route, photos = emptyList())
        }
}
