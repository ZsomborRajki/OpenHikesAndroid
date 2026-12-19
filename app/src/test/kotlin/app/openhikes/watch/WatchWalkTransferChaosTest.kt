package app.openhikes.watch

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkRecordingCheck
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkBackgroundRetry
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.WatchWalkFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.IOException
import java.util.Random
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The real watch-side [WatchWalkSender] against the real phone-side [WatchWalkReceiver], over a
 * link that loses, repeats, reorders, and delays messages, drops out of reach, and kills either
 * side at any step: the watch between any two of its messages, the phone the same way and also
 * just before and just after its database commits a hike. Their disks (the watch's outbox, the
 * phone's inbox folder and library) outlive every kill, and so does the watch's background retry,
 * as WorkManager keeps it.
 *
 * A killed watch stays down until something starts its app again, as on a real watch: a message
 * from the phone or the phone coming back in reach (the Data Layer wakes its listener), an attempt
 * of the background retry coming due, or the hiker opening the app, which is the only one of these
 * that is an ask by itself.
 *
 * Now and then a recording runs on the phone or the watch, beginning only once no ask and no walk
 * message has come for longer than a message waits for its answer, so no round anyone asked for is
 * still under way. Midway through, the hiker stops a walk on the watch, which keeps one more walk
 * for the phone and asks, while the background retry may be armed for the others.
 *
 * For each seed, at every step: the watch has deleted only walks the phone stored, the phone holds
 * at most one hike for each walk, every hike it holds is the whole walk, no walk has had more than
 * its background attempts, and no walk message has gone out during a recording before the hiker
 * or the phone asked for one. Then the chaos stops, and within the watch's retry back-off every
 * walk has crossed: exactly one hike each, nothing left on the watch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchWalkTransferChaosTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun everyWalkCrossesExactlyOnceWhateverTheLinkAndTheProcessesDo() {
        val recordings = (0 until SEEDS).sumOf { seed -> Run(seed.toLong(), folder.newFolder("seed-$seed")).go() }
        // The recordings are part of the chaos, not something that never comes.
        assertWithMessage("recordings across the seeds").that(recordings).isAtLeast(SEEDS)
    }

    @Test
    fun aPhoneLaunchThatCannotStoreLeavesEveryWalkOnTheWatchUntilOneCan() {
        Run(seed = 0L, folder.newFolder("temporary")).overATemporaryLaunch()
    }

    @Test
    fun aWalkWhoseSendFailedCrossesOnTheBackgroundRetryAfterTheWatchsProcessDied() {
        Run(seed = 0L, folder.newFolder("killed")).overAWatchKilledAfterAFailedSend()
    }

    private class InFlight(val toPhone: Boolean, val message: WearableMessage)

    /** A process: its scope, which a kill cancels, as the system ends one. */
    private class Process(val scope: CoroutineScope) {
        val isAlive: Boolean
            get() = scope.coroutineContext[Job]?.isActive == true
    }

    private class Died : RuntimeException("The phone's process died")

    /** The device a recording runs on. */
    private enum class Recorder { PHONE, WATCH }

    private inner class Run(private val seed: Long, private val phoneFolder: File) {
        private val random = Random(seed)
        private val walks = listOf(
            WatchWalkFixtures.walk(id = "first-$seed"),
            WatchWalkFixtures.walk(
                id = "second-$seed",
                startedAt = WatchWalkFixtures.START_MILLIS + 3_600_000L,
                points = 40
            ),
            longWalk("long-$seed", random)
        )

        /** The walk the hiker stops on the watch midway through the chaos. */
        private val stoppedMidway = WatchWalkFixtures.walk(
            id = "stopped-$seed",
            startedAt = WatchWalkFixtures.START_MILLIS + 10_800_000L,
            points = 30
        )
        private val stopStep = CHAOS_STEPS / 4 + random.nextInt(CHAOS_STEPS / 2)
        private var stopped = false
        private val kept: List<WatchWalk>
            get() = if (stopped) walks + stoppedMidway else walks
        private val outbox = InMemoryWatchWalkOutbox()
        private val library = FakeHikeRepository()
        private val inFlight = mutableListOf<InFlight>()
        private var chaos = true
        private var inReach = true
        private var crashBeforeSave = false
        private var crashAfterSave = false
        private var saveFails = false

        /** The recording under way, if one is, and whether the hiker or the phone asked during it. */
        private var recording: Recorder? = null
        private var askedDuringRecording = false
        private var recordingsStarted = 0
        private var lastAskAtMillis = Long.MIN_VALUE / 2
        private var lastWalkMessageAtMillis = Long.MIN_VALUE / 2
        private val unaskedDuringRecording = mutableListOf<String>()

        private lateinit var test: TestScope
        private lateinit var watchProcess: Process
        private lateinit var phoneProcess: Process
        private lateinit var sender: WatchWalkSender
        private lateinit var receiver: WatchWalkReceiver

        /** The watch's background retry, as WorkManager keeps it through the watch's kills. */
        private lateinit var retries: FakeWatchWalkRetryScheduler

        /** The attempt of the background retry running in the watch's process, if one is. */
        private var attempt: Job? = null

        /** What the phone's library holds for a walk stored whole, from a clean save of it. */
        private val expected: Map<String, HikeSummary> = (walks + stoppedMidway).associate { walk ->
            val reference = FakeHikeRepository()
            val prepared = RecordingPreparation.prepare(walk.points, walk.startedAtEpochMillis)
                as RecordingPreparationResult.Success
            val hike = runBlocking {
                reference.saveWatchWalk(
                    HikeId(walk.id),
                    "x",
                    walk.startedAtEpochMillis,
                    walk.endedAtEpochMillis,
                    prepared.prepared
                ).getOrThrow()
                reference.hikes.first().single()
            }
            walk.id to hike
        }

        private val watchLink = object : WearableMessageLink {
            override val messages: Flow<WearableMessage> = emptyFlow()

            override suspend fun nearbyPeers(capability: String): List<String> =
                if (inReach && capability == WatchLinkPaths.PHONE_CAPABILITY) listOf(PHONE) else emptyList()

            override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
                if (path == WatchLinkPaths.WALK_OFFER || path == WatchLinkPaths.WALK_CHUNK) {
                    lastWalkMessageAtMillis = test.currentTime
                    if (recording != null && !askedDuringRecording) {
                        unaskedDuringRecording += "$path at ${test.currentTime} during a $recording recording"
                    }
                }
                return carry(toPhone = true, WearableMessage(WATCH, path, payload))
            }
        }

        private val phoneLink = object : WearableMessageLink {
            override val messages: Flow<WearableMessage> = emptyFlow()

            override suspend fun nearbyPeers(capability: String): List<String> =
                if (inReach && capability == WatchLinkPaths.WATCH_CAPABILITY) listOf(WATCH) else emptyList()

            override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean =
                carry(toPhone = false, WearableMessage(PHONE, path, payload))
        }

        /** The phone's library, which a kill can end just before or just after a commit. */
        private val phoneLibrary = object : HikeRepository by library {
            override suspend fun saveWatchWalk(
                hikeId: HikeId,
                title: String,
                startedAtEpochMillis: Long,
                endedAtEpochMillis: Long,
                prepared: PreparedRecording
            ): Result<Hike?> {
                if (crashBeforeSave) throw Died()
                if (saveFails) return Result.failure(IOException("The disk is full"))
                val saved = library.saveWatchWalk(hikeId, title, startedAtEpochMillis, endedAtEpochMillis, prepared)
                if (crashAfterSave) throw Died()
                return saved
            }
        }

        private fun carry(toPhone: Boolean, message: WearableMessage): Boolean {
            if (!inReach) return false
            if (chaos) inFlight += InFlight(toPhone, message) else deliver(InFlight(toPhone, message))
            return true
        }

        /** Carries a message; one for a watch that is down starts its app first, as the Data Layer does. */
        private fun deliver(item: InFlight) {
            if (item.toPhone) {
                if (phoneProcess.isAlive) receiver.receive(item.message)
            } else {
                wakeWatch()
                if (item.message.path == WatchLinkPaths.WALK_REQUEST) asked()
                sender.receive(item.message)
            }
        }

        /** The hiker or the phone asked the watch for a round. */
        private fun asked() {
            lastAskAtMillis = test.currentTime
            if (recording != null) askedDuringRecording = true
        }

        private fun process(): Process = Process(
            CoroutineScope(
                StandardTestDispatcher(test.testScheduler) + Job() + CoroutineExceptionHandler { _, _ -> }
            )
        )

        /** The run begins at the test's start, its clock the one the retry is due by. */
        private fun TestScope.begin() {
            test = this
            retries = FakeWatchWalkRetryScheduler { currentTime }
            walks.forEach(outbox::put)
        }

        /**
         * The watch's app starts, its recorder having read its journal. Only the hiker opening it
         * ([asked]) asks for a round: a start for the phone's message or the retry sends nothing by itself.
         */
        private fun startWatch(asked: Boolean) {
            watchProcess = process()
            attempt = null
            sender = WatchWalkSender(
                link = watchLink,
                outbox = outbox,
                retryScheduler = retries,
                recordingCheck = WatchWalkRecordingCheck { recording != null },
                appVersion = 1L,
                ioDispatcher = UnconfinedTestDispatcher(test.testScheduler),
                scope = watchProcess.scope
            )
            sender.hold(WatchQueueHold.None)
            if (asked) {
                asked()
                sender.send()
            }
        }

        /** Starts the watch's app if it is down, for something other than the hiker. */
        private fun wakeWatch() {
            if (!watchProcess.isAlive) startWatch(asked = false)
        }

        /** The hiker opens the watch's app, or brings it to the front. */
        private fun openWatchApp() {
            if (watchProcess.isAlive) {
                asked()
                sender.send()
            } else {
                startWatch(asked = true)
            }
        }

        /** The phone comes back in reach: Play services wakes the watch's listener and tells it. */
        private fun phoneBackInReach() {
            inReach = true
            wakeWatch()
            sender.peerReachabilityChanged(WatchLinkPaths.PHONE_CAPABILITY, true)
        }

        /**
         * An attempt of the background retry that has come due runs, in a process started for it if
         * the watch is down, as its worker does. One cut short by a kill runs again, as WorkManager
         * runs a worker whose process died; the walks' counts, on the disk, keep what it spent.
         */
        private fun runDueAttempt() {
            if (!retries.isDue || attempt?.isActive == true) return
            wakeWatch()
            val began = retries.begin()
            attempt = watchProcess.scope.launch {
                retries.attempted(began, sender.retryInBackground().triesAgain)
            }
        }

        /**
         * A recording begins on the phone or the watch, once no round anyone asked for can still be
         * under way: no ask, and no walk message, for longer than a message waits for its answer.
         * One under way ends now and then; on the watch with a Stop on a walk too short to keep,
         * which asks for nothing.
         */
        private fun TestScope.recordNowAndThen() {
            val current = recording
            if (current == null) {
                val quiet = currentTime - maxOf(lastAskAtMillis, lastWalkMessageAtMillis) > QUIET_MILLIS
                if (quiet && random.nextInt(PERCENT) < RECORD_PERCENT) {
                    recording = if (random.nextBoolean()) Recorder.PHONE else Recorder.WATCH
                    askedDuringRecording = false
                    recordingsStarted += 1
                }
            } else if (random.nextInt(PERCENT) < RECORDING_ENDS_PERCENT) {
                recording = null
            }
        }

        /**
         * The hiker stops a walk on the watch: the watch's recording, if one is under way, ends, and
         * the walk is kept for the phone, and a round asked for, as the recorder's Stop does.
         */
        private fun stopAWalkOnTheWatch() {
            stopped = true
            if (recording == Recorder.WATCH) recording = null
            outbox.put(stoppedMidway)
            if (!watchProcess.isAlive) startWatch(asked = false)
            asked()
            sender.send()
        }

        /**
         * The phone's app starts: it settles what a dead process began, and asks for walks. Now and
         * then on a launch whose library could not be opened, which runs on an empty stand-in.
         */
        private fun TestScope.startPhone(opened: Boolean = !chaos || random.nextInt(PERCENT) >= TEMPORARY_PERCENT) {
            phoneProcess = process()
            receiver = WatchWalkReceiver(
                link = phoneLink,
                hikeRepository = if (opened) phoneLibrary else FakeHikeRepository(),
                libraryStorage = if (opened) {
                    LibraryStorage.Durable
                } else {
                    LibraryStorage {
                        LibraryStorageState.TEMPORARY
                    }
                },
                inbox = WatchWalkInbox(phoneFolder) { WatchWalkFixtures.START_MILLIS },
                titleWords = EnglishHikeTitleWords,
                appVersion = 1L,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                applicationScope = phoneProcess.scope
            )
            receiver.start()
        }

        /** Runs the chaos and checks it; how many recordings it saw. */
        fun go(): Int {
            try {
                goAndCheck()
            } catch (failure: AssertionError) {
                // The seed replays the run that failed.
                throw AssertionError("Seed $seed: ${failure.message}", failure)
            }
            return recordingsStarted
        }

        private fun goAndCheck() = runTest {
            begin()
            try {
                startPhone()
                startWatch(asked = true)
                repeat(CHAOS_STEPS) { step ->
                    if (step == stopStep) stopAWalkOnTheWatch()
                    stir()
                    advanceTimeBy(1L + random.nextInt(MAX_STEP_MILLIS))
                    runCurrent()
                    check("step $step")
                }
                calm()
                settle()
                check("after the chaos")
                assertWithMessage("walks left on the watch").that(outbox.walkIds).isEmpty()
                kept.forEach { walk ->
                    assertWithMessage("hikes of ${walk.id}").that(hikesOf(walk)).hasSize(1)
                }
            } finally {
                // Both processes end with the run, or runTest would wait out the watch's retries.
                endProcesses()
            }
        }

        /**
         * No chaos: the phone's first launch cannot open its library, so every walk stays on the
         * watch however long it tries; the next launch can, and every walk crosses.
         */
        fun overATemporaryLaunch() = runTest {
            chaos = false
            begin()
            try {
                startPhone(opened = false)
                startWatch(asked = true)
                settle()
                check("on a temporary launch")
                assertWithMessage("walks kept on the watch").that(outbox.walkIds).containsExactlyElementsIn(
                    walks.map {
                        it.id
                    }
                )
                assertWithMessage("hikes stored").that(library.hikes.first()).isEmpty()
                // Each walk had its background attempts, and the retry ended: the walks wait for the
                // next ask.
                walks.forEach { walk ->
                    assertWithMessage("background attempts on ${walk.id}").that(outbox.retryCount(walk.id)?.attempts)
                        .isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
                }
                assertWithMessage("the background retry armed").that(retries.isArmed).isFalse()

                phoneProcess.scope.cancel()
                startPhone(opened = true)
                settle()
                check("after a launch that can store")
                assertWithMessage("walks left on the watch").that(outbox.walkIds).isEmpty()
                walks.forEach { walk ->
                    assertWithMessage("hikes of ${walk.id}").that(hikesOf(walk)).hasSize(1)
                }
            } finally {
                endProcesses()
            }
        }

        /**
         * No chaos: the hiker opens the watch's app, it offers its walks, and the phone, whose save
         * fails now, answers that it cannot store them. The watch's process dies before its own retry
         * and stays down, with the phone in reach and silent: nothing else asks. The background
         * retry starts it again and the walks cross, at its first attempt.
         */
        fun overAWatchKilledAfterAFailedSend() = runTest {
            chaos = false
            begin()
            try {
                startPhone()
                saveFails = true
                startWatch(asked = true)
                runCurrent()
                assertWithMessage("the background retry armed").that(retries.isArmed).isTrue()
                assertWithMessage("hikes stored").that(library.hikes.first()).isEmpty()

                watchProcess.scope.cancel()
                saveFails = false
                advanceTimeBy(WatchWalkBackgroundRetry.FIRST_DELAY_MILLIS - 1L)
                runDueAttempt()
                runCurrent()
                assertWithMessage("the watch started before its retry").that(watchProcess.isAlive).isFalse()
                assertWithMessage("hikes stored before the retry").that(library.hikes.first()).isEmpty()

                advanceTimeBy(1L)
                runDueAttempt()
                runCurrent()
                check("after the background retry")
                assertWithMessage("walks left on the watch").that(outbox.walkIds).isEmpty()
                walks.forEach { walk ->
                    assertWithMessage("hikes of ${walk.id}").that(hikesOf(walk)).hasSize(1)
                }
                assertWithMessage("background attempts").that(retries.totalAttempts).isEqualTo(1)
                assertWithMessage("the background retry armed").that(retries.isArmed).isFalse()
            } finally {
                endProcesses()
            }
        }

        /**
         * Lets the watch's retries run, its process's own and the background one's, up to their
         * longest back-off and beyond, until nothing waits.
         */
        private fun TestScope.settle() {
            var waited = 0L
            while (outbox.walkIds.isNotEmpty() && waited < CALM_LIMIT_MILLIS) {
                advanceTimeBy(CALM_STEP_MILLIS)
                runDueAttempt()
                runCurrent()
                waited += CALM_STEP_MILLIS
            }
        }

        private fun endProcesses() {
            if (::watchProcess.isInitialized) watchProcess.scope.cancel()
            if (::phoneProcess.isInitialized) phoneProcess.scope.cancel()
        }

        /**
         * One step's mischief: messages carried in any order, some lost or repeated, kills, and the
         * hiker now and then opening the watch's app. A killed watch stays down until woken.
         */
        private fun TestScope.stir() {
            if (!phoneProcess.isAlive) startPhone()
            crashBeforeSave = random.nextInt(PERCENT) < CRASH_PERCENT
            crashAfterSave = !crashBeforeSave && random.nextInt(PERCENT) < CRASH_PERCENT
            saveFails = random.nextInt(PERCENT) < CRASH_PERCENT
            if (random.nextInt(PERCENT) < REACH_PERCENT) {
                if (inReach) inReach = false else phoneBackInReach()
            }
            if (random.nextInt(PERCENT) < OPEN_PERCENT) openWatchApp()
            recordNowAndThen()
            runDueAttempt()
            val carried = inFlight.toList().shuffled(random)
            inFlight.clear()
            carried.forEach { item ->
                when (random.nextInt(PERCENT)) {
                    in 0 until LOSE_PERCENT -> Unit
                    in LOSE_PERCENT until LOSE_PERCENT + REPEAT_PERCENT -> {
                        deliver(item)
                        deliver(item)
                    }
                    in LOSE_PERCENT + REPEAT_PERCENT until LOSE_PERCENT + REPEAT_PERCENT + DELAY_PERCENT ->
                        inFlight += item
                    else -> deliver(item)
                }
            }
            if (random.nextInt(PERCENT) < KILL_PERCENT) watchProcess.scope.cancel()
            if (random.nextInt(PERCENT) < KILL_PERCENT) {
                phoneProcess.scope.cancel()
                startPhone()
            }
        }

        /**
         * The chaos stops: the phone in reach, every message carried at once, and the phone's app
         * starting on a launch that can store, as the next one after a stand-in is, which asks the
         * watch for its walks and so wakes it if it is down.
         */
        private fun TestScope.calm() {
            chaos = false
            recording = null
            crashBeforeSave = false
            crashAfterSave = false
            saveFails = false
            inFlight.clear()
            if (!inReach) phoneBackInReach()
            phoneProcess.scope.cancel()
            startPhone()
        }

        private suspend fun hikesOf(walk: WatchWalk): List<HikeSummary> =
            library.hikes.first().filter { it.id.value.startsWith("${walk.id}-") }

        private suspend fun check(moment: String) {
            assertWithMessage("$moment: walk messages nobody asked for during a recording")
                .that(unaskedDuringRecording).isEmpty()
            kept.forEach { walk ->
                assertWithMessage("$moment: background attempts on ${walk.id}")
                    .that(outbox.retryCount(walk.id)?.attempts ?: 0)
                    .isAtMost(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
                val hikes = hikesOf(walk)
                assertWithMessage("$moment: hikes of ${walk.id}").that(hikes.size).isAtMost(1)
                if (walk.id !in outbox.walkIds) {
                    assertWithMessage("$moment: ${walk.id} left the watch unstored").that(hikes).hasSize(1)
                }
                hikes.forEach { hike ->
                    val whole = checkNotNull(expected[walk.id])
                    assertWithMessage("$moment: ${walk.id}'s distance")
                        .that(hike.distanceMeters).isEqualTo(whole.distanceMeters)
                    assertWithMessage("$moment: ${walk.id}'s time")
                        .that(hike.durationSeconds).isEqualTo(whole.durationSeconds)
                    assertWithMessage("$moment: ${walk.id}'s points")
                        .that(hike.routePointCount).isEqualTo(whole.routePointCount)
                }
            }
        }
    }

    private companion object {
        const val WATCH = "watch-node"
        const val PHONE = "phone-node"
        const val SEEDS = 40
        const val CHAOS_STEPS = 120
        const val MAX_STEP_MILLIS = 4_000
        const val PERCENT = 100
        const val LOSE_PERCENT = 10
        const val REPEAT_PERCENT = 10
        const val DELAY_PERCENT = 15
        const val KILL_PERCENT = 3
        const val CRASH_PERCENT = 4
        const val REACH_PERCENT = 4
        const val OPEN_PERCENT = 2
        const val RECORD_PERCENT = 10
        const val RECORDING_ENDS_PERCENT = 5

        /** Longer than a message waits for its answer: no round anyone asked for is still sending. */
        const val QUIET_MILLIS = 21_000L
        const val TEMPORARY_PERCENT = 20

        /** The watch's back-off reaches its longest wait, 30 minutes, within a couple of hours. */
        const val CALM_LIMIT_MILLIS = 4 * 3_600_000L
        const val CALM_STEP_MILLIS = 10_000L
        const val LONG_WALK_POINTS = 6_000

        /** Thousands of fixes whose figures do not repeat, so the walk is several chunks. */
        fun longWalk(id: String, random: Random): WatchWalk {
            val start = WatchWalkFixtures.START_MILLIS + 7_200_000L
            val points = (0 until LONG_WALK_POINTS).map { index ->
                RecordingPoint(
                    latitude = 47.0 + index * 9.0 / WatchWalkFixtures.METERS_PER_DEGREE + random.nextDouble() * 1e-6,
                    longitude = 19.0 + random.nextDouble() * 1e-6,
                    timestampEpochMillis = start + (index + 1) * 5_000L,
                    horizontalAccuracyMeters = 3.0 + random.nextDouble(),
                    elevationMeters = 500.0 + random.nextDouble() * 10.0
                )
            }
            return WatchWalk(id, start, start + (LONG_WALK_POINTS + 1) * 5_000L, null, points)
        }
    }
}
