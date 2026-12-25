package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.KeptRecording
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Where a tap on the map's Record leaves its start, and that each is acted on once. */
@RunWith(RobolectricTestRunner::class)
class MapRecordingStartTest {
    private val recorder = FakeRecordingController()
    private val entry = RecordingEntryCoordinator()
    private val location = FakeLocationFeed()
    private val seed = RecordingSeed(startedAtEpochMillis = 1_000L, points = emptyList())

    @Test
    fun withPreciseLocationTheRecorderHasTheStartBeforeTheTapReturns() = runTest {
        val start = mapStart()

        start.startAndShow(seed)

        assertThat(recorder.startSeeds).containsExactly(seed)
        assertThat(entry.pendingAutoStart.value).isFalse()
        assertThat(start.screenRequest.value).isEqualTo(ProceedToRecordingRequest(token = 1L))
    }

    @Test
    fun aSecondTapOnlyShowsTheFirstOnesStart() = runTest {
        val start = mapStart()
        recorder.isStartPending = true
        start.startAndShow(null)
        assertThat(recorder.startCount).isEqualTo(0)

        recorder.isStartPending = false
        start.startAndShow(null)
        start.startAndShow(null)

        assertThat(recorder.startCount).isEqualTo(1)
        assertThat(entry.pendingAutoStart.value).isFalse()
        assertThat(start.screenRequest.value).isEqualTo(ProceedToRecordingRequest(token = 3L))
    }

    @Test
    fun aHikeKeptUnsavedIsShownAndNothingStarts() = runTest {
        recorder.setSessionState(RecordingSessionState(keptRecording = KeptRecording(sessionId = "kept")))
        val start = mapStart()

        start.startAndShow(null)
        location.setPermission(LocationPermissionStatus.DENIED)
        start.startAndShow(null)

        assertThat(recorder.startCount).isEqualTo(0)
        assertThat(entry.pendingAutoStart.value).isFalse()
        assertThat(start.screenRequest.value).isNotNull()
    }

    @Test
    fun withoutPreciseLocationTheRecordingScreenIsLeftTheStartOnce() = runTest {
        for (status in listOf(LocationPermissionStatus.DENIED, LocationPermissionStatus.GRANTED_COARSE)) {
            location.setPermission(status)
            val start = mapStart()

            repeat(2) { start.startAndShow(seed) }

            assertThat(recorder.startCount).isEqualTo(0)
            assertThat(checkNotNull(entry.consumeAutoStartRequest()).seed).isEqualTo(seed)
            assertThat(entry.consumeAutoStartRequest()).isNull()
        }
    }

    @Test
    fun aSimulatedWalkNeedsNoPermission() = runTest {
        location.setPermission(LocationPermissionStatus.DENIED)

        mapStart(LaunchConfig(enableSimulatedLocation = true)).startAndShow(null)

        assertThat(recorder.startCount).isEqualTo(1)
    }

    /** Otherwise a link that opens the screen later, which any app can send, would start the recording. */
    @Test
    fun aStartWhoseScreenClosedBeforeItCameToItIsOver() = runTest {
        location.setPermission(LocationPermissionStatus.DENIED)
        val start = mapStart()
        start.startAndShow(null)
        start.onScreensShown(listOf(MapHomeRoute))
        assertThat(entry.pendingAutoStart.value).isTrue()

        start.openScreen()
        assertThat(entry.pendingAutoStart.value).isTrue()
        start.onScreensShown(listOf(MapHomeRoute))

        assertThat(entry.pendingAutoStart.value).isFalse()
    }

    /** Back can close the screen before the shell came to say that it was open. */
    @Test
    fun aScreenClosedBeforeItWasEverShownEndsItsStartToo() = runTest {
        location.setPermission(LocationPermissionStatus.DENIED)
        val start = mapStart()
        start.startAndShow(null)

        start.consumeScreenRequest(checkNotNull(start.screenRequest.value).token)
        start.onScreensShown(listOf(MapHomeRoute))

        assertThat(entry.pendingAutoStart.value).isFalse()
    }

    @Test
    fun aMapThatIsGoneTakesItsOwnStartWithItAndNoOtherSurfaces() = runTest {
        location.setPermission(LocationPermissionStatus.DENIED)
        mapStart().apply { startAndShow(null) }.onShellGone()
        assertThat(entry.pendingAutoStart.value).isFalse()

        val replaced = mapStart().apply { startAndShow(null) }
        val tiles = entry.requestAutoStart()
        replaced.onShellGone()
        assertThat(entry.consumeAutoStartRequest()).isSameInstanceAs(tiles)
    }

    @Test
    fun aRequestFromAnotherShellIsLeftAloneWhenThisScreenCloses() = runTest {
        val start = mapStart()
        entry.requestAutoStart()

        start.onScreensShown(listOf(MapHomeRoute, RecordingRoute))
        start.onScreensShown(listOf(MapHomeRoute))

        assertThat(entry.pendingAutoStart.value).isTrue()
    }

    /** *Record Instead* whose start failed can be tried again only while its screen is open. */
    @Test
    fun theWalkOfAFailedStartIsLetGoOfWithTheScreenThatOffersTheRetry() = runTest {
        recorder.grantedFinePermission = false
        val start = mapStart()
        start.startAndShow(seed)
        start.openScreen()
        assertThat(recorder.unclaimedSeed).isEqualTo(seed)

        start.onScreensShown(listOf(MapHomeRoute))

        assertThat(recorder.unclaimedSeed).isNull()
    }

    /** The recorder has published the failure by then, and no screen is left to catch what it throws. */
    @Test
    fun aStartThatBreaksOffDoesNotEndTheApp() = runTest {
        val broken = object : RecordingController by recorder {
            override suspend fun start(carrying: RecordingSeed?): Unit = throw NoRoomException()
        }

        mapStart(recorder = broken).startAndShow(null)

        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    private fun MapRecordingStart.openScreen() {
        consumeScreenRequest(checkNotNull(screenRequest.value).token)
        onScreensShown(listOf(MapHomeRoute, RecordingRoute))
    }

    private fun TestScope.mapStart(
        launchConfig: LaunchConfig = LaunchConfig.Production,
        recorder: RecordingController = this@MapRecordingStartTest.recorder
    ): MapRecordingStart = MapRecordingStart(
        recordingController = recorder,
        entryCoordinator = entry,
        locationFeed = location,
        launchConfigHolder = LaunchConfigHolder(launchConfig),
        scope = this
    )

    private class NoRoomException : RuntimeException("database or disk is full")
}
