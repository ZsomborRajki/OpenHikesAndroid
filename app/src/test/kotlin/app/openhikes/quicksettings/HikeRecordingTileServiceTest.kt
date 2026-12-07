package app.openhikes.quicksettings

import android.service.quicksettings.Tile
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.HikeRecordingControlState
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.android.FakeLocationFeed
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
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
    fun toggleStartsAndStopsEmptyRecordingAndUpdatesTileState(): Unit = runBlocking {
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        val controller = Robolectric.buildService(HikeRecordingTileService::class.java).create()
        val service = controller.get()

        service.refreshTileFromStore()
        assertThat(service.qsTile.state).isEqualTo(Tile.STATE_INACTIVE)

        service.handleToggleOutcome(QuickSettingsToggleOutcome.Started)
        recordingController.start()
        service.refreshTileFromStore()
        assertThat(recordingController.state.value.isCapturingFixes).isTrue()
        assertThat(service.qsTile.state).isEqualTo(Tile.STATE_ACTIVE)
        assertThat(service.qsTile.label.toString()).isEqualTo("Stop Hike")

        recordingController.discard()
        service.refreshTileFromStore()
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(service.qsTile.state).isEqualTo(Tile.STATE_INACTIVE)

        service.onStopListening()
    }
}
