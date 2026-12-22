package app.openhikes.watch

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.location.QuickSettingsRecordingCoordinator
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WatchCommandOutcome
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchMirrorPublication
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.core.model.WatchRecordingCommand
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import app.openhikes.core.testing.android.FakeWidgetUpdateDispatcher
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchRecordingMirrorTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(WATCH))
    }
    private val recording = FakeRecordingController()
    private val settings = FakeUserSettingsRepository(
        UserSettings(units = RegionalUnits(distance = DistanceUnit.IMPERIAL))
    )

    /** How far the phone's wall clock was changed since the test began. */
    private var wallClockChangeMillis = 0L

    private fun TestScope.startMirror(messageLink: WearableMessageLink = link) {
        val clock = object : OpenHikesClock {
            override fun now(): Instant =
                Instant.ofEpochMilli(BASE_EPOCH_MILLIS + testScheduler.currentTime + wallClockChangeMillis)

            override fun monotonicMillis(): Long = testScheduler.currentTime
        }
        val widgetStore = FakeWidgetSnapshotStore()
        WatchRecordingMirror(
            link = messageLink,
            recordingController = recording,
            stopCoordinator = QuickSettingsRecordingCoordinator(
                recordingController = recording,
                trailWalkController = FakeTrailWalkController(),
                launchConfigHolder = LaunchConfigHolder(LaunchConfig(disableAutomaticRecovery = true)),
                snapshotStore = widgetStore,
                updateDispatcher = FakeWidgetUpdateDispatcher(widgetStore)
            ),
            userSettingsRepository = settings,
            clock = clock,
            applicationScope = backgroundScope
        ).start()
        runCurrent()
    }

    private fun pushes(): List<WatchPhoneRecording> =
        link.sentTo(WatchLinkPaths.RECORDING).map { checkNotNull(WatchLinkCodec.decodeRecording(it.payload)) }

    private fun outcomes(): List<WatchCommandOutcome> =
        link.sentTo(WatchLinkPaths.COMMAND_OUTCOME).map { checkNotNull(WatchLinkCodec.decodeOutcome(it.payload)) }

    private suspend fun press(
        action: WatchRecordingAction,
        id: String,
        recordingToken: String? = recording.state.value.sessionId,
        from: String = WATCH
    ) = link.deliver(
        sourceNodeId = from,
        path = WatchLinkPaths.COMMAND,
        payload = WatchLinkCodec.encodeCommand(
            WatchRecordingCommand(id = id, action = action, recordingToken = recordingToken)
        )
    )

    private suspend fun watchLooks() =
        link.deliver(WATCH, WatchLinkPaths.RECORDING_REQUEST, WatchLinkCodec.encodeRecordingRequest())

    private fun walk(distanceMeters: Double) {
        recording.emitStats(RecordingStatsSnapshot(distanceMeters = distanceMeters, pointCount = 3))
    }

    @Test
    fun anIdlePhoneSaysNothingAndAStartedHikeReachesTheWatchAtOnce() = runTest {
        startMirror()
        assertThat(link.sent).isEmpty()

        recording.start()
        runCurrent()

        val push = pushes().single()
        assertThat(push.state).isEqualTo(WatchPhoneRecordingState.RECORDING)
        assertThat(push.distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
        assertThat(link.sent.single().nodeId).isEqualTo(WATCH)
    }

    @Test
    fun theNextReadingUsesTheNewRegionWithoutRestartingTheRecording() = runTest {
        startMirror()
        recording.start()
        walk(120.0)
        runCurrent()
        assertThat(pushes().last().distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
        link.clearSent()

        settings.changeRegionalUnits(RegionalUnits(distance = DistanceUnit.METRIC))
        runCurrent()
        watchLooks()
        runCurrent()

        val reading = pushes().last()
        assertThat(reading.distanceUnit).isEqualTo(DistanceUnit.METRIC)
        assertThat(reading.distanceMeters).isEqualTo(120.0)
    }

    @Test
    fun aWatchThatAsksGetsTheReadingAndFiguresAtTheFloorUntilItsLeaseEnds() = runTest {
        startMirror()
        recording.start()
        walk(120.0)
        runCurrent()
        link.clearSent()

        advanceTimeBy(WatchMirrorPublication.UPDATE_FLOOR_MILLIS + 1)
        walk(240.0)
        advanceTimeBy(WatchMirrorPublication.UPDATE_FLOOR_MILLIS)
        assertThat(pushes()).isEmpty()

        watchLooks()
        runCurrent()
        assertThat(pushes().single().distanceMeters).isEqualTo(240.0)

        walk(400.0)
        advanceTimeBy(WatchMirrorPublication.UPDATE_FLOOR_MILLIS * 2)
        runCurrent()
        assertThat(pushes().last().distanceMeters).isEqualTo(400.0)

        link.clearSent()
        advanceTimeBy(WatchMirrorPublication.WATCHING_LEASE_MILLIS)
        walk(900.0)
        advanceTimeBy(WatchMirrorPublication.UPDATE_FLOOR_MILLIS * 3)
        runCurrent()
        assertThat(pushes()).isEmpty()
    }

    @Test
    fun aWatchStillGetsAndKeepsFiguresAndTheStopAfterThePhonesClockIsChanged() = runTest {
        startMirror()
        for (change in listOf(-3_600_000L, 3_600_000L)) {
            recording.start()
            walk(100.0)
            runCurrent()
            watchLooks()
            runCurrent()
            wallClockChangeMillis += change
            val sentBefore = pushes().size

            walk(240.0)
            advanceTimeBy(WatchMirrorPublication.UPDATE_FLOOR_MILLIS + 1)
            runCurrent()
            assertThat(pushes().size).isEqualTo(sentBefore + 1)
            assertThat(watchHolds()?.distanceMeters).isEqualTo(240.0)

            press(WatchRecordingAction.PAUSE, id = "p$change")
            runCurrent()
            assertThat(outcomes().last().recording.updatedAtEpochMillis)
                .isGreaterThan(pushes().dropLast(1).last().updatedAtEpochMillis)
            assertThat(watchHolds()?.state).isEqualTo(WatchPhoneRecordingState.PAUSED)

            recording.discardSession(checkNotNull(recording.state.value.sessionId))
            runCurrent()
            assertThat(watchHolds()?.state).isEqualTo(WatchPhoneRecordingState.IDLE)
        }
    }

    /** What a watch that received every push holds. */
    private fun watchHolds(): WatchPhoneRecording? =
        pushes().fold(WatchPhoneLinkState()) { link, reading -> link.received(reading, 0L) }.held?.recording

    @Test
    fun aWatchThatAsksWhileThePhoneIsIdleIsToldNothingIsRecording() = runTest {
        startMirror()

        watchLooks()
        runCurrent()

        val idle = pushes().single()
        assertThat(idle.state).isEqualTo(WatchPhoneRecordingState.IDLE)
        assertThat(idle.recordingEnded).isFalse()
        assertThat(link.sent.single().nodeId).isEqualTo(WATCH)
    }

    @Test
    fun aRecordingEndsEvenWhenTheWatchNeverReceivedAnActivePush() = runTest {
        startMirror()
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, emptyList())
        recording.start()
        val session = checkNotNull(recording.state.value.sessionId)
        runCurrent()
        assertThat(pushes()).isEmpty()

        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(WATCH))
        recording.discardSession(session)
        runCurrent()

        val stopped = pushes().single()
        assertThat(stopped.state).isEqualTo(WatchPhoneRecordingState.IDLE)
        assertThat(stopped.recordingEnded).isTrue()

        watchLooks()
        runCurrent()
        assertThat(pushes().last().recordingEnded).isFalse()
    }

    @Test
    fun aStoppedPushDoesNotAnnounceIdleIfThePhoneRestartsWhileFindingTheWatch() = runTest {
        val peerFound = CompletableDeferred<Unit>()
        var stallDiscovery = false
        startMirror(object : WearableMessageLink by link {
            override suspend fun nearbyPeers(capability: String): List<String> {
                if (stallDiscovery) peerFound.await()
                return link.nearbyPeers(capability)
            }
        })
        recording.start()
        val firstSession = checkNotNull(recording.state.value.sessionId)
        runCurrent()
        link.clearSent()

        stallDiscovery = true
        recording.discardSession(firstSession)
        runCurrent()
        recording.start()
        peerFound.complete(Unit)
        runCurrent()

        val current = pushes().single()
        assertThat(current.state).isEqualTo(WatchPhoneRecordingState.RECORDING)
        assertThat(current.recordingToken).isEqualTo(recording.state.value.sessionId)
    }

    @Test
    fun aWatchNoLongerNearbyIsNeitherAnsweredNorObeyed() = runTest {
        startMirror()
        recording.start()
        walk(500.0)
        runCurrent()
        link.clearSent()
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, emptyList())

        watchLooks()
        press(WatchRecordingAction.PAUSE, id = "p1")
        runCurrent()

        assertThat(link.sent).isEmpty()
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
    }

    @Test
    fun aWalkThatKeepsMovingWithNobodyLookingStillGetsItsKeepalive() = runTest {
        startMirror()
        recording.start()
        walk(100.0)
        runCurrent()
        link.clearSent()

        var meters = 100.0
        repeat((WatchMirrorPublication.KEEPALIVE_MILLIS / WatchMirrorPublication.UPDATE_FLOOR_MILLIS).toInt()) {
            meters += 50.0
            walk(meters)
            advanceTimeBy(WatchMirrorPublication.UPDATE_FLOOR_MILLIS)
        }
        runCurrent()

        assertThat(pushes().single().distanceMeters).isEqualTo(meters)
    }

    @Test
    fun aPressMadeOnAnotherRecordingIsRefusedAndActsOnNothing() = runTest {
        startMirror()
        recording.start()
        val first = checkNotNull(recording.state.value.sessionId)
        recording.discardSession(first)
        recording.start()
        walk(500.0)
        runCurrent()

        press(WatchRecordingAction.STOP, id = "s1", recordingToken = first)
        press(WatchRecordingAction.PAUSE, id = "p1", recordingToken = null)
        runCurrent()

        assertThat(recording.stopCount).isEqualTo(0)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(outcomes().map { it.refusal }).containsExactly(
            WatchCommandRefusal.RECORDING_CHANGED,
            WatchCommandRefusal.RECORDING_CHANGED
        )
        assertThat(pushes().last().recordingToken).isEqualTo(recording.state.value.sessionId)
    }

    @Test
    fun pauseAndResumeFromTheWatchDriveThatSessionAndAnswerWithTheNewState() = runTest {
        startMirror()
        recording.start()
        walk(500.0)
        runCurrent()

        press(WatchRecordingAction.PAUSE, id = "p1")
        runCurrent()

        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        val paused = outcomes().single()
        assertThat(paused.commandId).isEqualTo("p1")
        assertThat(paused.refusal).isNull()
        assertThat(paused.recording.state).isEqualTo(WatchPhoneRecordingState.PAUSED)
        assertThat(pushes().last().state).isEqualTo(WatchPhoneRecordingState.PAUSED)

        press(WatchRecordingAction.RESUME, id = "r1")
        runCurrent()

        assertThat(recording.resumeCount).isEqualTo(1)
        assertThat(outcomes().last().recording.state).isEqualTo(WatchPhoneRecordingState.RECORDING)
    }

    @Test
    fun aResumeAndroidRefusesSendsTheHikerToThePhoneAndTheNextOneIsStillTaken() = runTest {
        startMirror()
        recording.start()
        walk(500.0)
        recording.pause()
        runCurrent()

        recording.refusesNextResume = true
        press(WatchRecordingAction.RESUME, id = "r1")
        runCurrent()

        val refused = outcomes().single()
        assertThat(refused.refusal).isEqualTo(WatchCommandRefusal.FINISH_ON_PHONE)
        assertThat(refused.recording.state).isEqualTo(WatchPhoneRecordingState.PAUSED)
        assertThat(refused.recording.recordingToken).isEqualTo(recording.state.value.sessionId)

        press(WatchRecordingAction.RESUME, id = "r2")
        runCurrent()

        assertThat(outcomes().last().refusal).isNull()
        assertThat(outcomes().last().recording.state).isEqualTo(WatchPhoneRecordingState.RECORDING)
    }

    @Test
    fun stopFromTheWatchSavesAWalkedHikeLikeTheQuickSettingsTile() = runTest {
        startMirror()
        recording.start()
        recording.emitTrace(
            RecordingTraceSnapshot(points = listOf(RouteCoordinate(47.0, 11.0), RouteCoordinate(47.001, 11.001)))
        )
        walk(150.0)
        runCurrent()

        press(WatchRecordingAction.STOP, id = "s1")
        runCurrent()

        assertThat(recording.stopCount).isEqualTo(1)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        val stopped = outcomes().single()
        assertThat(stopped.refusal).isNull()
        assertThat(stopped.recording.state).isEqualTo(WatchPhoneRecordingState.IDLE)
        val stopPush = pushes().last()
        assertThat(stopPush.state).isEqualTo(WatchPhoneRecordingState.IDLE)
        assertThat(stopPush.recordingEnded).isTrue()
        assertThat(stopped.recording.recordingEnded).isFalse()

        watchLooks()
        runCurrent()
        assertThat(pushes().last().recordingEnded).isFalse()
    }

    /**
     * A phone launch that could not open its hike library keeps the stopped hike to save later:
     * the recording ends, and the watch is told it was kept rather than saved.
     */
    @Test
    fun stopFromTheWatchOnAPhoneThatCannotOpenItsLibraryIsToldTheHikeIsKept() = runTest {
        startMirror()
        recording.keepsStopsUnsaved = true
        recording.start()
        recording.emitTrace(
            RecordingTraceSnapshot(points = listOf(RouteCoordinate(47.0, 11.0), RouteCoordinate(47.001, 11.001)))
        )
        walk(150.0)
        runCurrent()

        press(WatchRecordingAction.STOP, id = "s1")
        runCurrent()

        assertThat(recording.stopCount).isEqualTo(1)
        assertThat(recording.state.value.keptRecording).isNotNull()
        val kept = outcomes().single()
        assertThat(kept.refusal).isEqualTo(WatchCommandRefusal.KEPT_UNSAVED)
        assertThat(kept.recording.state).isEqualTo(WatchPhoneRecordingState.IDLE)
        assertThat(pushes().last().state).isEqualTo(WatchPhoneRecordingState.IDLE)
    }

    @Test
    fun stopFromTheWatchNeverDiscardsAShortHikeWithKeepsakes() = runTest {
        startMirror()
        recording.holdsKeepsakesForStop = true
        recording.start()
        runCurrent()

        press(WatchRecordingAction.STOP, id = "s1")
        runCurrent()

        assertThat(recording.discardCount).isEqualTo(0)
        assertThat(recording.state.value.isActive).isTrue()
        val refused = outcomes().single()
        assertThat(refused.refusal).isEqualTo(WatchCommandRefusal.FINISH_ON_PHONE)
        assertThat(refused.recording.state).isEqualTo(WatchPhoneRecordingState.RECORDING)
    }

    @Test
    fun aPressWithNothingRecordingIsRefusedAndAMalformedOneIsIgnored() = runTest {
        startMirror()

        link.deliver(WATCH, WatchLinkPaths.COMMAND, """{"schemaVersion":1,"id":"x","action":"start"}""".toByteArray())
        press(WatchRecordingAction.PAUSE, id = "p1")
        runCurrent()

        val refused = outcomes().single()
        assertThat(refused.commandId).isEqualTo("p1")
        assertThat(refused.refusal).isEqualTo(WatchCommandRefusal.NO_ACTIVE_RECORDING)
        assertThat(refused.recording.state).isEqualTo(WatchPhoneRecordingState.IDLE)
        assertThat(recording.pauseCount).isEqualTo(0)
    }

    private companion object {
        const val WATCH = "watch-node"
        const val BASE_EPOCH_MILLIS = 1_781_510_400_000L
    }
}
