package app.openhikes.core.data

import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.common.links.SharedHikeDocumentRead
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.SharedHikeAddOutcome
import app.openhikes.core.model.SharedHikeCopies
import app.openhikes.core.model.SharedHikeLoad
import app.openhikes.core.testing.FakeSharedHikeLinkSource
import app.openhikes.core.testing.SharedHikeFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DefaultSharedHikeRepositoryTest {
    private val id = SharedHikeFixtures.MADE_UP_ID
    private val zone = ZoneId.of("Europe/Berlin")
    private val hike: SharedHike =
        (
            SharedHikeDocument.read(
                SharedHikeFixtures.goldenText(SharedHikeFixtures.THUMSEE_WALK)
            ) as SharedHikeDocumentRead.Read
            ).hike
    private val source = FakeSharedHikeLinkSource(mapOf(id to SharedHikeLoad.Loaded(hike)))
    private val library = FakeHikeRepository()

    private fun repository(config: LaunchConfig = LaunchConfig()) =
        DefaultSharedHikeRepository(source, library, LaunchConfigHolder(config))

    @Test
    fun loadAsksTheSourceForTheLink() = runTest {
        assertThat(repository().load(id)).isEqualTo(SharedHikeLoad.Loaded(hike))
        assertThat(source.requests).containsExactly(id)
    }

    @Test
    fun aUiTestNeverReachesTheSite() = runTest {
        assertThat(repository(LaunchConfig(isUiTesting = true)).load(id)).isEqualTo(SharedHikeLoad.Unavailable)
        assertThat(source.requests).isEmpty()
    }

    @Test
    fun addingTheSameLinkTwiceKeepsOneCopyUnlessAnotherIsAskedFor() = runTest {
        val repository = repository()
        val firstCopy = SharedHikeCopies.firstCopyId(id)

        assertThat(repository.addToMyHikes(id, hike, zoneId = zone)).isEqualTo(SharedHikeAddOutcome.Added(firstCopy))
        assertThat(repository.addToMyHikes(id, hike, zoneId = zone))
            .isEqualTo(SharedHikeAddOutcome.AlreadyInMyHikes(firstCopy))
        assertThat(library.hikes.first()).hasSize(1)

        val another = repository.addToMyHikes(id, hike, asAnotherCopy = true, zoneId = zone)
        assertThat(another).isInstanceOf(SharedHikeAddOutcome.Added::class.java)
        assertThat((another as SharedHikeAddOutcome.Added).hikeId).isNotEqualTo(firstCopy)
        assertThat(library.hikes.first()).hasSize(2)
    }

    @Test
    fun anotherCopyAskedForOnceTheFirstIsGoneBecomesTheFirst() = runTest {
        val repository = repository()
        val firstCopy = SharedHikeCopies.firstCopyId(id)

        assertThat(repository.addToMyHikes(id, hike, asAnotherCopy = true, zoneId = zone))
            .isEqualTo(SharedHikeAddOutcome.Added(firstCopy))
    }

    @Test
    fun theSavedCopyIsFollowedAsTheLibraryChanges() = runTest {
        val repository = repository()
        repository.observeSavedCopy(id).test {
            assertThat(awaitItem()).isNull()
            repository.addToMyHikes(id, hike, zoneId = zone)
            assertThat(awaitItem()).isEqualTo(SharedHikeCopies.firstCopyId(id))
            library.deleteHike(SharedHikeCopies.firstCopyId(id))
            assertThat(awaitItem()).isNull()
        }
    }

    @Test
    fun aFailedSaveIsAFailureAndKeepsNothing() = runTest {
        library.nextSharedHikeSaveFailure = IOException("disk full")
        assertThat(repository().addToMyHikes(id, hike, zoneId = zone)).isEqualTo(SharedHikeAddOutcome.Failed)
        assertThat(library.hikes.first()).isEmpty()
    }

    @Test
    fun theCopyIsDatedNoonOfItsDayWithItsPauseKeptAndNoClockMadeUp() = runTest {
        repository().addToMyHikes(id, hike, zoneId = zone)

        val saved = requireNotNull(library.observeHike(SharedHikeCopies.firstCopyId(id)).first())
        assertThat(saved.dateEpochMillis).isEqualTo(hike.savedDateEpochMillis(zone))
        assertThat(saved.route.none { it.timestampEpochMillis != null }).isTrue()
        assertThat(saved.durationSeconds).isEqualTo(7800.0)
        assertThat(saved.route[25].isPauseBoundary).isTrue()
        assertThat(saved.title).isEqualTo("Thumsee Loop")
        assertThat(saved.tintHex).isEqualTo("#1B7F3B")
    }
}
