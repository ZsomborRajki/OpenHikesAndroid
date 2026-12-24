package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.GeoCoordinate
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** *Background Trail Tracking* turned off after an arrival: what it has going ends, what became the hiker's does not. */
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

    @Test
    fun aWalkTheArrivalHasBecomeGoesOn() = atTheTrail { app ->
        app.setOffAlongTheTrail()
        assertThat(app.isFollowing).isTrue()

        settings.setBackgroundTrailTrackingEnabled(false)

        assertThat(app.isFollowing).isTrue()
        assertThat(app.engine.notificationPoster.showing).isNotNull()
    }

    /** Armed from home, and the hiker is at the trail now, with OpenHikes closed. */
    private fun atTheTrail(test: suspend (HikeReminderLaunch) -> Unit) = runTest {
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
            tracker.onBackgroundFix(app.fixAt(checkNotNull(line.coordinateAt(200.0))))
            test(app)
        } finally {
            app.end()
        }
    }

    private fun HikeReminderLaunch.backgroundTracker() = BackgroundTrailTracker(
        userSettingsRepository = settings,
        hikeRepository = library,
        trailWalkController = walk,
        recordingController = recording,
        store = FakeArmedTrailStore(),
        watch = FakeTrailArrivalWatch(),
        accessSource = FakeBackgroundLocationAccessSource(BackgroundLocationAccess.ALL_THE_TIME),
        allowancesSource = FakeBackgroundAllowancesSource(),
        notifier = { },
        clock = engine.hikeClock,
        libraryStorage = LibraryStorage.Durable,
        applicationScope = engine.scope
    ).also { it.start() }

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
}
