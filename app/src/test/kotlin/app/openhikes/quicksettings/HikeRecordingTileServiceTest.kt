package app.openhikes.quicksettings

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.HikeRecordingControlState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.android.FakeLocationFeed
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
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

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = HiltTestApplication::class)
class HikeRecordingTileServiceTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var locationFeed: FakeLocationFeed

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

        service.applyControlState(HikeRecordingControlState.BUSY)
        assertThat(tile.state).isEqualTo(Tile.STATE_UNAVAILABLE)
        assertThat(tile.label.toString()).isEqualTo("Finishing…")

        service.onStopListening()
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

        Shadows.shadowOf(service).setLocked(true)
        assertThat(service.isLocked).isTrue()

        service.onClick()
        val clickJob = checkNotNull(service.lastClickJob)
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (clickJob.isActive && System.nanoTime() < deadlineNanos) {
            Shadows.shadowOf(service.mainLooper).idle()
        }
        Shadows.shadowOf(service.mainLooper).idle()

        // ShadowTileService.unlockAndRun clears isLocked before running the deferred callback.
        assertThat(service.isLocked).isFalse()
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(service.qsTile.state).isEqualTo(Tile.STATE_INACTIVE)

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
}
