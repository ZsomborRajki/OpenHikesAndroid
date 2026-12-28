package app.openhikes.wear.ui

import android.Manifest
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WatchWalkTransferCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkOffer
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.FakeRecordingServiceStarter
import app.openhikes.wear.record.FakeWatchDistanceUnitSource
import app.openhikes.wear.record.FakeWatchLocationSource
import app.openhikes.wear.record.InMemoryWatchJournalStore
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.record.WatchRecordingFixtures.fixAt
import app.openhikes.wear.surfaces.FakeInterruptedHikeSurface
import app.openhikes.wear.surfaces.OngoingRecordingSurface
import app.openhikes.wear.surfaces.WatchSurfacesSync
import app.openhikes.wear.trail.InMemoryWatchMapPictureStore
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailMapRepository
import app.openhikes.wear.trail.WatchTrailRepository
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

/**
 * The recording screen on the recorder and the sender themselves: precise location refused, then
 * allowed in Settings, and what is said of a kept hike until the phone has it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class WatchRecordingRouteTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(dispatcher)
    private val location = FakeWatchLocationSource()
    private val journal = InMemoryWatchJournalStore()
    private val outbox = InMemoryWatchWalkOutbox()
    private val link = FakeWearableMessageLink()
    private val clock = TestClock(START_MILLIS)
    private val recordingVisible = mutableStateOf(true)
    private lateinit var app: TrailsViewModel
    private lateinit var recording: WatchRecordingViewModel
    private lateinit var sender: WatchWalkSender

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

    private fun show() {
        val hikeClock = HikeClock(clock)
        val phone = PhoneRecordingRepository(link, clock, scope)
        sender = WatchWalkSender(link, outbox, FakeWatchWalkRetryScheduler(), { false }, 1L, dispatcher, scope)
        val trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, scope)
        val follow = TrailFollowController(
            trails = trails,
            location = location,
            tapper = {},
            service = object : FollowServiceStarter {
                override fun start(sessionId: Long) = true
            },
            junctionWarnings = { flowOf(true) },
            clock = hikeClock,
            scope = scope
        )
        val recorder = WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = FakeRecordingServiceStarter(),
            tapper = {},
            phone = phone,
            follow = follow,
            sender = sender,
            autoPauseSwitch = { flowOf(true) },
            clock = hikeClock,
            ioDispatcher = dispatcher,
            scope = scope
        )
        recorder.load()
        recording = WatchRecordingViewModel(recorder, sender, location, phone, hikeClock)
        val maps = WatchTrailMapRepository(link, InMemoryWatchMapPictureStore(), trails, { false }, scope)
        val ongoing = object : OngoingRecordingSurface {
            override fun show(active: WatchPhoneRecordingDisplay.Active, distanceUnit: DistanceUnit) = Unit

            override fun hide() = Unit
        }
        val surfaces = WatchSurfacesSync(
            phone,
            recorder.state,
            ongoing,
            FakeInterruptedHikeSurface(),
            FakeWatchDistanceUnitSource(),
            {},
            scope
        )
        app = TrailsViewModel(trails, maps, follow, location, phone, recorder, sender, surfaces)
        attach()
    }

    private fun attach() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                OnEachShowing(app::onShown)
                if (recordingVisible.value) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides refusing) {
                        OpenHikesWatchTheme(useDynamicColor = false) {
                            AppScaffold { WatchRecordingRoute(DistanceUnit.METRIC, viewModel = recording) }
                        }
                    }
                } else {
                    OnEachShowing(app::onHomeShown)
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun openingRecordingFromHomeRefreshesThePhoneWithoutOfferingTheWaitingHikeAgain() {
        outbox.put(WatchRecordingFixtures.walk())
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
        recordingVisible.value = false
        show()
        answerTheOffer { WatchWalkAnswer.Unavailable(it.walkId, it.digest) }

        clock.advanceBy(Duration.ofHours(1))
        recordingVisible.value = true
        composeRule.waitForIdle()

        assertThat(link.sentTo(WatchLinkPaths.RECORDING_REQUEST)).hasSize(1)
        assertThat(link.sentTo(WatchLinkPaths.WALK_OFFER)).isEmpty()
    }

    @Test
    fun openingDirectlyIntoRecordingOffersOnceThroughRecreationAndAgainOnReturn() {
        outbox.put(WatchRecordingFixtures.walk())
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
        show()
        assertThat(link.sentTo(WatchLinkPaths.RECORDING_REQUEST)).hasSize(1)
        answerTheOffer { WatchWalkAnswer.Unavailable(it.walkId, it.digest) }

        val scenario = composeRule.activityRule.scenario
        scenario.recreate()
        attach()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_START).assertExists()
        assertThat(link.sentTo(WatchLinkPaths.WALK_OFFER)).isEmpty()

        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForIdle()
        answerTheOffer { WatchWalkAnswer.Rejected(it.walkId, it.digest, phoneVersion = 1L) }

        tap(WatchTestTags.RECORD_RETRY_REJECTED)
        answerTheOffer { WatchWalkAnswer.Stored(it.walkId, it.digest) }
        assertThat(outbox.walkIds).isEmpty()
    }

    /** Shows the screen, taps Start, and has precise location refused. */
    private fun startRefusedPreciseLocation() {
        location.precise = false
        show()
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

    @Test
    fun aHikeKeptWhileTheListOfWaitingOnesCannotBeReadIsSaidToBeSentOnlyOnceThePhoneHasIt() {
        show()
        tap(WatchTestTags.RECORD_START)
        walk(metersNorth = 0.0)
        walk(metersNorth = 10.0)
        // The disk fails just after it took the hike: the list is still the one read before the Stop.
        journal.beforeRemove = { outbox.failListing = true }

        stop()

        composeRule.onNodeWithTag(WatchTestTags.RECORD_STATUS).assertTextEquals(WAITING_NOTE)
        assertThat(link.sentTo(WatchLinkPaths.WALK_OFFER)).isEmpty()

        // The list reads again and the phone comes in reach: being sent is not yet being there.
        outbox.failListing = false
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
        sender.send()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STATUS).assertTextEquals(WAITING_NOTE)

        // The phone's answer is enough, though the list cannot be read again after it.
        outbox.failListing = true
        answerTheOffer { WatchWalkAnswer.Stored(it.walkId, it.digest) }
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STATUS).assertTextEquals(SENT_NOTE)
    }

    @Test
    fun aHikeThePhoneCannotTakeIsSaidSoOnTheStopUntilAnUpdatedPhoneAsksForIt() {
        show()
        tap(WatchTestTags.RECORD_START)
        walk(metersNorth = 0.0)
        walk(metersNorth = 10.0)
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
        stop()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STATUS).assertTextEquals(WAITING_NOTE)

        answerTheOffer { WatchWalkAnswer.Rejected(it.walkId, it.digest, phoneVersion = 1L) }
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STATUS).assertTextEquals(REJECTED_NOTE)

        val updated = WatchWalkTransferCodec.encodeWalkRequest(2L)
        sender.receive(WearableMessage(PHONE, WatchLinkPaths.WALK_REQUEST, updated))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STATUS).assertTextEquals(WAITING_NOTE)

        answerTheOffer { WatchWalkAnswer.Stored(it.walkId, it.digest) }
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STATUS).assertTextEquals(SENT_NOTE)
    }

    /** The phone gives its [answer] to the one offer sent to it since it last answered. */
    private fun answerTheOffer(answer: (WatchWalkOffer) -> WatchWalkAnswer) {
        val sent = link.sentTo(WatchLinkPaths.WALK_OFFER).single()
        link.clearSent()
        val offer = checkNotNull(WatchWalkTransferCodec.decodeOffer(sent.payload))
        val payload = WatchWalkTransferCodec.encodeAnswer(answer(offer))
        sender.receive(WearableMessage(PHONE, WatchLinkPaths.WALK_ANSWER, payload))
    }

    /** Five seconds on, a fix [metersNorth] of the start. */
    private fun walk(metersNorth: Double) {
        clock.advanceBy(Duration.ofSeconds(5))
        location.fixes.tryEmit(fixAt(clock.nowEpochMillis(), metersNorth))
        composeRule.waitForIdle()
    }

    private fun stop() {
        tap(WatchTestTags.RECORD_STOP)
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STOP_CONFIRM).performClick()
        composeRule.waitForIdle()
    }

    private fun scrollTo(tag: String) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
    }

    private fun tap(tag: String) {
        scrollTo(tag)
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }

    private companion object {
        const val PHONE = "phone"
        const val WAITING_NOTE = "Waiting for your phone. It’ll go across on its own."
        const val SENT_NOTE = "Sent to your phone."
        const val REJECTED_NOTE = "Your phone couldn’t take a hike from this watch, so it stays here. " +
            "Update OpenHikes on your phone, then try again."
    }
}
