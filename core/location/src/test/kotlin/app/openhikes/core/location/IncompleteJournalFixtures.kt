package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStartHandoff
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher

/** Records a walk with a pause on a launch that opens the library, adds a photo to its draft, and ends there. */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun TestScope.recordActiveWalkWithPhoto(
    journalDir: File,
    clock: TestClock,
    library: LocalFakeHikeRepository
): String {
    val first = launchRecordingEngine(
        UnconfinedTestDispatcher(testScheduler),
        journalDir,
        LibraryStorage.Durable,
        clock,
        library
    )
    return try {
        first.walkWithAPause()
        val activeId = checkNotNull(first.controller.state.value.sessionId)
        first.controller.flushJournal()
        library.addCameraPhoto(
            hikeId = HikeId(activeId),
            rawBytes = byteArrayOf(1, 2, 3),
            capturedAtEpochMillis = clock.now().toEpochMilli(),
            coordinate = null,
            placeId = null,
            saveToSystemLibrary = false
        ).getOrThrow()
        activeId
    } finally {
        first.end()
    }
}

/**
 * Relaunches over [journalDir] and asks for a start from the app, the permission answer, the tile
 * and the foreground handoff: none starts, the journal stays as [expectedFiles] byte for byte, the
 * hike is kept for the hiker, and the draft of [sessionId] keeps its photo.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LongParameterList")
internal suspend fun TestScope.assertIncompleteJournalBlockedAcrossStarts(
    journalDir: File,
    storage: LibraryStorage,
    clock: TestClock,
    library: LocalFakeHikeRepository,
    sessionId: String,
    expectedFiles: Map<String, List<Byte>>,
    context: String
) {
    val relaunched = launchRecordingEngine(UnconfinedTestDispatcher(testScheduler), journalDir, storage, clock, library)
    try {
        val snapshotStore = SyncWidgetStore()
        val coordinator = QuickSettingsRecordingCoordinator(
            recordingController = relaunched.controller,
            trailWalkController = NoTrailWalk(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            snapshotStore = snapshotStore,
            updateDispatcher = SyncWidgetDispatcher(snapshotStore)
        )
        assertWithMessage(context).that(relaunched.controller.hasUnsettledRecording()).isTrue()
        assertThat(coordinator.foregroundStartHandoff()).isEqualTo(RecordingStartHandoff.SHOW_RECORDING)
        relaunched.controller.start()
        relaunched.controller.onPermissionResult(grantedFine = true)
        assertThat(coordinator.toggleRecording()).isEqualTo(QuickSettingsToggleOutcome.NeedsForegroundStart)
        assertThat(coordinator.foregroundStartHandoff()).isEqualTo(RecordingStartHandoff.SHOW_RECORDING)

        val state = relaunched.controller.state.value
        assertThat(state.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(state.sessionId).isNull()
        assertThat(state.keptRecording)
            .isEqualTo(KeptRecording(sessionId = null, waitsFor = KeptRecordingWait.SAVE_RETRY))
        assertThat(relaunched.serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(journalFilesMap(journalDir)).isEqualTo(expectedFiles)
        val draft = checkNotNull(library.getHike(HikeId(sessionId)))
        assertThat(draft.isRecording).isTrue()
        assertThat(draft.photos).hasSize(1)
    } finally {
        relaunched.end()
    }
}

internal fun writeMetadataJson(dir: File, sessionId: String, nowMillis: Long, extraField: String) {
    File(dir, TrackJournal.METADATA_FILE_NAME).writeText(
        """
        {
          "sessionId": "$sessionId",
          "startedAtEpochMillis": $nowMillis,
          "lastUpdatedAtEpochMillis": $nowMillis,
          $extraField
        }
        """.trimIndent()
    )
}

/** Every file in [directory], with its bytes, so a test sees any change at all. */
internal fun journalFilesMap(directory: File): Map<String, List<Byte>> = directory.walkTopDown()
    .filter { it.isFile }
    .associate { it.relativeTo(directory).path to it.readBytes().toList() }

/** No trail walk, ever: these tests are about the recording a Start would replace. */
internal class NoTrailWalk : TrailWalkController {
    override val sessionState = MutableStateFlow(TrailWalkSessionState())
    override val progressState: StateFlow<TrailWalkProgressState> = MutableStateFlow(TrailWalkProgressState())
    override fun activeSeconds(): Double = 0.0
    override suspend fun restoreAtLaunch() = Unit
    override fun selectForegroundHike(hikeId: HikeId) = Unit
    override fun attachForegroundHike(hike: Hike, profile: RouteProfile, generation: Long?) = Unit
    override fun detachForegroundHike(hikeId: HikeId) = Unit
    override suspend fun startByHand(hikeId: HikeId, expectedGeneration: Long?): Boolean = false
    override suspend fun pause(): Boolean = false
    override suspend fun pause(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
    override suspend fun resume(): Boolean = false
    override suspend fun resume(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
    override suspend fun endWalk(expectedWalk: AskedWalkKey?): TrailWalkEnd = TrailWalkEnd.Discarded
    override suspend fun commitSyncedFollow(hikeId: HikeId, enabled: Boolean, commit: suspend () -> Boolean): Boolean =
        commit()

    override suspend fun setAutoFollowEnabled(hikeId: HikeId, enabled: Boolean, expectedGeneration: Long?): Boolean =
        true
    override fun onHikeDeleted(hikeId: HikeId) = Unit
    override fun onHikeRouteChanged(hikeId: HikeId, newRoute: List<RouteCoordinate>) = Unit
    override fun dismissStartNotice() = Unit
    override fun keepFollowingAfterOffTrail(expectedWalk: AskedWalkKey?) = Unit
    override fun consumeLastEndedWalk() = Unit
    override fun onLocationPermissionDenied(hasCoarse: Boolean) = Unit
    override fun dismissPermissionIssue() = Unit
    override suspend fun setJunctionWarningsEnabled(enabled: Boolean) = true
    override fun onAppForegrounded() = Unit
}
