package app.openhikes.wear.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.follow.WatchCompass
import app.openhikes.wear.record.FakeWatchLocationSource
import app.openhikes.wear.trail.InMemoryWatchMapPictureStore
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailMapRepository
import app.openhikes.wear.trail.WatchTrailRepository
import app.openhikes.wear.trail.watchTrail
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailMapViewModelTest {
    private val clock = TestClock(Instant.ofEpochMilli(1_781_518_200_000L))
    private val location = FakeWatchLocationSource()
    private val compass = FakeCompass()
    private val store = InMemoryWatchMapPictureStore()
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
    }
    private lateinit var follow: TrailFollowController

    private class FakeCompass : WatchCompass {
        val headings = MutableSharedFlow<Double>()

        override fun magneticHeadings(): Flow<Double> = headings

        override fun declinationDegrees(at: GeoCoordinate, epochMillis: Long): Double = 4.0
    }

    private fun TestScope.viewModel(): TrailMapViewModel {
        val shelf = WatchTrailShelf().accept(watchTrail(), nowEpochMillis = 1L).first
        val trails = WatchTrailRepository(link, InMemoryWatchTrailStore(shelf), clock, backgroundScope)
        val service = object : FollowServiceStarter {
            override fun start(sessionId: Long) = true

            override fun stop() = Unit
        }
        val hikeClock = HikeClock(clock)
        follow = TrailFollowController(trails, location, {}, service, { flowOf(true) }, hikeClock, backgroundScope)
        trails.load()
        runCurrent()
        return TrailMapViewModel(
            maps = WatchTrailMapRepository(link, store, trails, { false }, backgroundScope),
            compass = compass,
            clock = hikeClock,
            follow = follow,
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )
    }

    private suspend fun walkTo(latitude: Double, course: Double) = location.fixes.emit(
        LocationFix(
            latitude = latitude,
            longitude = 8.0,
            timestampEpochMillis = clock.now().toEpochMilli(),
            horizontalAccuracyMeters = 5.0,
            courseDegrees = course,
            speedMps = 1.4
        )
    )

    @Test
    fun theHeadingIsTheCompassFromTrueNorthAndTheCourseUntilItSpeaks() = runTest {
        val viewModel = viewModel()

        viewModel.heading.test {
            assertThat(awaitItem()).isNull()

            assertThat(follow.start("hike-1")).isTrue()
            runCurrent()
            walkTo(latitude = 46.001, course = 10.0)
            assertThat(awaitItem()).isEqualTo(10.0)

            compass.headings.emit(358.0)
            assertThat(awaitItem()).isEqualTo(2.0)

            follow.stop()
            assertThat(awaitItem()).isNull()
        }
    }

    @Test
    fun aKeptPictureIsReadAndOneThatDoesNotReadIsLetGo() = runTest {
        val (good, broken, missing) = WatchTrailMap(watchTrail()).squares
        val image = Bitmap.createBitmap(PIXELS, PIXELS, Bitmap.Config.ARGB_8888)
        store.pictures[good] = ByteArrayOutputStream()
            .also { image.compress(Bitmap.CompressFormat.WEBP_LOSSY, 75, it) }.toByteArray()
        store.pictures[broken] = byteArrayOf(1, 2, 3)
        val viewModel = viewModel()

        assertThat(viewModel.picture(good)?.width).isEqualTo(PIXELS)
        assertThat(viewModel.picture(broken)).isNull()
        assertThat(viewModel.picture(missing)).isNull()
        runCurrent()

        assertThat(store.pictures.keys).containsExactly(good)
    }

    private companion object {
        const val PIXELS = 384
    }
}
