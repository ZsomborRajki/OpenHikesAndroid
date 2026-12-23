package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a process that ended left behind, read by the next one. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CutOffHikeCheckTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val journalDir: File by lazy { tempFolder.newFolder("journal") }
    private val clock = TestClock()
    private val library = WalksInProgressRepository()
    private val locationFeed = LocalFakeLocationFeed()

    @Test
    fun aRecordingThatWasRunningMomentsAgoCanGoOn() = runTest {
        startRecording().close()
        clock.advanceBy(Duration.ofSeconds(90))

        assertThat(find()).isEqualTo(CutOffHike(InterruptedHike(HikeInterruption.APP_CLOSED), canGoOn = true))
    }

    @Test
    fun aRecordingLongSilentOrPausedIsCutOffButWaitsForTheHiker() = runTest {
        val journal = startRecording()
        clock.advanceBy(Duration.ofMinutes(5))
        assertThat(find()).isEqualTo(CutOffHike(InterruptedHike(HikeInterruption.APP_CLOSED), canGoOn = false))

        journal.pause(clock.now().toEpochMilli())
        journal.close()
        assertThat(find()).isEqualTo(CutOffHike(InterruptedHike(HikeInterruption.APP_CLOSED), canGoOn = false))
    }

    @Test
    fun aRecordingTheHikerPausedLostNothingAndIsNotTold() = runTest {
        val journal = startRecording()
        library.walks = listOf(walkLeftFollowing("trail", clock))
        // Paused by itself first, and then for the hiker to end.
        journal.pause(clock.now().toEpochMilli())
        assertThat(find()).isNotNull()
        journal.pause(clock.now().toEpochMilli(), byHiker = true)
        journal.close()

        assertThat(find()).isNull()
    }

    @Test
    fun aRecordingSeenWaitingIsNotToldAgainUntilItWentOn() = runTest {
        val journal = startRecording()
        check().markRecordingSeen(checkNotNull(journal.openSession()).sessionId)
        assertThat(find()).isNull()

        clock.advanceBy(Duration.ofSeconds(1))
        journal.pause(clock.now().toEpochMilli())
        journal.close()
        assertThat(find()).isNotNull()
    }

    @Test
    fun howLongAgoIsCountedPastAChangeOfThePhonesClock() = runTest {
        startRecording().close()
        clock.set(clock.now().plus(Duration.ofHours(8)))
        assertThat(find()?.canGoOn).isTrue()

        clock.set(clock.now().minus(Duration.ofHours(9)))
        clock.advanceBy(Duration.ofMinutes(6))
        assertThat(find()?.canGoOn).isFalse()
    }

    @Test
    fun aHikeWhoseLocationWasTakenAwayWaitsAndSaysSo() = runTest {
        startRecording().close()
        for (status in LocationPermissionStatus.entries - LocationPermissionStatus.GRANTED_FINE) {
            locationFeed.setPermission(status)
            assertWithMessage("$status").that(find())
                .isEqualTo(CutOffHike(InterruptedHike(HikeInterruption.LOCATION_NOT_ALLOWED), canGoOn = false))
        }
    }

    @Test
    fun aRecordingTheHikerStoppedOrDiscardedIsNotCutOff() = runTest {
        val journal = startRecording()
        journal.finish(clock.now().toEpochMilli(), title = "Morning Hike", customName = null)
        journal.close()
        assertThat(find()).isNull()

        journal.discard()
        assertThat(find()).isNull()
    }

    @Test
    fun aJournalThatCannotBeReadIsNotGuessedAbout() = runTest {
        startRecording().close()
        File(journalDir, TrackJournal.METADATA_FILE_NAME).writeText("{ not a journal")

        assertThat(find()).isNull()
    }

    @Test
    fun aFollowedTrailIsFoundByItsNewestWalk() = runTest {
        val older = walkLeftFollowing("older", clock)
        clock.advanceBy(Duration.ofHours(1))
        library.walks = listOf(older, walkLeftFollowing("newer", clock))

        assertThat(find()).isEqualTo(
            CutOffHike(InterruptedHike(HikeInterruption.APP_CLOSED, walkedHikeId = HikeId("newer")), canGoOn = true)
        )

        locationFeed.setPermission(LocationPermissionStatus.DENIED)
        assertThat(find()?.hike?.why).isEqualTo(HikeInterruption.LOCATION_NOT_ALLOWED)
        assertThat(find()?.canGoOn).isFalse()
    }

    @Test
    fun aPausedOrLongLeftWalkAndALibraryThatCannotBeReadAreNotTold() = runTest {
        val following = walkLeftFollowing("trail", clock)
        library.walks = listOf(following.pausedAt(clock.now().toEpochMilli()))
        assertThat(find()).isNull()

        library.walks = null
        assertThat(find()).isNull()

        library.walks = listOf(following)
        clock.advanceBy(Duration.ofMillis(TrailWalkPolicy.ABANDON_AFTER_MILLIS + 1))
        assertThat(find()).isNull()
    }

    @Test
    fun aRecordingComesBeforeAFollowedTrail() = runTest {
        startRecording().close()
        library.walks = listOf(walkLeftFollowing("trail", clock))

        assertThat(find()?.hike?.walkedHikeId).isNull()
    }

    /** Reads as the next process does, with a journal object of its own. */
    private suspend fun TestScope.find(): CutOffHike? = check().find()

    private fun TestScope.check() = CutOffHikeCheck(journal(), library, locationFeed, HikeClock(clock))

    private suspend fun TestScope.startRecording(): TrackJournal = journal().also {
        it.start(sessionId = "session-1", startedAtEpochMillis = clock.now().toEpochMilli(), title = "Morning Hike")
    }

    private fun TestScope.journal() = TrackJournal(journalDir, HikeClock(clock), StandardTestDispatcher(testScheduler))
}
