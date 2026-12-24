package app.openhikes.wear.record

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LocationFix
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.follow.WatchLocationSource
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.record.WatchRecordingFixtures.fixAt
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class WatchRecordingServiceTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val clock = TestClock(START_MILLIS)
    private val hikeClock = HikeClock(clock)
    private val link = FakeWearableMessageLink()
    private val units = FakeWatchDistanceUnitSource()

    private class ScriptedLocation(var nextFlow: () -> Flow<LocationFix>) : WatchLocationSource {
        override fun hasPreciseLocation(): Boolean = true

        override fun isLocationOn(): Boolean = true

        override fun locationOn(): Flow<Boolean> = flowOf(true)

        override fun fixes(): Flow<LocationFix> = nextFlow()
    }

    private val taps = mutableListOf<RecordingTap>()

    private fun TestScope.recorderWith(location: WatchLocationSource): WatchRecorder {
        val io = UnconfinedTestDispatcher(testScheduler)
        val outbox = InMemoryWatchWalkOutbox()
        val phone = PhoneRecordingRepository(link, clock, backgroundScope)
        val sender = WatchWalkSender(link, outbox, FakeWatchWalkRetryScheduler(), { false }, 1L, io, backgroundScope)
        val trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, backgroundScope)
        val follow = TrailFollowController(
            trails = trails,
            location = location,
            tapper = {},
            service = object : FollowServiceStarter {
                override fun start(sessionId: Long) = true

                override fun stop() = Unit
            },
            junctionWarnings = { flowOf(true) },
            clock = hikeClock,
            scope = backgroundScope
        )
        return WatchRecorder(
            journal = InMemoryWatchJournalStore(),
            outbox = outbox,
            location = location,
            service = FakeRecordingServiceStarter(),
            tapper = { taps += it },
            phone = phone,
            follow = follow,
            sender = sender,
            autoPauseSwitch = { flowOf(true) },
            clock = hikeClock,
            ioDispatcher = io,
            scope = backgroundScope
        ).also {
            it.load()
            runCurrent()
        }
    }

    private fun TestScope.buildService(recorder: WatchRecorder): WatchRecordingService =
        Robolectric.buildService(WatchRecordingService::class.java).get().apply {
            this.recorder = recorder
            this.units = this@WatchRecordingServiceTest.units
            this.clock = hikeClock
            this.mainDispatcher = UnconfinedTestDispatcher(testScheduler)
        }

    private fun stopwatchOf(notification: Notification): Status.StopwatchPart {
        val ongoing = checkNotNull(OngoingActivity.recoverOngoingActivity(context) { true })
        val status = checkNotNull(ongoing.status)
        val part = status.getPart(status.partNames.single()) as Status.StopwatchPart
        assertThat(notification.flags and Notification.FLAG_ONGOING_EVENT).isNotEqualTo(0)
        return part
    }

    @Test
    fun theStartIsFeltOnlyOnceTheServiceIsInTheForeground() = runTest {
        val recorder = recorderWith(ScriptedLocation { MutableSharedFlow() })
        recorder.start()
        runCurrent()
        assertThat(taps).isEmpty()

        val service = buildService(recorder)
        service.onStartCommand(Intent(context, WatchRecordingService::class.java), 0, 1)
        runCurrent()

        assertThat(shadowOf(service).lastForegroundNotificationId).isEqualTo(WatchRecordingService.NOTIFICATION_ID)
        assertThat(taps).containsExactly(RecordingTap.STARTED)
        service.onDestroy()
    }

    @Test
    fun emptyLocationFeedAtStartShowsPausedNotificationAndFrozenOngoingActivity() = runTest {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val recorder = recorderWith(ScriptedLocation { emptyFlow() })

        recorder.start()
        runCurrent()

        val service = buildService(recorder)
        service.onStartCommand(Intent(context, WatchRecordingService::class.java), 0, 1)
        runCurrent()

        val notification = shadowOf(manager).getNotification(WatchRecordingService.NOTIFICATION_ID)
            ?: shadowOf(service).lastForegroundNotification
        assertThat(notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            .isEqualTo("Paused on this watch")
        assertThat(stopwatchOf(notification).isPaused).isTrue()

        service.onDestroy()
    }

    @Test
    fun theNotificationAndOngoingActivityFollowTheWalkThroughAnAutomaticPauseToOneForLocation() = runTest {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val channel = Channel<LocationFix>(Channel.UNLIMITED)
        val recorder = recorderWith(ScriptedLocation { channel.consumeAsFlow() })

        recorder.start()
        runCurrent()

        val service = buildService(recorder)
        service.onStartCommand(Intent(context, WatchRecordingService::class.java), 0, 1)
        runCurrent()

        clock.advanceBy(Duration.ofSeconds(5))
        channel.trySend(fixAt(clock.nowEpochMillis(), 0.0))
        clock.advanceBy(Duration.ofSeconds(5))
        channel.trySend(fixAt(clock.nowEpochMillis(), 10.0))
        runCurrent()

        val recordingNotification = shadowOf(manager).getNotification(WatchRecordingService.NOTIFICATION_ID)
        assertThat(recordingNotification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            .isEqualTo("Recording on this watch")
        assertThat(stopwatchOf(recordingNotification).isPaused).isFalse()

        // Standing still, the walk pauses itself, and the watch face says which pause it is.
        repeat(60) {
            clock.advanceBy(Duration.ofSeconds(5))
            channel.trySend(fixAt(clock.nowEpochMillis(), 10.0))
            runCurrent()
        }
        val autoPausedNotification = shadowOf(manager).getNotification(WatchRecordingService.NOTIFICATION_ID)
        assertThat(autoPausedNotification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            .isEqualTo("Auto-paused")
        assertThat(checkNotNull(OngoingActivity.recoverOngoingActivity(context) { true }).title.toString())
            .isEqualTo("Auto-paused")
        assertThat(stopwatchOf(autoPausedNotification).isPaused).isTrue()

        channel.close()
        runCurrent()

        val pausedNotification = shadowOf(manager).getNotification(WatchRecordingService.NOTIFICATION_ID)
        assertThat(pausedNotification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            .isEqualTo("Paused on this watch")
        assertThat(stopwatchOf(pausedNotification).isPaused).isTrue()

        recorder.stop()
        runCurrent()
        assertThat(shadowOf(service).isStoppedBySelf).isTrue()

        service.onDestroy()
    }

    @Test
    fun theNotificationShowsTheDistanceInThePhonesUnitAndAgainWhenItChanges() = runTest {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val recorder = recorderWith(ScriptedLocation { MutableSharedFlow() })
        recorder.start()
        runCurrent()
        val service = buildService(recorder)
        service.onStartCommand(Intent(context, WatchRecordingService::class.java), 0, 1)
        runCurrent()
        fun shownDistance() = shadowOf(manager).getNotification(WatchRecordingService.NOTIFICATION_ID)
            .extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertThat(shownDistance()).isEqualTo("0\u00A0m")

        units.unit.value = DistanceUnit.IMPERIAL
        runCurrent()

        assertThat(shownDistance()).isEqualTo("0\u00A0ft")
        service.onDestroy()
    }
}
