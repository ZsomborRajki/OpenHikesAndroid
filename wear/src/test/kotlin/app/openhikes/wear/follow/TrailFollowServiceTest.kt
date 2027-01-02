package app.openhikes.wear.follow

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.LocationFix
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.FakeRecordingServiceStarter
import app.openhikes.wear.record.FakeWatchDistanceUnitSource
import app.openhikes.wear.record.InMemoryWatchJournalStore
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import app.openhikes.wear.trail.watchTrail
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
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
@Config(sdk = [36], application = Application::class)
class TrailFollowServiceTest {
    private val appContext: Application = ApplicationProvider.getApplicationContext()
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
    }
    private val clock = TestClock(Instant.ofEpochMilli(START))
    private val location = FakeLocation()
    private val units = FakeWatchDistanceUnitSource()
    private val taps = mutableListOf<JunctionCue>()

    private class FakeLocation : WatchLocationSource {
        val fixes = MutableSharedFlow<LocationFix>(extraBufferCapacity = 64)

        override fun hasPreciseLocation(): Boolean = true

        override fun isLocationOn(): Boolean = true

        override fun locationOn(): Flow<Boolean> = flowOf(true)

        override fun fixes(): Flow<LocationFix> = fixes
    }

    private class RefusingStartContext(base: Context, var failure: (() -> RuntimeException)? = null) :
        ContextWrapper(base) {
        val startedIntents = mutableListOf<Intent>()

        override fun startForegroundService(service: Intent): ComponentName? {
            failure?.let { throw it() }
            startedIntents += service
            return ComponentName(this, TrailFollowService::class.java)
        }
    }

    private fun TestScope.keptTrails(vararg hikeIds: String = arrayOf("hike-1")): WatchTrailRepository {
        val repository = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, backgroundScope)
        hikeIds.forEach { hikeId ->
            val payload = checkNotNull(WatchLinkCodec.encodeTrail(watchTrail(hikeId = hikeId)))
            repository.receive(WearableMessage("phone", WatchLinkPaths.TRAIL, payload))
        }
        runCurrent()
        return repository
    }

    private fun TestScope.buildFollowService(controller: TrailFollowController): TrailFollowService {
        val io = UnconfinedTestDispatcher(testScheduler)
        val phone = PhoneRecordingRepository(link, clock, backgroundScope)
        val sender = WatchWalkSender(
            link,
            InMemoryWatchWalkOutbox(),
            FakeWatchWalkRetryScheduler(),
            { false },
            1L,
            io,
            backgroundScope
        )
        val recorder = WatchRecorder(
            journal = InMemoryWatchJournalStore(),
            outbox = InMemoryWatchWalkOutbox(),
            location = location,
            service = FakeRecordingServiceStarter(),
            tapper = {},
            phone = phone,
            follow = controller,
            sender = sender,
            autoPauseSwitch = { flowOf(true) },
            clock = HikeClock(clock),
            ioDispatcher = io,
            scope = backgroundScope
        )
        return Robolectric.buildService(TrailFollowService::class.java).get().apply {
            this.controller = controller
            this.phone = phone
            this.recorder = recorder
            this.units = this@TrailFollowServiceTest.units
            this.mainDispatcher = io
        }
    }

    @Test
    fun immediateIllegalStateExceptionRefusalDoesNotCrashOrPinAndAllowsRetry() = runTest {
        val trails = keptTrails()
        val refusingContext = RefusingStartContext(appContext) {
            IllegalStateException("ForegroundServiceStartNotAllowedException")
        }
        val controller = TrailFollowController(
            trails = trails,
            location = location,
            tapper = { taps += it },
            service = SystemFollowServiceStarter(refusingContext),
            junctionWarnings = { flowOf(true) },
            clock = HikeClock(clock),
            scope = backgroundScope
        )

        assertThat(controller.start("hike-1")).isFalse()
        runCurrent()

        assertThat(controller.state.value).isNull()
        assertThat(controller.serviceRefusedHikeId.value).isEqualTo("hike-1")
        assertThat(trails.followingHikeId).isNull()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(0)
        assertThat(taps).isEmpty()
        assertThat(refusingContext.startedIntents).isEmpty()

        refusingContext.failure = null
        assertThat(controller.start("hike-1")).isTrue()
        runCurrent()

        assertThat(controller.state.value?.hikeId).isEqualTo("hike-1")
        assertThat(controller.serviceRefusedHikeId.value).isNull()
        assertThat(trails.followingHikeId).isEqualTo("hike-1")
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(1)
        assertThat(refusingContext.startedIntents).hasSize(1)
        assertThat(refusingContext.startedIntents.single().hasExtra(TrailFollowService.EXTRA_SESSION_ID)).isTrue()
    }

    @Test
    fun immediateSecurityExceptionRefusalDoesNotCrashOrPin() = runTest {
        val trails = keptTrails()
        val refusingContext = RefusingStartContext(appContext) { SecurityException("location foreground denied") }
        val controller = TrailFollowController(
            trails = trails,
            location = location,
            tapper = { taps += it },
            service = SystemFollowServiceStarter(refusingContext),
            junctionWarnings = { flowOf(true) },
            clock = HikeClock(clock),
            scope = backgroundScope
        )

        assertThat(controller.start("hike-1")).isFalse()
        runCurrent()

        assertThat(controller.state.value).isNull()
        assertThat(controller.serviceRefusedHikeId.value).isEqualTo("hike-1")
        assertThat(trails.followingHikeId).isNull()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(0)
        assertThat(taps).isEmpty()
        assertThat(refusingContext.startedIntents).isEmpty()
    }

    @Test
    fun latePromotionRefusalStopsActiveFollowWithoutNotificationAndNeverStopsNewerFollow() = runTest {
        val trails = keptTrails("hike-1", "hike-2")
        val startContext = RefusingStartContext(appContext)
        val controller = TrailFollowController(
            trails = trails,
            location = location,
            tapper = { taps += it },
            service = SystemFollowServiceStarter(startContext),
            junctionWarnings = { flowOf(true) },
            clock = HikeClock(clock),
            scope = backgroundScope
        )

        assertThat(controller.start("hike-1")).isTrue()
        runCurrent()
        val firstIntent = startContext.startedIntents.last()

        assertThat(controller.start("hike-2")).isTrue()
        runCurrent()
        val secondIntent = startContext.startedIntents.last()

        val staleService = buildFollowService(controller)
        staleService.startForegroundAction = { throw IllegalStateException("late foreground refusal") }
        staleService.onStartCommand(firstIntent, 0, 1)
        runCurrent()

        // Stale refusal from hike-1 must not stop hike-2.
        assertThat(controller.state.value?.hikeId).isEqualTo("hike-2")
        assertThat(controller.serviceRefusedHikeId.value).isNull()
        assertThat(trails.followingHikeId).isEqualTo("hike-2")
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(1)
        assertThat(shadowOf(staleService).isStoppedBySelf).isTrue()
        assertThat(shadowOf(staleService).lastForegroundNotification).isNull()

        // Refusal matching the active hike-2 stops it cleanly with no ongoing notification.
        val activeService = buildFollowService(controller)
        activeService.startForegroundAction = { throw SecurityException("permission revoked") }
        activeService.onStartCommand(secondIntent, 0, 2)
        runCurrent()

        assertThat(controller.state.value).isNull()
        assertThat(controller.serviceRefusedHikeId.value).isEqualTo("hike-2")
        assertThat(trails.followingHikeId).isNull()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(0)
        assertThat(shadowOf(activeService).isStoppedBySelf).isTrue()
        assertThat(shadowOf(activeService).lastForegroundNotification).isNull()
    }

    @Test
    fun theNotificationSaysWhatIsLeftInThePhonesUnitAndAgainWhenItChanges() = runTest {
        shadowOf(appContext).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val startContext = RefusingStartContext(appContext)
        val controller = TrailFollowController(
            trails = keptTrails(),
            location = location,
            tapper = { taps += it },
            service = SystemFollowServiceStarter(startContext),
            junctionWarnings = { flowOf(true) },
            clock = HikeClock(clock),
            scope = backgroundScope
        )
        assertThat(controller.start("hike-1")).isTrue()
        runCurrent()
        val service = buildFollowService(controller)
        service.onStartCommand(startContext.startedIntents.last(), 0, 1)
        runCurrent()
        assertThat(shadowOf(service).lastForegroundNotification.words()).isEqualTo("2.0\u00A0km left")

        units.unit.value = DistanceUnit.IMPERIAL
        runCurrent()

        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val redrawn = shadowOf(manager).getNotification(shadowOf(service).lastForegroundNotificationId)
        assertThat(redrawn.words()).isEqualTo("1.2\u00A0mi left")
        service.onDestroy()
    }

    private fun TestScope.controllerOver(trails: WatchTrailRepository, starts: RefusingStartContext) =
        TrailFollowController(
            trails = trails,
            location = location,
            tapper = { taps += it },
            service = SystemFollowServiceStarter(starts),
            junctionWarnings = { flowOf(true) },
            clock = HikeClock(clock),
            scope = backgroundScope
        )

    @Test
    fun onlyAServiceCarryingAFollowAsksToBeStartedAgain() = runTest {
        val starts = RefusingStartContext(appContext)
        val controller = controllerOver(keptTrails(), starts)
        controller.start("hike-1")
        runCurrent()
        val start = starts.startedIntents.last()
        val service = buildFollowService(controller)
        assertThat(service.onStartCommand(start, 0, 1)).isEqualTo(Service.START_STICKY)

        controller.stop()
        runCurrent()
        assertThat(service.onStartCommand(start, 0, 2)).isEqualTo(Service.START_NOT_STICKY)
        service.onDestroy()

        controller.start("hike-1")
        runCurrent()
        val refused = buildFollowService(controller)
        refused.startForegroundAction = { throw SecurityException("permission revoked") }
        assertThat(refused.onStartCommand(starts.startedIntents.last(), 0, 1)).isEqualTo(Service.START_NOT_STICKY)
    }

    @Test
    fun aRestartAfterAndroidEndedTheProcessSaysThatFollowingStoppedUntilATrailIsFollowedAgain() = runTest {
        shadowOf(appContext).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val starts = RefusingStartContext(appContext)
        val controller = controllerOver(keptTrails(), starts)
        val restarted = buildFollowService(controller)

        assertThat(restarted.onStartCommand(null, 0, 1)).isEqualTo(Service.START_NOT_STICKY)

        val told = shadowOf(manager).getNotification(TrailFollowService.STOPPED_NOTIFICATION_ID)
        assertThat(told.extras.getCharSequence(Notification.EXTRA_TITLE).toString()).isEqualTo("Following stopped")
        assertThat(manager.getNotificationChannel(told.channelId).importance)
            .isEqualTo(NotificationManager.IMPORTANCE_DEFAULT)
        assertThat(shadowOf(restarted).lastForegroundNotification).isNull()
        assertThat(shadowOf(restarted).isStoppedBySelf).isTrue()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(0)

        controller.start("hike-1")
        runCurrent()
        val service = buildFollowService(controller)
        service.onStartCommand(starts.startedIntents.last(), 0, 1)
        runCurrent()
        assertThat(shadowOf(manager).getNotification(TrailFollowService.STOPPED_NOTIFICATION_ID)).isNull()
        service.onDestroy()
    }

    @Test
    fun aRestartThatComesAfterTheHikerFollowsAgainSaysNothingAndLeavesTheFollowBe() = runTest {
        shadowOf(appContext).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val controller = controllerOver(keptTrails(), RefusingStartContext(appContext))
        controller.start("hike-1")
        runCurrent()

        buildFollowService(controller).onStartCommand(null, 0, 1)
        runCurrent()

        assertThat(shadowOf(manager).allNotifications).isEmpty()
        assertThat(controller.state.value?.hikeId).isEqualTo("hike-1")
    }

    private fun Notification.words(): String? = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private companion object {
        const val START = 1_700_000_000_000L
    }
}
