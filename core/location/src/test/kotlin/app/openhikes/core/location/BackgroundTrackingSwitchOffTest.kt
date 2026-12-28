package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.ArmedTrail
import app.openhikes.core.model.ArmedTrailStore
import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeArmedTrailStore
import app.openhikes.core.testing.FakeBackgroundAllowancesSource
import app.openhikes.core.testing.FakeBackgroundLocationAccessSource
import app.openhikes.core.testing.FakeTrailArrivalWatch
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** *Background Trail Tracking* turned off after an arrival: the check ends, a walk it has become goes on. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackgroundTrackingSwitchOffTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val hike = PausedWalkFixture(clock).hike
    private val line = RouteProfile.from(hike.route)
    private val settings = LocalFakeUserSettingsRepository(UserSettings(backgroundTrailTrackingEnabled = true))
    private val allowances = FakeBackgroundAllowancesSource()
    private val store = SlowArmedTrailStore(FakeArmedTrailStore())

    /** Holds each reading of the hike until it is done. */
    private var hikeRead: CompletableDeferred<Unit>? = null

    @Test
    fun anArrivalStillBeingConfirmedEndsAtOnceWithItsNotification() = atTheTrail { app ->
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isTrue()
        assertThat(app.engine.notificationPoster.showing).isNotNull()

        settings.setBackgroundTrailTrackingEnabled(false)

        assertThat(app.walk.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(app.engine.locationFeed.activeProfile.value).isNull()
        assertThat(app.engine.serviceBridge.isRunning).isFalse()
        assertThat(app.engine.notificationPoster.showing).isNull()
        app.setOffAlongTheTrail()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
    }

    /** On a busy phone even that the hiker arrived is still being stored, and the switch waits its turn. */
    @Test
    fun theCheckEndsHoweverLongStoringWhatIsArmedTakes() = launched { app, tracker ->
        val writing = CompletableDeferred<Unit>().also { store.writing = it }
        val arrival = launch { tracker.onBackgroundFix(app.fixAtTheTrail()) }
        runCurrent()
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isTrue()

        settings.setBackgroundTrailTrackingEnabled(false)
        runCurrent()

        assertThat(arrival.isCompleted).isFalse()
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(app.engine.serviceBridge.isRunning).isFalse()

        writing.complete(Unit)
        runCurrent()
        assertThat(store.stored).isNull()
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isFalse()
    }

    @Test
    fun losingNotificationsEndsTheCheckEvenWhileTheArrivalIsStillBeingStored() = launched { app, tracker ->
        val writing = CompletableDeferred<Unit>().also { store.writing = it }
        val arrival = launch { tracker.onBackgroundFix(app.fixAtTheTrail()) }
        runCurrent()
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isTrue()

        allowances.allowances = allowances.allowances.copy(notifications = false)
        tracker.refreshAccess()
        runCurrent()

        assertThat(arrival.isCompleted).isFalse()
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(app.engine.serviceBridge.isRunning).isFalse()
        writing.complete(Unit)
        runCurrent()
        assertThat(tracker.arming.value.watches).isFalse()
    }

    @Test
    fun aFixStillBeingJudgedAsTheSwitchGoesOffLeavesNoCheckBehind() = launched { app, tracker ->
        val hikeRead = CompletableDeferred<Unit>().also { this@BackgroundTrackingSwitchOffTest.hikeRead = it }
        val judged = launch { tracker.onBackgroundFix(app.fixAtTheTrail()) }
        runCurrent()

        settings.setBackgroundTrailTrackingEnabled(false)
        assertThat(judged.isCompleted).isFalse()
        hikeRead.complete(Unit)
        runCurrent()

        assertThat(judged.isCompleted).isTrue()
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(app.engine.serviceBridge.isRunning).isFalse()
    }

    @Test
    fun aWalkTheArrivalHasBecomeGoesOn() = atTheTrail { app ->
        app.setOffAlongTheTrail()
        assertThat(app.isFollowing).isTrue()

        settings.setBackgroundTrailTrackingEnabled(false)

        assertThat(app.isFollowing).isTrue()
        assertThat(app.engine.notificationPoster.showing).isNotNull()
    }

    /** The hiker is at the trail now, and that they set off along it is still to be seen. */
    private fun atTheTrail(test: suspend (HikeReminderLaunch) -> Unit) = launched { app, tracker ->
        tracker.onBackgroundFix(app.fixAtTheTrail())
        test(app)
    }

    /** Armed, and seen away from the trail since, with OpenHikes closed. */
    private fun launched(test: suspend TestScope.(HikeReminderLaunch, BackgroundTrailTracker) -> Unit) = runTest {
        val app = HikeReminderLaunch(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = tempFolder.newFolder(),
            clock = clock,
            library = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        )
        try {
            app.openShell()
            val tracker = app.backgroundTracker()
            app.walk.attachForegroundHike(hike, line)
            app.walk.detachForegroundHike(hike.id)
            tracker.onBackgroundFix(app.fixAt(GeoCoordinate(latitude = 47.69, longitude = 12.78)))
            test(app, tracker)
        } finally {
            app.end()
        }
    }

    private fun HikeReminderLaunch.backgroundTracker() = BackgroundTrailTracker(
        userSettingsRepository = settings,
        hikeRepository = object : HikeRepository by library {
            override fun observeHike(hikeId: HikeId) = library.observeHike(hikeId).onStart { hikeRead?.await() }
        },
        trailWalkController = walk,
        recordingController = recording,
        store = store,
        watch = FakeTrailArrivalWatch(),
        accessSource = FakeBackgroundLocationAccessSource(BackgroundLocationAccess.ALL_THE_TIME),
        allowancesSource = allowances,
        notifier = RecordingArrivalNotifier(),
        clock = engine.hikeClock,
        libraryStorage = LibraryStorage.Durable,
        applicationScope = engine.scope
    ).also { it.start() }

    private fun HikeReminderLaunch.fixAtTheTrail() = fixAt(checkNotNull(line.coordinateAt(200.0)))

    private suspend fun HikeReminderLaunch.setOffAlongTheTrail() {
        for (meters in listOf(300.0, 400.0, 500.0, 600.0)) {
            clock.advanceBy(Duration.ofSeconds(30))
            engine.locationFeed.emitFix(fixAt(checkNotNull(line.coordinateAt(meters))))
        }
    }

    private fun HikeReminderLaunch.fixAt(place: GeoCoordinate) = LocationFix(
        latitude = place.latitude,
        longitude = place.longitude,
        timestampEpochMillis = engine.hikeClock.nowEpochMillis(),
        horizontalAccuracyMeters = 6.0,
        speedMps = 1.3,
        elapsedRealtimeMillis = clock.monotonicMillis()
    )

    /** Holds each write until [writing] is done, as a busy phone would. */
    private class SlowArmedTrailStore(private val kept: FakeArmedTrailStore) : ArmedTrailStore by kept {
        var writing: CompletableDeferred<Unit>? = null
        val stored: ArmedTrail? get() = kept.stored

        override suspend fun write(armed: ArmedTrail?): Boolean {
            writing?.await()
            return kept.write(armed)
        }
    }
}
