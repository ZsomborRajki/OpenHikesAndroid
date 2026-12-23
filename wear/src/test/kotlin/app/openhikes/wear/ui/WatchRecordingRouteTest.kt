package app.openhikes.wear.ui

import android.Manifest
import android.app.Application
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.FakeRecordingServiceStarter
import app.openhikes.wear.record.FakeWatchLocationSource
import app.openhikes.wear.record.InMemoryWatchJournalStore
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import com.google.common.truth.Truth.assertThat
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

/** The recording screen on the recorder itself: precise location refused, then allowed in Settings. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class WatchRecordingRouteTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(dispatcher)
    private val location = FakeWatchLocationSource()
    private val journal = InMemoryWatchJournalStore()

    /** The hiker says no each time Android asks. */
    private val refusing = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                dispatchResult(requestCode, mapOf(Manifest.permission.ACCESS_FINE_LOCATION to false))
            }
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun viewModel(): WatchRecordingViewModel {
        val clock = TestClock(START_MILLIS)
        val hikeClock = HikeClock(clock)
        val link = FakeWearableMessageLink()
        val phone = PhoneRecordingRepository(link, clock, scope)
        val sender = WatchWalkSender(
            link,
            InMemoryWatchWalkOutbox(),
            FakeWatchWalkRetryScheduler(),
            { false },
            1L,
            dispatcher,
            scope
        )
        val follow = TrailFollowController(
            trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, scope),
            location = location,
            tapper = {},
            service = object : FollowServiceStarter {
                override fun start(sessionId: Long) = true

                override fun stop() = Unit
            },
            junctionWarnings = { flowOf(true) },
            clock = hikeClock,
            scope = scope
        )
        val recorder = WatchRecorder(
            journal = journal,
            outbox = InMemoryWatchWalkOutbox(),
            location = location,
            service = FakeRecordingServiceStarter(),
            tapper = {},
            phone = phone,
            follow = follow,
            sender = sender,
            units = { DistanceUnit.METRIC },
            autoPauseSwitch = { flowOf(true) },
            clock = hikeClock,
            ioDispatcher = dispatcher,
            scope = scope
        )
        recorder.load()
        return WatchRecordingViewModel(recorder, sender, location, phone, hikeClock)
    }

    /** Shows the screen, taps Start, and has precise location refused. */
    private fun startRefusedPreciseLocation() {
        val viewModel = viewModel()
        location.precise = false
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides refusing) {
                OpenHikesWatchTheme(useDynamicColor = false) {
                    AppScaffold { WatchRecordingRoute(viewModel = viewModel) }
                }
            }
        }
        tap(WatchTestTags.RECORD_START)
        scrollTo(WatchTestTags.RECORD_PERMISSION_NOTE)
        composeRule.onNodeWithTag(WatchTestTags.RECORD_PERMISSION_NOTE).assertIsDisplayed()
    }

    @Test
    fun aStartLocationOffStoppedSaysSoThoughPreciseLocationWasRefusedBefore() {
        startRefusedPreciseLocation()

        // Allowed in the watch's settings while the screen stayed; Location itself is off.
        location.precise = true
        location.isOn.value = false
        tap(WatchTestTags.RECORD_START)

        composeRule.onNodeWithTag(WatchTestTags.RECORD_PERMISSION_NOTE).assertDoesNotExist()
        scrollTo(WatchTestTags.LOCATION_OFF_NOTE)
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_OFF_NOTE).assertIsDisplayed()
        scrollTo(WatchTestTags.LOCATION_SETTINGS)
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_SETTINGS).assertIsDisplayed()
        assertThat(journal.bytes).isNull()

        location.isOn.value = true
        scrollTo(WatchTestTags.RECORD_START)
        composeRule.onNodeWithTag(WatchTestTags.RECORD_START).assertTextEquals("Start hike")
    }

    @Test
    fun aHikePausedByHandDoesNotAskForThePreciseLocationItHas() {
        startRefusedPreciseLocation()
        location.precise = true
        tap(WatchTestTags.RECORD_START)

        tap(WatchTestTags.RECORD_PRIMARY)

        composeRule.onNodeWithTag(WatchTestTags.RECORD_PERMISSION_NOTE).assertDoesNotExist()
        // Location goes off while paused, and Resume is what it stops.
        location.isOn.value = false
        tap(WatchTestTags.RECORD_PRIMARY)
        scrollTo(WatchTestTags.LOCATION_OFF_NOTE)
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_OFF_NOTE).assertIsDisplayed()
    }

    private fun scrollTo(tag: String) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
    }

    private fun tap(tag: String) {
        scrollTo(tag)
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }
}
