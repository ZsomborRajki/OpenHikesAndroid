package app.openhikes.core.common.watch

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkBackgroundRetry
import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkRetryOutcome
import app.openhikes.core.model.WatchWalkTransfer
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.WatchWalkFixtures
import java.util.Random
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime

@OptIn(ExperimentalCoroutinesApi::class)
internal class WatchWalkSenderFixture {
    val outbox = InMemoryWatchWalkOutbox()
    val phone = PhoneDouble()
    lateinit var retries: FakeWatchWalkRetryScheduler
    lateinit var sender: WatchWalkSender

    /** Whether a recording is under way on the watch or the phone, and how often a round asked. */
    var recording = false
    var recordingChecks = 0
    val recordingCheck = WatchWalkRecordingCheck {
        recordingChecks += 1
        recording
    }

    /**
     * The phone's side of the transfer, kept as small as the protocol allows: chunks in order, the
     * digest checked, and an answer for each message unless told to stay silent.
     */
    inner class PhoneDouble : WearableMessageLink {
        var nearby = true
        var answers = true
        var verdict: ((WatchWalk) -> WatchWalkAnswer?)? = null
        var beforeOffer: () -> Unit = {}
        var beforePeers: suspend () -> Unit = {}
        var afterStored: () -> Unit = {}
        val stored = mutableMapOf<String, WatchWalk>()
        val received = mutableMapOf<String, ByteArray>()
        val paths = mutableListOf<String>()

        override val messages: Flow<WearableMessage> = emptyFlow()

        override suspend fun nearbyPeers(capability: String): List<String> {
            beforePeers()
            return if (nearby && capability == WatchLinkPaths.PHONE_CAPABILITY) listOf(PHONE) else emptyList()
        }

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
            if (!nearby) return false
            if (path == WatchLinkPaths.WALK_OFFER) beforeOffer()
            paths += path
            val answer = when (path) {
                WatchLinkPaths.WALK_OFFER -> WatchWalkTransferCodec.decodeOffer(payload)?.let { offer ->
                    if (offer.walkId in stored) {
                        WatchWalkAnswer.Stored(offer.walkId, offer.digest)
                    } else {
                        val have = received[offer.walkId]?.size ?: 0
                        WatchWalkAnswer.Next(offer.walkId, offer.digest, have / WatchWalkTransfer.CHUNK_BYTES)
                    }
                }
                WatchLinkPaths.WALK_CHUNK -> WatchWalkTransferCodec.decodeChunk(payload)?.let(::take)
                else -> null
            }
            if (answers && answer != null) {
                sender.receive(
                    WearableMessage(PHONE, WatchLinkPaths.WALK_ANSWER, WatchWalkTransferCodec.encodeAnswer(answer))
                )
            }
            return true
        }

        /** Stages a chunk; the last one makes the walk, which the phone stores unless told otherwise. */
        private fun take(chunk: WatchWalkChunk): WatchWalkAnswer {
            val so = (received[chunk.walkId] ?: ByteArray(0)) + chunk.bytes
            received[chunk.walkId] = so
            if (so.size < chunk.byteCount) return WatchWalkAnswer.Next(chunk.walkId, chunk.digest, chunk.index + 1)
            check(WatchWalkCodec.digest(so) == chunk.digest)
            val walk = checkNotNull(WatchWalkCodec.decode(so))
            // Like the phone, which lets go of what it staged once it answers.
            received.remove(walk.id)
            return verdict?.invoke(walk) ?: WatchWalkAnswer.Stored(walk.id, chunk.digest).also {
                stored[walk.id] = walk
                afterStored()
            }
        }
    }

    /** A new process of the watch's app; the retry, like WorkManager, outlives the last one. */
    fun started(
        testScope: TestScope,
        watchVersion: Long = WATCH_VERSION,
        scope: CoroutineScope = testScope.backgroundScope,
        ioDispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScope.testScheduler)
    ): WatchWalkSender = WatchWalkSender(
        link = phone,
        outbox = outbox,
        retryScheduler = retryScheduler(testScope),
        recordingCheck = recordingCheck,
        appVersion = watchVersion,
        ioDispatcher = ioDispatcher,
        scope = scope
    ).also {
        sender = it
        // The recorder has read its journal and records nothing.
        it.hold(WatchQueueHold.None)
    }

    fun retryScheduler(testScope: TestScope): FakeWatchWalkRetryScheduler {
        if (!::retries.isInitialized) retries = FakeWatchWalkRetryScheduler { testScope.currentTime }
        return retries
    }

    /** Runs the attempts as they come due, until the retry is let go or ends; how many ran. */
    suspend fun runAttemptsWhileArmed(testScope: TestScope): Int {
        var ran = 0
        while (retries.isArmed) {
            advanceUntilDue(testScope)
            runAttemptFor(sender)
            ran += 1
            check(ran <= MAX_ATTEMPTS_IN_A_TEST)
        }
        return ran
    }

    /** Runs [block] in a process of the watch's app started for it, which ends with it. */
    suspend fun <T> inANewProcess(testScope: TestScope, block: suspend (WatchWalkSender) -> T): T {
        val process = CoroutineScope(StandardTestDispatcher(testScope.testScheduler) + Job())
        return try {
            block(started(testScope, scope = process))
        } finally {
            process.cancel()
        }
    }

    /** Moves time on to the armed retry's next attempt. */
    fun advanceUntilDue(testScope: TestScope) {
        while (retries.isArmed && !retries.isDue) testScope.advanceTimeBy(60_000L)
    }

    /** One attempt in [target]'s process, as WorkManager's worker runs it. */
    suspend fun runAttemptFor(target: WatchWalkSender): WatchWalkRetryOutcome {
        var outcome: WatchWalkRetryOutcome? = null
        retries.runAttempt { target.retryInBackground().also { outcome = it }.triesAgain }
        return checkNotNull(outcome)
    }

    fun unavailable(walk: WatchWalk): WatchWalkAnswer =
        WatchWalkAnswer.Unavailable(walk.id, WatchWalkCodec.digest(WatchWalkCodec.encode(walk)))

    fun rejected(walk: WatchWalk, phoneVersion: Long): WatchWalkAnswer =
        WatchWalkAnswer.Rejected(walk.id, WatchWalkCodec.digest(WatchWalkCodec.encode(walk)), phoneVersion)

    /** Thousands of fixes whose figures do not repeat, so the walk is several chunks even gzipped. */
    fun longWalk(): WatchWalk {
        val random = Random(SEED)
        val start = WatchWalkFixtures.START_MILLIS
        val points = (0 until LONG_WALK_POINTS).map { index ->
            RecordingPoint(
                latitude = 47.0 + index * 9.0 / WatchWalkFixtures.METERS_PER_DEGREE + random.nextDouble() * 1e-6,
                longitude = 19.0 + random.nextDouble() * 1e-6,
                timestampEpochMillis = start + (index + 1) * 5_000L,
                horizontalAccuracyMeters = 3.0 + random.nextDouble(),
                elevationMeters = 500.0 + random.nextDouble() * 10.0
            )
        }
        return WatchWalk("long-walk", start, start + (LONG_WALK_POINTS + 1) * 5_000L, null, points)
    }

    companion object {
        const val PHONE = "phone-node"
        const val WATCH_VERSION = 3L
        const val LONG_WALK_POINTS = 6_000
        const val SEED = 93L

        /** How long the watch waits for an answer before it counts a message lost, and a moment. */
        const val ANSWER_WAIT_MILLIS = 21_000L

        /** More attempts than any test's walks could have between them. */
        const val MAX_ATTEMPTS_IN_A_TEST = 3 * WatchWalkBackgroundRetry.MAX_ATTEMPTS
    }
}
