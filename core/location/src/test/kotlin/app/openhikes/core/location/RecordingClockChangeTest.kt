package app.openhikes.core.location

import android.app.Notification
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.testing.TestClock
import app.openhikes.core.ui.format.HikeMetricsFormatter
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A phone whose clock is wrong, or is put right in the middle of a hike, keeps every fix, and the
 * hike's times stay in order on the clock it began with: across a pause, a new process and a
 * reboot. Fixes arrive as the platform delivers them, stamped with the satellites' time and with
 * elapsed realtime ([RecordingEngineLaunch.emitLocation]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@Suppress("TooManyFunctions")
class RecordingClockChangeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock(START)

    /** The satellites' time: right whatever the phone's clock says, and as fast. */
    private var satelliteTime: Instant = START
    private var stepsNorth = 0

    @Test
    fun aPhoneWhoseClockIsWrongKeepsEveryFix() = runTest {
        for (phoneAhead in listOf(-600L, -6L, 31L, 600L)) {
            satelliteTime = clock.now().minusSeconds(phoneAhead)
            val launch = launch(tempFolder.newFolder())
            try {
                launch.controller.start()
                launch.walk(fixes = 4)

                assertWithMessage("$phoneAhead s ahead").that(launch.controller.stats.value.pointCount).isEqualTo(4)
            } finally {
                launch.end()
            }
        }
    }

    @Test
    fun aClockPutForwardAndThenBackMidHikeLosesNoFixAndKeepsItsTimesInOrder() = runTest {
        val launch = launch()
        try {
            launch.controller.start()
            launch.walk(fixes = 3)
            clock.set(clock.now().plusSeconds(3_600L))
            launch.walk(fixes = 3)
            clock.set(clock.now().minusSeconds(7_200L))
            launch.walk(fixes = 3)

            assertThat(launch.controller.stats.value.pointCount).isEqualTo(9)
            assertThat(launch.controller.stats.value.recordedDurationSeconds).isWithin(0.01).of(80.0)
            assertThat(launch.controller.elapsedSeconds()).isWithin(0.01).of(90.0)

            launch.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            val route = checkNotNull(launch.hikeRepository.lastFinalizedPrepared).route
            assertThat(route.map { it.timestampEpochMillis })
                .containsExactlyElementsIn((1..9).map { START.plusSeconds(it * STEP_SECONDS).toEpochMilli() })
                .inOrder()
        } finally {
            launch.end()
        }
    }

    @Test
    fun aFixIsPutOnTheHikesClockWhenItIsUsedHoweverItWasStampedOnTheWay() = runTest {
        val launch = launch()
        try {
            launch.controller.start()
            repeat(3) { step ->
                advance(Duration.ofSeconds(STEP_SECONDS))
                launch.locationFeed.emitFix(
                    LocationFix(
                        latitude = 47.0 + step * 0.0002,
                        longitude = 12.0,
                        // As if the phone's clock had been an hour ahead until just now.
                        timestampEpochMillis = clock.now().plusSeconds(3_600L).toEpochMilli(),
                        horizontalAccuracyMeters = 5.0,
                        elapsedRealtimeMillis = clock.monotonicMillis()
                    )
                )
            }

            assertThat(checkNotNull(launch.journal.loadSession()).points.map { it.timestampEpochMillis })
                .containsExactlyElementsIn((1..3).map { START.plusSeconds(it * STEP_SECONDS).toEpochMilli() })
                .inOrder()
        } finally {
            launch.end()
        }
    }

    @Test
    fun aClockChangedDuringAPauseLeavesThePauseAsLongAsItWas() = runTest {
        val launch = launch()
        try {
            launch.controller.start()
            launch.walk(fixes = 3)
            launch.controller.pause()
            clock.set(clock.now().minusSeconds(3_600L))
            advance(Duration.ofMinutes(3))
            launch.controller.resume()
            launch.walk(fixes = 3)

            val session = checkNotNull(launch.journal.loadSession())
            val pause = session.metadata.pausedIntervals.single()
            assertThat(checkNotNull(pause.endedAtEpochMillis) - pause.startedAtEpochMillis).isEqualTo(180_000L)
            assertThat(launch.controller.stats.value.pointCount).isEqualTo(6)
            assertThat(launch.controller.stats.value.recordedDurationSeconds).isWithin(0.01).of(40.0)
            assertInOrder(session.points)
        } finally {
            launch.end()
        }
    }

    @Test
    fun aStopIsAutoPausedAndADepartureResumedThroughAClockChange() = runTest {
        val launch = launch()
        try {
            launch.controller.start()
            launch.walk(fixes = 3)
            launch.stand(fixes = 14)
            clock.set(clock.now().minusSeconds(3_600L))
            // Under the five minutes that make a stop, however far the clock was moved.
            launch.stand(fixes = 12)
            assertThat(launch.controller.state.value.isAutoPaused).isFalse()

            launch.stand(fixes = 5)
            assertThat(launch.controller.state.value.isAutoPaused).isTrue()

            clock.set(clock.now().plusSeconds(7_200L))
            launch.walk(fixes = 6)
            assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertInOrder(checkNotNull(launch.journal.loadSession()).points)
        } finally {
            launch.end()
        }
    }

    @Test
    fun aNewProcessCarriesTheHikesClockOnThoughThePhonesWasChangedBetween() = runTest {
        val journalDir = tempFolder.newFolder()
        recordAndDie(journalDir)
        clock.set(clock.now().minusSeconds(3_600L))
        advance(Duration.ofSeconds(30))

        val relaunched = launch(journalDir)
        try {
            relaunched.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(relaunched.controller.state.value.recoveryState).isEqualTo(RecordingRecoveryState.Resumed)
            relaunched.walk(fixes = 3)

            assertThat(relaunched.controller.elapsedSeconds()).isWithin(0.01).of(90.0)
            assertThat(timesOf(relaunched)).containsExactly(10L, 20L, 30L, 70L, 80L, 90L).inOrder()
        } finally {
            relaunched.end()
        }
    }

    @Test
    fun aRebootWhereElapsedRealtimeStartsAgainKeepsTheTimesInOrder() = runTest {
        val journalDir = tempFolder.newFolder()
        // Ten minutes ahead since mid-hike: the hike's own clock is not, nor is it after the reboot.
        recordAndDie(journalDir) { clock.set(clock.now().plusSeconds(600L)) }
        clock.reboot(offFor = Duration.ofSeconds(90), upFor = Duration.ofSeconds(30))
        satelliteTime = satelliteTime.plusSeconds(120L)

        val relaunched = launch(journalDir)
        try {
            relaunched.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(relaunched.controller.state.value.recoveryState).isEqualTo(RecordingRecoveryState.Resumed)
            relaunched.walk(fixes = 3)

            assertThat(timesOf(relaunched)).containsExactly(10L, 20L, 30L, 160L, 170L, 180L).inOrder()
            assertThat(relaunched.controller.stats.value.recordedDurationSeconds).isWithin(0.01).of(40.0)
        } finally {
            relaunched.end()
        }
    }

    @Test
    fun aJournalFromBeforeTheClockWasMarkedGoesOnBehindNoneOfItsOwnPoints() = runTest {
        val journalDir = tempFolder.newFolder()
        recordAndDie(journalDir)
        val metadataFile = File(journalDir, TrackJournal.METADATA_FILE_NAME)
        val unmarked = metadataFile.readText().replace(Regex(""","clockMark":\{[^}]*\}"""), "")
        assertThat(unmarked).doesNotContain("clockMark")
        metadataFile.writeText(unmarked)
        clock.set(clock.now().minusSeconds(3_600L))

        val relaunched = launch(journalDir)
        try {
            relaunched.controller.recoverOpenSession(automaticallyResume = true)
            relaunched.walk(fixes = 3)

            assertThat(timesOf(relaunched)).containsExactly(10L, 20L, 30L, 40L, 50L, 60L).inOrder()
        } finally {
            relaunched.end()
        }
    }

    @Test
    fun aRecordingThatTakesOverFromAWalkGoesOnOnTheWalksClock() = runTest {
        val launch = launch()
        try {
            val walkedAt = clock.nowEpochMillis()
            val seed = RecordingSeed(
                startedAtEpochMillis = walkedAt - 60_000L,
                points = listOf(
                    RecordingPoint(47.7170, 12.83177, walkedAt - 60_000L, 5.0),
                    RecordingPoint(47.7180, 12.83177, walkedAt, 5.0)
                ),
                clockMark = launch.hikeClock.mark()
            )
            clock.set(clock.now().minusSeconds(3_600L))

            launch.controller.start(carrying = seed)
            launch.walk(fixes = 2)

            assertThat(timesOf(launch)).containsExactly(-60L, 0L, 10L, 20L).inOrder()
        } finally {
            launch.end()
        }
    }

    @Test
    fun theNotificationsStopwatchAndAPhotoAreReadOnTheClockThePhoneShows() = runTest {
        val launch = launch()
        try {
            launch.controller.start()
            launch.walk(fixes = 3)
            val taken = launch.controller.trace.value.points.last().coordinate
            clock.set(clock.now().plusSeconds(600L))
            val shutter = clock.nowEpochMillis()
            launch.walk(fixes = 4)

            assertThat(launch.notificationPoster.posted.last().`when`)
                .isEqualTo(START.plusSeconds(600L).toEpochMilli())
            val placed = checkNotNull(launch.controller.photoCoordinateAt(shutter))
            assertThat(placed.latitude).isWithin(1e-9).of(taken.latitude)
        } finally {
            launch.end()
        }
    }

    @Test
    fun theNotificationKeepsUpWithTheHikeAfterAClockChange() = runTest {
        for (change in listOf(-3_600L, 3_600L)) {
            val launch = launch(tempFolder.newFolder())
            try {
                val startedAt = clock.now()
                launch.controller.start()
                launch.walk(fixes = 3)
                clock.set(clock.now().plusSeconds(change))
                val postedBefore = launch.notificationPoster.posted.size

                // Too short a way for new figures: the stopwatch alone is put right, at the first fix, once.
                launch.walk(fixes = 1)
                assertWithMessage("$change s").that(launch.notificationPoster.posted).hasSize(postedBefore + 1)
                assertWithMessage("$change s").that(launch.notificationPoster.posted.last().`when`)
                    .isEqualTo(startedAt.plusSeconds(change).toEpochMilli())

                // Then the figures every 20 s and 25 m, as before the change.
                launch.walk(fixes = 6)
                assertWithMessage("$change s").that(launch.notificationPoster.posted).hasSize(postedBefore + 4)
                assertWithMessage("$change s").that(launch.notificationPoster.posted.last().text()).contains(
                    HikeMetricsFormatter.formatDistance(
                        launch.controller.stats.value.distanceMeters,
                        DistanceUnit.METRIC
                    )
                )
            } finally {
                launch.end()
            }
        }
    }

    @Test
    fun theNextHikeStartsFromThePhonesClockAsItIsThen() = runTest {
        val launch = launch()
        try {
            launch.controller.start()
            launch.walk(fixes = 3)
            clock.set(clock.now().plusSeconds(600L))
            launch.walk(fixes = 3)
            launch.controller.stop(customName = null, offeredTitle = null).getOrThrow()

            launch.controller.start()

            assertThat(launch.controller.state.value.sessionStartedAtEpochMillis).isEqualTo(clock.nowEpochMillis())
        } finally {
            launch.end()
        }
    }

    private fun Notification.text(): String = extras.getCharSequence(Notification.EXTRA_TEXT).toString()

    private fun TestScope.launch(journalDir: File = tempFolder.newFolder()): RecordingEngineLaunch =
        launchRecordingEngine(UnconfinedTestDispatcher(testScheduler), journalDir, LibraryStorage.Durable, clock)

    /** Three fixes ten seconds apart, written to [journalDir] by a process that then ends. */
    private suspend fun TestScope.recordAndDie(journalDir: File, midHike: () -> Unit = {}) {
        val launch = launch(journalDir)
        launch.controller.start()
        launch.walk(fixes = 2)
        midHike()
        launch.walk(fixes = 1)
        launch.journal.flush()
        launch.end()
    }

    private suspend fun RecordingEngineLaunch.walk(fixes: Int) = repeat(fixes) {
        advance(Duration.ofSeconds(STEP_SECONDS))
        stepsNorth += 1
        emitLocation(FIRST_LATITUDE + stepsNorth * STEP_DEGREES, satelliteTime)
    }

    private suspend fun RecordingEngineLaunch.stand(fixes: Int) = repeat(fixes) {
        advance(Duration.ofSeconds(STEP_SECONDS))
        emitLocation(FIRST_LATITUDE + stepsNorth * STEP_DEGREES, satelliteTime)
    }

    private fun advance(time: Duration) {
        clock.advanceBy(time)
        satelliteTime = satelliteTime.plus(time)
    }

    /** Seconds from the first hike's start to each point drawn. */
    private fun timesOf(launch: RecordingEngineLaunch): List<Long> = launch.controller.trace.value.points.map { point ->
        (checkNotNull(point.timestampEpochMillis) - START.toEpochMilli()) / 1_000L
    }

    private fun assertInOrder(points: List<RecordingPoint>) {
        assertThat(points.map { it.timestampEpochMillis }).isInStrictOrder()
    }

    private companion object {
        val START: Instant = Instant.parse("2026-08-14T09:00:00Z")
        const val FIRST_LATITUDE = 47.71842
        const val STEP_DEGREES = 0.00012
        const val STEP_SECONDS = 10L
    }
}
