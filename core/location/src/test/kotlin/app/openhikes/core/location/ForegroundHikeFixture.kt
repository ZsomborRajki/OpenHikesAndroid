package app.openhikes.core.location

import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
internal open class ForegroundHikeFixture {
    @get:Rule
    val tempFolder = TemporaryFolder()

    protected val clock = TestClock()
    protected val hike = PausedWalkFixture(clock).hike
    protected val profile = RouteProfile.from(hike.route)
    protected val library = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))

    protected suspend fun TestScope.emitPoint(app: HikeReminderLaunch, index: Int) {
        val point = TestFixtures.TRAIL_POINTS[index]
        clock.advanceBy(Duration.ofSeconds(2))
        app.engine.locationFeed.emitFix(
            LocationFix(
                latitude = point.latitude,
                longitude = point.longitude,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 6.0,
                elevationMeters = 535.0,
                speedMps = 1.4
            )
        )
        runCurrent()
    }

    protected fun inDetail(
        timed: Boolean = false,
        test: suspend TestScope.(HikeReminderLaunch, HoldingDispatcher) -> Unit
    ) = runTest {
        val standard = StandardTestDispatcher(testScheduler)
        val dispatcher = HoldingDispatcher(standard)
        val app = HikeReminderLaunch(if (timed) standard else dispatcher, tempFolder.newFolder(), clock, library)
        try {
            app.openShell()
            app.walk.attachForegroundHike(hike, profile)
            runCurrent()
            assertThat(app.walk.openedTrail.value?.hike).isEqualTo(hike)
            test(app, dispatcher)
        } finally {
            dispatcher.release()
            app.end()
        }
    }
}
