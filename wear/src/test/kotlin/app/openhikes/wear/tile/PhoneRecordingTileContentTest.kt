package app.openhikes.wear.tile

import android.app.Application
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchCommandWait
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.ui.PhoneRecordingWireHarness
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class PhoneRecordingTileContentTest {
    private val resources: Resources = ApplicationProvider.getApplicationContext<Application>().resources

    private fun held(
        state: WatchPhoneRecordingState,
        trail: String? = "Rinnkendlsteig",
        stale: Boolean = false,
        meters: Double = 5_430.0
    ) = WatchPhoneLinkState().received(
        WatchPhoneRecording(
            state = state,
            elapsedSeconds = 3_900.0,
            distanceMeters = meters,
            distanceUnit = DistanceUnit.METRIC,
            trailName = trail,
            isTrailNameStale = stale,
            updatedAtEpochMillis = 1L
        ),
        atMonotonicMillis = 0L
    )

    @Test
    fun aNewPhoneRecordingBeforeTheButtonIsIssuedDoesNotRetargetIt() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, "original")
        val content = PhoneRecordingTileContent.from(resources, harness.repository.state.value, DistanceUnit.METRIC, 0L)

        harness.deliver(WatchPhoneRecordingState.PAUSED, "replacement")
        assertThat(harness.repository.state.value.held?.recording?.recordingToken).isEqualTo("replacement")
        val tokens = TileClickTokens()
        val press = tokens.consume(checkNotNull(tokens.issueFor(content)))

        assertThat(press).isEqualTo(TileClickTokens.IssuedPress(WatchRecordingAction.PAUSE, "original"))
    }

    @Test
    fun aRecordingHikeShowsItsClockDistanceTrailAndPause() {
        val content = PhoneRecordingTileContent.from(
            resources,
            held(WatchPhoneRecordingState.RECORDING),
            DistanceUnit.METRIC,
            60_000L
        )

        assertThat(content.title).isEqualTo("On phone")
        assertThat(content.headline).isEqualTo("1\u00A0h 06\u00A0min")
        assertThat(content.detail).isEqualTo("5.4\u00A0km")
        assertThat(content.trail).isEqualTo("Rinnkendlsteig")
        assertThat(content.primaryAction).isEqualTo(WatchRecordingAction.PAUSE)
        assertThat(content.primaryLabel).isEqualTo("Pause")
        assertThat(content.primaryDescription).isEqualTo("Pause recording on your phone")
        assertThat(content.isClockRunning).isTrue()
        assertThat(content.watchWalkId).isNull()
        assertThat(content.spoken)
            .isEqualTo("Recording on your phone, 1 hour 6 minutes, 5.4 kilometers, Rinnkendlsteig")
    }

    /**
     * The unit asked for is the one drawn and the one read, whatever unit came with the reading: a hiker
     * who walks in miles never sees `3.4 mi` and hears kilometers, nor sees feet and hears meters.
     */
    @Test
    fun aHikeInMilesIsDrawnAndReadInMilesAndFeet() {
        val long = PhoneRecordingTileContent.from(
            resources,
            held(WatchPhoneRecordingState.RECORDING, meters = 5_430.0),
            DistanceUnit.IMPERIAL,
            0L
        )
        val short = PhoneRecordingTileContent.from(
            resources,
            held(WatchPhoneRecordingState.PAUSED, meters = 140.0),
            DistanceUnit.IMPERIAL,
            0L
        )

        assertThat(long.detail).isEqualTo("3.4\u00A0mi")
        assertThat(long.spoken).isEqualTo("Recording on your phone, 1 hour 5 minutes, 3.4 miles, Rinnkendlsteig")
        assertThat(short.detail).isEqualTo("459\u00A0ft")
        assertThat(short.spoken).isEqualTo("Paused on your phone, 1 hour 5 minutes, 459 feet, Rinnkendlsteig")
    }

    @Test
    fun aPausedHikeOffersResumeAndHedgesAStaleTrail() {
        val content = PhoneRecordingTileContent.from(
            resources,
            held(WatchPhoneRecordingState.PAUSED, stale = true),
            distanceUnit = DistanceUnit.METRIC,
            nowMonotonicMillis = 600_000L
        )

        assertThat(content.title).isEqualTo("Phone paused")
        assertThat(content.headline).isEqualTo("1\u00A0h 05\u00A0min")
        assertThat(content.detail).isEqualTo("5.4\u00A0km")
        assertThat(content.trail).isEqualTo("Last on Rinnkendlsteig")
        assertThat(content.primaryAction).isEqualTo(WatchRecordingAction.RESUME)
        assertThat(content.isClockRunning).isFalse()
        assertThat(content.spoken)
            .isEqualTo("Paused on your phone, 1 hour 5 minutes, 5.4 kilometers, Last on Rinnkendlsteig")
    }

    @Test
    fun aWaitingPressShowsProgressAndOpensTheAppInstead() {
        val state = held(WatchPhoneRecordingState.RECORDING)
        val (wait, _) = checkNotNull(state.wait.press(WatchRecordingAction.PAUSE, id = "p", recordingToken = "s"))

        val content = PhoneRecordingTileContent.from(resources, state.copy(wait = wait), DistanceUnit.METRIC, 0L)

        assertThat(content.primaryAction).isNull()
        assertThat(content.primaryLabel).isEqualTo("Pausing…")
        // The button now opens the app: it is read as the state it shows, then as what it does.
        assertThat(content.primaryDescription).isEqualTo("Pausing…, Open")
    }

    @Test
    fun aRefusalReplacesTheFiguresUntilRead() {
        val state = held(WatchPhoneRecordingState.RECORDING)
            .copy(wait = WatchCommandWait(refusal = WatchCommandRefusal.FINISH_ON_PHONE))

        val content = PhoneRecordingTileContent.from(resources, state, DistanceUnit.METRIC, 0L)

        assertThat(content.detail).isEqualTo("Finish this hike on your phone.")
        assertThat(content.trail).isNull()
        assertThat(content.spoken)
            .isEqualTo("Recording on your phone, 1 hour 5 minutes, Finish this hike on your phone.")
    }

    @Test
    fun withoutAHikeTheTileExplainsAndOpensTheApp() {
        val notRecording = PhoneRecordingTileContent.from(
            resources,
            WatchPhoneLinkState().checking(0L).silent(0L),
            DistanceUnit.METRIC,
            0L
        )
        val away = PhoneRecordingTileContent.from(resources, WatchPhoneLinkState().phoneLost(), DistanceUnit.METRIC, 0L)

        assertThat(notRecording.title).isEqualTo("OpenHikes")
        assertThat(notRecording.headline)
            .isEqualTo("Start recording in OpenHikes on your phone, and it’ll show up here.")
        assertThat(notRecording.primaryAction).isNull()
        assertThat(notRecording.primaryLabel).isEqualTo("Open")
        assertThat(away.title).isEqualTo("OpenHikes")
        assertThat(away.headline).isEqualTo("Bring your phone closer to see its hike here.")
        assertThat(away.detail).isNull()
        assertThat(notRecording.spoken)
            .isEqualTo("OpenHikes, Start recording in OpenHikes on your phone, and it’ll show up here.")
        assertThat(away.spoken).isEqualTo("OpenHikes, Bring your phone closer to see its hike here.")
    }

    @Test
    fun theWatchsOwnHikeSaysItIsOnTheWatchAndOutranksThePhones() {
        val walk = WatchRecordingFixtures.active(
            walkId = "walk-1",
            distanceMeters = 5_430.0,
            trailName = "Rinnkendlsteig"
        )

        val content = PhoneRecordingTileContent.from(
            resources = resources,
            watch = walk,
            state = held(WatchPhoneRecordingState.RECORDING),
            distanceUnit = DistanceUnit.METRIC,
            nowMonotonicMillis = 0L,
            nowEpochMillis = WatchRecordingFixtures.START_MILLIS + 3_146_000L
        )

        assertThat(content.title).isEqualTo("On watch")
        assertThat(content.headline).isEqualTo("1\u00A0h 05\u00A0min")
        assertThat(content.detail).isEqualTo("5.4\u00A0km")
        assertThat(content.trail).isEqualTo("Rinnkendlsteig")
        assertThat(content.primaryAction).isEqualTo(WatchRecordingAction.PAUSE)
        assertThat(content.primaryDescription).isEqualTo("Pause recording on this watch")
        assertThat(content.watchWalkId).isEqualTo("walk-1")
        assertThat(content.isClockRunning).isTrue()
        assertThat(content.spoken)
            .isEqualTo("Recording on this watch, 1 hour 5 minutes, 5.4 kilometers, Rinnkendlsteig")
    }

    @Test
    fun aPausedWatchHikeOffersResumeWithItsClockStill() {
        val walk = WatchRecordingFixtures.active(isPaused = true)

        val content = PhoneRecordingTileContent.fromWatch(
            resources,
            walk,
            DistanceUnit.METRIC,
            nowEpochMillis =
            Long.MAX_VALUE / 2
        )

        assertThat(content.title).isEqualTo("Watch paused")
        assertThat(content.headline).isEqualTo("12\u00A0min")
        assertThat(content.primaryAction).isEqualTo(WatchRecordingAction.RESUME)
        assertThat(content.primaryDescription).isEqualTo("Resume recording on this watch")
        assertThat(content.isClockRunning).isFalse()
        assertThat(content.spoken).isEqualTo("Paused on this watch, 12 minutes, 0 meters")
    }

    @Test
    fun aWatchHikeThatPausedItselfSaysSoAndOffersResume() {
        val walk = WatchRecordingFixtures.active(isAutoPaused = true)

        val content = PhoneRecordingTileContent.fromWatch(
            resources,
            walk,
            DistanceUnit.METRIC,
            nowEpochMillis =
            Long.MAX_VALUE / 2
        )

        assertThat(content.title).isEqualTo("Auto-paused")
        assertThat(content.primaryAction).isEqualTo(WatchRecordingAction.RESUME)
        assertThat(content.isClockRunning).isFalse()
        assertThat(content.spoken).isEqualTo("Auto-paused, On this watch, 12 minutes, 0 meters")
    }

    @Test
    fun aWatchHikePausedForEndedLocationOpensTheAppToResume() {
        val walk = WatchRecordingFixtures.active(isPaused = true).copy(locationUnavailable = true)

        val content = PhoneRecordingTileContent.fromWatch(
            resources,
            walk,
            DistanceUnit.METRIC,
            nowEpochMillis =
            Long.MAX_VALUE / 2
        )

        assertThat(content.title).isEqualTo("Watch paused")
        assertThat(content.primaryAction).isNull()
        assertThat(content.primaryLabel).isEqualTo("Open")
        assertThat(content.opensWatchWalk).isTrue()
        assertThat(content.isClockRunning).isFalse()
    }

    @Test
    fun aWatchHikePausedWithTheStorageFullOpensTheAppThatSaysSo() {
        val walk = WatchRecordingFixtures.active(isPaused = true).copy(storageFull = true)

        val content = PhoneRecordingTileContent.fromWatch(
            resources,
            walk,
            DistanceUnit.METRIC,
            nowEpochMillis =
            Long.MAX_VALUE / 2
        )

        assertThat(content.title).isEqualTo("Watch paused")
        assertThat(content.headline).isEqualTo("12\u00A0min")
        assertThat(content.primaryAction).isNull()
        assertThat(content.primaryLabel).isEqualTo("Open")
        assertThat(content.opensWatchWalk).isTrue()
        assertThat(content.isClockRunning).isFalse()
    }

    @Test
    fun aWatchHikePausedForItsLostServiceOpensTheAppThatCanStartItAgain() {
        val walk = WatchRecordingFixtures.active(isPaused = true).copy(serviceRefused = true)

        val content = PhoneRecordingTileContent.fromWatch(
            resources,
            walk,
            DistanceUnit.METRIC,
            nowEpochMillis =
            Long.MAX_VALUE / 2
        )

        assertThat(content.primaryAction).isNull()
        assertThat(content.primaryLabel).isEqualTo("Open")
        assertThat(content.opensWatchWalk).isTrue()
    }

    @Test
    fun aWatchHikeRecordingWithTheStorageFullCanStillBePaused() {
        val walk = WatchRecordingFixtures.active().copy(storageFull = true)

        val content = PhoneRecordingTileContent.fromWatch(resources, walk, DistanceUnit.METRIC, nowEpochMillis = 0L)

        assertThat(content.primaryAction).isEqualTo(WatchRecordingAction.PAUSE)
    }

    @Test
    fun withTheWatchNotRecordingTheTileShowsThePhonesHike() {
        val content = PhoneRecordingTileContent.from(
            resources = resources,
            watch = WatchRecordingState.Idle(),
            state = held(WatchPhoneRecordingState.RECORDING),
            distanceUnit = DistanceUnit.METRIC,
            nowMonotonicMillis = 60_000L,
            nowEpochMillis = 0L
        )

        assertThat(content.title).isEqualTo("On phone")
        assertThat(content.watchWalkId).isNull()
    }

    @Test
    fun aWalkInterruptedWhenTheAppDiedShowsAndOpensTheAppOnIt() {
        val interrupted = WatchRecordingState.Interrupted(
            distanceMeters = 2_414.0,
            stoppedAtEpochMillis = WatchRecordingFixtures.START_MILLIS
        )

        val content = PhoneRecordingTileContent.from(
            resources = resources,
            watch = interrupted,
            state = WatchPhoneLinkState(),
            distanceUnit = DistanceUnit.METRIC,
            nowMonotonicMillis = 0L,
            nowEpochMillis = 0L
        )

        assertThat(content.title).isEqualTo("OpenHikes")
        assertThat(content.headline).isEqualTo("Hike interrupted")
        assertThat(content.detail).isEqualTo("2.4\u00A0km")
        assertThat(content.primaryAction).isNull()
        assertThat(content.primaryLabel).isEqualTo("Open")
        assertThat(content.opensWatchWalk).isTrue()
        assertThat(content.isClockRunning).isFalse()
        assertThat(content.spoken).isEqualTo("OpenHikes, Hike interrupted, 2.4 kilometers")
    }

    @Test
    fun aWalkThatWaitsOnTheHikerShowsWhateverKeptItWaiting() {
        val unsaved = PhoneRecordingTileContent.from(
            resources,
            WatchRecordingState.Unsaved(1_000.0),
            WatchPhoneLinkState(),
            distanceUnit = DistanceUnit.METRIC,
            nowMonotonicMillis = 0L,
            nowEpochMillis = 0L
        )
        val unreadable = PhoneRecordingTileContent.from(
            resources,
            WatchRecordingState.Unreadable(),
            WatchPhoneLinkState(),
            distanceUnit = DistanceUnit.METRIC,
            nowMonotonicMillis = 0L,
            nowEpochMillis = 0L
        )

        assertThat(unsaved.headline).isEqualTo("Hike not saved")
        assertThat(unsaved.opensWatchWalk).isTrue()
        assertThat(unreadable.headline).isEqualTo("Hike interrupted")
        assertThat(unreadable.detail).isNull()
        assertThat(unreadable.opensWatchWalk).isTrue()
        assertThat(unsaved.spoken).isEqualTo("OpenHikes, Hike not saved, 1.0 kilometers")
        assertThat(unreadable.spoken).isEqualTo("OpenHikes, Hike interrupted")
    }

    @Test
    fun aPhoneRecordingOutranksAnInterruptedWatchWalk() {
        val content = PhoneRecordingTileContent.from(
            resources = resources,
            watch = WatchRecordingState.Interrupted(1_000.0, 0L),
            state = held(WatchPhoneRecordingState.RECORDING),
            distanceUnit = DistanceUnit.METRIC,
            nowMonotonicMillis = 60_000L,
            nowEpochMillis = 0L
        )

        assertThat(content.title).isEqualTo("On phone")
        assertThat(content.opensWatchWalk).isFalse()
    }
}
