package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WatchTrail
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-xhdpi")
class TrailMapRouteTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(dispatcher)
    private val clock = HikeClock(TestClock())
    private val link = FakeWearableMessageLink()
    private val trails =
        WatchTrailRepository(link, InMemoryWatchTrailStore(shelfOf(watchTrail())), clock, scope).also { it.load() }
    private val follow = TrailFollowController(
        trails = trails,
        location = FakeWatchLocationSource(),
        tapper = {},
        service = AlwaysStarts,
        junctionWarnings = { flowOf(true) },
        clock = clock,
        scope = scope
    )
    private val viewModel = TrailMapViewModel(
        maps = WatchTrailMapRepository(link, InMemoryWatchMapPictureStore(), trails, { false }, scope),
        compass = NoCompass,
        clock = clock,
        follow = follow,
        defaultDispatcher = dispatcher
    )

    @After
    fun tearDown() = scope.cancel()

    /** The phone sent an edited copy during the follow, which goes on along the line it began with. */
    @Test
    fun theMapShowsTheTrailAsItIsFollowedAndTheShelfsCopyAfterwards() {
        val redrawn = shelfOf(watchTrail().copy(title = "Redrawn"))
        assertThat(follow.start("hike-1")).isTrue()
        composeRule.setContent {
            OpenHikesWatchTheme(useDynamicColor = false) {
                AppScaffold(timeText = {}) {
                    TrailMapRoute(
                        hikeId = "hike-1",
                        shelf = redrawn,
                        following = null,
                        distanceUnit = DistanceUnit.METRIC,
                        onDismissCue = {},
                        onGone = {},
                        viewModel = viewModel
                    )
                }
            }
        }
        composeRule.onNodeWithTag(WatchTestTags.TRAIL_MAP)
            .assertContentDescriptionEquals("Map of ${watchTrail().title}")

        follow.stop()

        composeRule.onNodeWithTag(WatchTestTags.TRAIL_MAP).assertContentDescriptionEquals("Map of Redrawn")
    }

    private fun shelfOf(trail: WatchTrail) = WatchTrailShelf().accept(trail, nowEpochMillis = 1L).first

    private object AlwaysStarts : FollowServiceStarter {
        override fun start(sessionId: Long) = true

        override fun stop() = Unit
    }

    private object NoCompass : WatchCompass {
        override fun magneticHeadings(): Flow<Double> = emptyFlow()

        override fun declinationDegrees(at: GeoCoordinate, epochMillis: Long): Double = 0.0
    }
}
