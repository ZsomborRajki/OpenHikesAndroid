package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.record.FakeWatchLocationSource
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import app.openhikes.wear.trail.watchTrail
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The follow screen on the follow's own positions, whose age is told by elapsed realtime. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class FollowRouteTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val scope = CoroutineScope(UnconfinedTestDispatcher())
    private val device = TestClock()
    private val clock = HikeClock(device)
    private val location = FakeWatchLocationSource()
    private val shelf = WatchTrailShelf().accept(watchTrail(), nowEpochMillis = 1L).first
    private val trails =
        WatchTrailRepository(FakeWearableMessageLink(), InMemoryWatchTrailStore(shelf), clock, scope).also { it.load() }
    private val follow = TrailFollowController(
        trails = trails,
        location = location,
        tapper = {},
        service = AlwaysStarts,
        junctionWarnings = { flowOf(true) },
        clock = clock,
        scope = scope
    )

    @After
    fun tearDown() = scope.cancel()

    private fun fix() {
        assertThat(
            location.fixes.tryEmit(
                LocationFix(
                    latitude = 46.001,
                    longitude = 8.0,
                    timestampEpochMillis = clock.nowEpochMillis(),
                    horizontalAccuracyMeters = 5.0,
                    elapsedRealtimeMillis = clock.monotonicMillis()
                )
            )
        ).isTrue()
    }

    private fun assertStatus(text: String) {
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_STATUS).assertTextEquals(text)
    }

    /** Put back an hour by the paired phone with the signal lost, the watch's clock makes no position new. */
    @Test
    fun aPositionGrowsOldWhateverTheWatchsClockIsSetTo() {
        assertThat(follow.start("hike-1")).isTrue()
        val viewModel = FollowPositionViewModel(follow, clock)
        composeRule.setContent {
            val state by follow.state.collectAsStateWithLifecycle()
            OpenHikesWatchTheme(useDynamicColor = false) {
                AppScaffold(timeText = {}) {
                    FollowRoute(
                        state = state,
                        distanceUnit = DistanceUnit.METRIC,
                        onOpenMap = {},
                        onStop = {},
                        onDismissCue = {},
                        onGone = {},
                        viewModel = viewModel
                    )
                }
            }
        }
        assertStatus("Finding your location…")
        fix()
        assertStatus("On the trail")

        device.advanceBy(Duration.ofSeconds(31))
        device.set(device.now().minus(Duration.ofHours(1)))
        composeRule.mainClock.advanceTimeBy(31_000)
        assertStatus("Finding your location…")

        fix()
        assertStatus("On the trail")
    }

    private object AlwaysStarts : FollowServiceStarter {
        override fun start(sessionId: Long) = true

        override fun stop() = Unit
    }
}
