package app.openhikes.quicksettings

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.location.HikeReminderResumeScreen
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrackJournal
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRecordingControlState
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import app.openhikes.core.testing.android.FakeWidgetUpdateDispatcher
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.widget.TrailGlanceWidget
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowService

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [36],
    application = JourneyApplication_Application::class,
    shadows = [HikeRecordingTileServiceTest.LaunchCapturingShadowTileService::class]
)
class HikeRecordingTileServiceTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var launchConfigHolder: LaunchConfigHolder

    @Inject
    lateinit var widgetSnapshotStore: WidgetSnapshotStore

    @Inject
    lateinit var widgetUpdateDispatcher: FakeWidgetUpdateDispatcher

    @Inject
    lateinit var userSettingsRepository: UserSettingsRepository

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        recordingController.discard()
        (widgetSnapshotStore as? FakeWidgetSnapshotStore)?.reset()
        widgetUpdateDispatcher.reset()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun applyControlStateUpdatesTileLabelsSubtitlesAndStates() {
        val controller = Robolectric.buildService(HikeRecordingTileService::class.java).create()
        val service = controller.get()
        val tile = service.qsTile

        service.applyControlState(HikeRecordingControlState.IDLE)
        assertThat(tile.state).isEqualTo(Tile.STATE_INACTIVE)
        assertThat(tile.label.toString()).isEqualTo("Start Hike")

        service.applyControlState(HikeRecordingControlState.RECORDING)
        assertThat(tile.state).isEqualTo(Tile.STATE_ACTIVE)
        assertThat(tile.label.toString()).isEqualTo("Stop Hike")
        assertThat(tile.subtitle.toString()).isEqualTo("Recording")

        service.applyControlState(HikeRecordingControlState.PAUSED)
        assertThat(tile.state).isEqualTo(Tile.STATE_ACTIVE)
        assertThat(tile.label.toString()).isEqualTo("Stop Hike")
        assertThat(tile.subtitle.toString()).isEqualTo("Paused")

        service.applyControlState(HikeRecordingControlState.SAVE_FAILED)
        assertThat(tile.state).isEqualTo(Tile.STATE_ACTIVE)
        assertThat(tile.label.toString()).isEqualTo("Retry Save")
        assertThat(tile.subtitle.toString()).isEqualTo("Save failed")
        assertThat(tile.contentDescription.toString())
            .isEqualTo("Hike not saved. Open the recording to retry saving.")

        service.applyControlState(HikeRecordingControlState.BUSY)
        assertThat(tile.state).isEqualTo(Tile.STATE_UNAVAILABLE)
        assertThat(tile.label.toString()).isEqualTo("Finishing…")

        service.onStopListening()
    }

    @Test
    fun cachedRetryBeforeFirstRefreshAfterRebindNeverLaunchesStart(): Unit = runBlocking {
        val service = rebindWithCachedRetry()
        val shadow = Shadow.extract<LaunchCapturingShadowTileService>(service)
        val delayedRead = CompletableDeferred<SharedRecordingSnapshot>()
        val slowStore = object : WidgetSnapshotStore by widgetSnapshotStore {
            override suspend fun loadRecording() = delayedRead.await()
        }
        val refresh = launch(start = CoroutineStart.UNDISPATCHED) { service.refreshTileFromStore(slowStore) }
        assertThat(refresh.isCompleted).isFalse()

        service.clickAndAwait()
        assertThat(shadow.launchedPendingIntents).isEmpty()
        assertThat(service.qsTile.label.toString()).isEqualTo("Start Hike")

        // The older read completes last. It must not restore Stop over the newly drawn Start.
        delayedRead.complete(
            SharedRecordingSnapshot(
                sessionId = "rec-old",
                startedAtEpochMillis = clock.nowEpochMillis() - 60_000L,
                distanceMeters = 500.0,
                pointCount = 10,
                polyline = listOf(GeoCoordinate(47.63, 12.86)),
                updatedAtEpochMillis = clock.nowEpochMillis()
            )
        )
        refresh.join()
        assertThat(service.qsTile.label.toString()).isEqualTo("Start Hike")
        service.clickAndAwait()
        assertThat(shadow.launchedPendingIntents.map { it.launchedCommand() })
            .containsExactly(QuickSettingsCommand.START_RECORDING)
    }

    @Test
    fun cachedRetryAfterRebindNeverQueuesAStopBehindUnlock(): Unit = runBlocking {
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        recordingController.start()
        val sessionId = checkNotNull(recordingController.state.value.sessionId)
        val service = rebindWithCachedRetry()
        val shadow = Shadow.extract<LaunchCapturingShadowTileService>(service)
        shadow.locked = true
        shadow.holdsUnlock = true

        service.clickAndAwait()
        assertThat(service.qsTile.label.toString()).isEqualTo("Stop Hike")
        assertThat(shadow.locked).isTrue()
        shadow.finishUnlock()
        service.idleUntil { service.lastClickJob?.isActive == false }

        assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
        assertThat(shadow.launchedPendingIntents).isEmpty()
    }

    private fun rebindWithCachedRetry(): HikeRecordingTileService {
        val old = Robolectric.buildService(HikeRecordingTileService::class.java).create()
        old.get().applyControlState(HikeRecordingControlState.SAVE_FAILED)
        val cached = old.get().qsTile
        old.destroy()

        val service = Robolectric.buildService(HikeRecordingTileService::class.java).create().get()
        Shadow.extract<LaunchCapturingShadowTileService>(service).cachedTile = cached
        assertThat(service.qsTile.label.toString()).isEqualTo("Retry Save")
        return service
    }

    @Test
    fun lockedTileClickRequestsUnlockBeforeStoppingActiveRecording(): Unit = runBlocking {
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        val controller = Robolectric.buildService(HikeRecordingTileService::class.java).create()
        val service = controller.get()

        recordingController.start()
        service.refreshTileFromStore()
        assertThat(service.qsTile.state).isEqualTo(Tile.STATE_ACTIVE)
        assertThat(service.qsTile.label.toString()).isEqualTo("Stop Hike")

        Shadow.extract<LaunchCapturingShadowTileService>(service).locked = true
        assertThat(service.isLocked).isTrue()

        service.clickAndAwait()

        // The unlock clears isLocked before running the deferred callback.
        assertThat(service.isLocked).isFalse()
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(service.qsTile.state).isEqualTo(Tile.STATE_INACTIVE)

        service.onStopListening()
    }

    @Test
    fun aStopThatCannotBeWrittenOpensTheRecordingWithTheReasonIntact(): Unit = runBlocking {
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        val service = Robolectric.buildService(HikeRecordingTileService::class.java).create().get()
        val launches = Shadow.extract<LaunchCapturingShadowTileService>(service).launchedPendingIntents
        recordingController.start()
        emitFix(latitude = 47.71842)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(latitude = 47.71900)
        service.idleUntil { recordingController.stats.value.pointCount >= 2 }
        // The count can lead the queued metadata write. Only Stop should find the temporary file blocked.
        recordingController.flushJournal()
        service.refreshTileFromStore()
        val sessionId = checkNotNull(recordingController.state.value.sessionId)
        val blocked = File(journalDir, "${TrackJournal.METADATA_FILE_NAME}.tmp")
        check(blocked.mkdirs())
        try {
            service.clickAndAwait()
            assertThat(launches.map { it.launchedCommand() })
                .containsExactly(QuickSettingsCommand.OPEN_RECORDING_FAILURE)
            val state = recordingController.state.value
            assertThat(state.sessionId).isEqualTo(sessionId)
            assertThat(state.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(state.failure).isInstanceOf(RecordingFailure.Storage::class.java)
            assertThat(state.canRetrySave).isFalse()
        } finally {
            blocked.delete()
            service.onStopListening()
        }
    }

    @Test
    fun failedTileSaveOpensRecordingRetryScreenAndTileFollowsSuccessfulRetry(): Unit = runBlocking {
        launchConfigHolder.mergeWith { it.copy(failsFirstSave = true) }
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        val service = Robolectric.buildService(HikeRecordingTileService::class.java).create().get()
        val launches = Shadow.extract<LaunchCapturingShadowTileService>(service).launchedPendingIntents

        recordingController.start()
        emitFix(latitude = 47.71842)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(latitude = 47.71900)
        service.idleUntil { recordingController.stats.value.pointCount >= 2 }
        service.refreshTileFromStore()
        assertThat(service.qsTile.label.toString()).isEqualTo("Stop Hike")
        val sessionId = checkNotNull(recordingController.state.value.sessionId)

        // Stop Hike fails its final save: the recording is kept and the tile opens its retry screen.
        service.clickAndAwait()
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.FAILED)
        assertThat(recordingController.state.value.canRetrySave).isTrue()
        assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
        assertThat(launches.map { it.launchedCommand() }).containsExactly(QuickSettingsCommand.OPEN_SAVE_RETRY)
        assertThat(service.qsTile.state).isEqualTo(Tile.STATE_ACTIVE)
        assertThat(service.qsTile.label.toString()).isEqualTo("Retry Save")
        assertThat(service.qsTile.subtitle.toString()).isEqualTo("Save failed")

        // A second tap reopens the retry screen instead of repeating a silent failure.
        service.clickAndAwait()
        assertThat(launches.map { it.launchedCommand() })
            .containsExactly(QuickSettingsCommand.OPEN_SAVE_RETRY, QuickSettingsCommand.OPEN_SAVE_RETRY)
        assertThat(launches.map { HikeReminderResumeScreen.targetOf(Shadows.shadowOf(it).savedIntent) })
            .containsExactly(LiveUpdateActionTarget.Recording(sessionId), LiveUpdateActionTarget.Recording(sessionId))
        assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
        assertThat(recordingController.state.value.canRetrySave).isTrue()

        // Retry Save in the app succeeds, and the listening tile offers a new hike again.
        service.onStartListening()
        assertThat(recordingController.retrySave().isSuccess).isTrue()
        service.idleUntil { service.qsTile.state == Tile.STATE_INACTIVE }
        assertThat(service.qsTile.label.toString()).isEqualTo("Start Hike")

        service.onStopListening()
    }

    @Test
    fun aLaterRetryCannotRetargetAnEarlierPendingIntent(): Unit = runBlocking {
        val service = Robolectric.buildService(HikeRecordingTileService::class.java).create().get()
        val launches = Shadow.extract<LaunchCapturingShadowTileService>(service).launchedPendingIntents

        service.handleToggleOutcome(QuickSettingsToggleOutcome.NeedsSaveRetry("first"))
        service.handleToggleOutcome(QuickSettingsToggleOutcome.NeedsSaveRetry("second"))

        assertThat(launches.map { HikeReminderResumeScreen.targetOf(Shadows.shadowOf(it).savedIntent) })
            .containsExactly(LiveUpdateActionTarget.Recording("first"), LiveUpdateActionTarget.Recording("second"))
            .inOrder()
        service.onStopListening()
    }

    @Test
    fun aLaterDiscardQuestionCannotRetargetAnEarlierPendingIntent(): Unit = runBlocking {
        val service = Robolectric.buildService(HikeRecordingTileService::class.java).create().get()
        val launches = Shadow.extract<LaunchCapturingShadowTileService>(service).launchedPendingIntents

        service.handleToggleOutcome(QuickSettingsToggleOutcome.NeedsDiscardConfirmation("first"))
        service.handleToggleOutcome(QuickSettingsToggleOutcome.NeedsDiscardConfirmation("second"))

        assertThat(launches.map { it.launchedCommand() })
            .containsExactly(QuickSettingsCommand.STOP_DISCARD_PROMPT, QuickSettingsCommand.STOP_DISCARD_PROMPT)
        assertThat(launches.map { HikeReminderResumeScreen.targetOf(Shadows.shadowOf(it).savedIntent) })
            .containsExactly(LiveUpdateActionTarget.Recording("first"), LiveUpdateActionTarget.Recording("second"))
            .inOrder()
        service.onStopListening()
    }

    @Test
    fun tileCommandPendingIntentIsImmutableAndTargetsNonExportedTrampolineActivity() {
        val controller = Robolectric.buildService(HikeRecordingTileService::class.java).create()
        val service = controller.get()
        val pendingIntent = service.buildCommandPendingIntent(QuickSettingsCommand.START_RECORDING, 4101)
        val shadowPendingIntent = Shadows.shadowOf(pendingIntent)

        assertThat(shadowPendingIntent.isImmutable).isTrue()
        assertThat(shadowPendingIntent.savedIntent.component?.className)
            .isEqualTo(QuickSettingsCommandActivity::class.java.name)
        assertThat(shadowPendingIntent.savedIntent.getStringExtra(QuickSettingsCommandActivity.EXTRA_COMMAND))
            .isEqualTo(QuickSettingsCommand.START_RECORDING.wireValue)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val activityInfo = context.packageManager.getActivityInfo(
            ComponentName(context, QuickSettingsCommandActivity::class.java),
            0
        )
        assertThat(activityInfo.exported).isFalse()

        service.onStopListening()
    }

    @Test
    fun coldTileTapOnStaleStopSnapshotClearsRecordingRestoresPinnedTrailAndNeverStarts(): Unit = runBlocking {
        val pinnedHikeId = HikeId("pinned-thumsee")
        val pinnedTrail = SharedTrailSnapshot(
            hikeId = pinnedHikeId,
            title = "Thumsee Loop",
            tintHex = "#34C759FF",
            totalDistanceMeters = 4_200.0,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            updatedAtEpochMillis = clock.nowEpochMillis()
        )
        widgetSnapshotStore.savePinnedTrail(pinnedTrail)
        widgetSnapshotStore.saveRecording(
            SharedRecordingSnapshot(
                sessionId = "rec-stale-a",
                startedAtEpochMillis = clock.nowEpochMillis() - 60_000L,
                distanceMeters = 500.0,
                pointCount = 10,
                polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.631, 12.861)),
                isCapturingFixes = true,
                updatedAtEpochMillis = clock.nowEpochMillis()
            )
        )
        widgetUpdateDispatcher.reset()

        val service = Robolectric.buildService(HikeRecordingTileService::class.java).create().get()
        val launches = Shadow.extract<LaunchCapturingShadowTileService>(service).launchedPendingIntents

        // Cold tile presents Stop Hike and widgets show the stale recording over the pinned trail.
        service.refreshTileFromStore()
        assertThat(service.qsTile.state).isEqualTo(Tile.STATE_ACTIVE)
        assertThat(service.qsTile.label.toString()).isEqualTo("Stop Hike")
        assertThat(loadTrailWidgetData(pinnedHikeId).entry.recording?.sessionId).isEqualTo("rec-stale-a")

        // Tapping Stop Hike settles recovery, clears stale recording, refreshes tile & widgets, and never starts.
        service.clickAndAwait()

        assertThat(launches).isEmpty()
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(widgetSnapshotStore.loadRecording()).isNull()
        assertThat(service.qsTile.state).isEqualTo(Tile.STATE_INACTIVE)
        assertThat(service.qsTile.label.toString()).isEqualTo("Start Hike")
        assertThat(widgetUpdateDispatcher.trailWidgetUpdateCount).isGreaterThan(0)

        val afterPinned = loadTrailWidgetData(pinnedHikeId)
        assertThat(afterPinned.entry.recording).isNull()
        assertThat(afterPinned.entry.trail).isEqualTo(pinnedTrail)

        val afterUnpinnedEmpty = loadTrailWidgetData(pinnedHikeId = null)
        assertThat(afterUnpinnedEmpty.entry.recording).isNull()
        assertThat(afterUnpinnedEmpty.entry.trail).isNull()

        service.onStopListening()
    }

    @Test
    fun lockedStaleStopTapKeepsItsStopWhenTileRedrawsStartDuringUnlock(): Unit = runBlocking {
        widgetSnapshotStore.saveRecording(
            SharedRecordingSnapshot(
                sessionId = "rec-stale-a",
                startedAtEpochMillis = clock.nowEpochMillis() - 60_000L,
                distanceMeters = 500.0,
                pointCount = 10,
                polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.631, 12.861)),
                isCapturingFixes = true,
                updatedAtEpochMillis = clock.nowEpochMillis()
            )
        )
        val service = Robolectric.buildService(HikeRecordingTileService::class.java).create().get()
        val shadow = Shadow.extract<LaunchCapturingShadowTileService>(service)
        service.refreshTileFromStore()
        assertThat(service.qsTile.label.toString()).isEqualTo("Stop Hike")

        // The hiker taps Stop Hike on the lock screen, and the keyguard holds the tap.
        shadow.locked = true
        shadow.holdsUnlock = true
        service.onClick()
        assertThat(service.lastClickJob).isNull()

        // While they unlock, recovery settles with nothing to restore and the tile redraws Start.
        recordingController.recoverOpenSession(automaticallyResume = false)
        service.refreshTileFromStore()
        assertThat(service.qsTile.label.toString()).isEqualTo("Start Hike")

        shadow.finishUnlock()
        val clickJob = checkNotNull(service.lastClickJob)
        service.idleUntil { !clickJob.isActive }

        // The tap was a Stop: it never hands off a Start.
        assertThat(shadow.launchedPendingIntents).isEmpty()
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(recordingController.state.value.sessionId).isNull()
        assertThat(service.qsTile.label.toString()).isEqualTo("Start Hike")
    }

    private suspend fun loadTrailWidgetData(pinnedHikeId: HikeId?) = TrailGlanceWidget.loadWidgetData(
        pinnedHikeId = pinnedHikeId,
        snapshotStore = widgetSnapshotStore,
        settingsRepository = userSettingsRepository,
        clock = clock,
        ioDispatcher = ioDispatcher
    )

    private suspend fun emitFix(latitude: Double) {
        locationFeed.emitFix(
            LocationFix(
                latitude = latitude,
                longitude = 12.83177,
                timestampEpochMillis = clock.nowEpochMillis(),
                horizontalAccuracyMeters = 4.0,
                elevationMeters = 540.0,
                verticalAccuracyMeters = 3.0,
                speedMps = 1.4
            )
        )
    }

    private fun HikeRecordingTileService.clickAndAwait() {
        onClick()
        val clickJob = checkNotNull(lastClickJob)
        idleUntil { !clickJob.isActive }
    }

    private fun HikeRecordingTileService.idleUntil(condition: () -> Boolean) {
        val looper = Shadows.shadowOf(mainLooper)
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_TIMEOUT_SECONDS)
        while (!condition() && System.nanoTime() < deadlineNanos) {
            looper.idle()
        }
        looper.idle()
        assertThat(condition()).isTrue()
    }

    private fun PendingIntent.launchedCommand(): QuickSettingsCommand? = QuickSettingsCommand.fromWireValue(
        Shadows.shadowOf(this).savedIntent.getStringExtra(QuickSettingsCommandActivity.EXTRA_COMMAND)
    )

    /**
     * Records the tile's [PendingIntent] launches, which the framework shadow leaves to the real
     * system binder that an unbound Robolectric tile does not have. Unlike the framework shadow,
     * whose unlock runs its callback at once, an unlock can be held ([holdsUnlock]) until the test
     * finishes it ([finishUnlock]), as the keyguard holds it while the hiker unlocks.
     */
    @Implements(TileService::class)
    class LaunchCapturingShadowTileService : ShadowService() {
        val launchedPendingIntents = mutableListOf<PendingIntent>()
        var locked = false
        var holdsUnlock = false
        private val pendingUnlocks = mutableListOf<Runnable>()
        var cachedTile: Tile? = null
        private val tile: Tile by lazy { Shadow.newInstanceOf(Tile::class.java) }

        @Implementation
        fun getQsTile(): Tile = cachedTile ?: tile

        @Implementation
        fun isLocked(): Boolean = locked

        @Implementation
        fun unlockAndRun(runnable: Runnable?) {
            if (runnable == null) return
            if (holdsUnlock) {
                pendingUnlocks += runnable
            } else {
                locked = false
                runnable.run()
            }
        }

        fun finishUnlock() {
            locked = false
            val unlocked = pendingUnlocks.toList()
            pendingUnlocks.clear()
            unlocked.forEach(Runnable::run)
        }

        @Implementation(minSdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        fun startActivityAndCollapse(pendingIntent: PendingIntent) {
            launchedPendingIntents += pendingIntent
        }
    }

    private companion object {
        const val WAIT_TIMEOUT_SECONDS = 5L
    }
}
