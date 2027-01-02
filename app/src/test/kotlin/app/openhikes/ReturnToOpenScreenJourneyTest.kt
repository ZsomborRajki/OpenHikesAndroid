package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.BackgroundTrailTracker
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingForegroundService
import app.openhikes.core.location.TrailArrivalStart
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailFollowClaim
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeNotificationPoster
import app.openhikes.core.testing.android.FakeRecordingServiceBridge
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.quicksettings.QuickSettingsCommand
import app.openhikes.quicksettings.QuickSettingsCommandRelay
import app.openhikes.shell.OpenHikeRequests
import app.openhikes.shell.shellControllersOn
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.widget.EXTRA_WIDGET_DEEP_LINK
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A screen asked for from outside the app (a notification, a widget, a launcher shortcut) that is
 * already open is returned to rather than opened a second time: one Back from it is the map, never
 * the screens that were over it and then the same screen again.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class ReturnToOpenScreenJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var service: FakeRecordingServiceBridge

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var notificationPoster: FakeNotificationPoster

    @Inject
    lateinit var settings: UserSettingsRepository

    @Inject
    lateinit var tracking: BackgroundTrailTracker

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var quickSettingsCommandRelay: QuickSettingsCommandRelay

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Inject
    lateinit var trailDraftRepository: TrailDraftRepository

    @Inject
    lateinit var draftWriteCoordinator: TrailDraftWriteCoordinator

    private val firstStop = GeoCoordinate(47.71842, 12.83177)
    private val secondStop = GeoCoordinate(47.72150, 12.83300)

    private val renderer: FakeTrailMapRenderer
        get() = trailMapRenderer as FakeTrailMapRenderer

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        quickSettingsCommandRelay.clear()
        trailWalkController.endWalk()
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun theRecordingNotificationWaitsForPermissionToDiscardAddPlace() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            startRecording()
            openAddPlace()

            scenario.deliverNewIntentKeepingLaunchIntent(recordingNotificationIntent())
            answerDiscardQuestion("Keep editing")
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()
            composeRule.onNode(hasTestTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME) and hasText("Old Spring"))
                .assertExists()

            scenario.deliverNewIntentKeepingLaunchIntent(recordingNotificationIntent())
            answerDiscardQuestion("Discard")
            waitForScreen(OpenHikesTestTags.RECORDING_SCREEN)
            waitUntilGone(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME)
            assertThat(recordingController.state.value.isActive).isTrue()
            assertBackLeadsToTheMap(from = OpenHikesTestTags.RECORDING_SCREEN)
        }
    }

    @Test
    fun aRequestIsActedOnOnceAcrossARecreationAndFindsARestoredScreen() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            startRecording()
            scenario.deliverNewIntentKeepingLaunchIntent(recordingNotificationIntent())
            openAddPlace()

            // Turning the phone does not deliver the notification's request again.
            scenario.recreate()
            waitForScreen(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()

            composeRule.onNodeWithText("Discard unsaved changes?").assertDoesNotExist()
            scenario.deliverNewIntentKeepingLaunchIntent(recordingNotificationIntent())
            answerDiscardQuestion("Discard")
            waitForScreen(OpenHikesTestTags.RECORDING_SCREEN)
            assertBackLeadsToTheMap(from = OpenHikesTestTags.RECORDING_SCREEN)
        }
    }

    @Test
    fun nearTrailAfterStartOpensOverADifferentRetainedTrailWithoutEndingTheArrival() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForScreen(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
            val meadow = saveTrail("Meadow Trail", latitude = 47.630)
            val ridge = saveTrail("Ridge Trail", latitude = 47.700)
            runBlocking {
                settings.setBackgroundTrailTrackingEnabled(true)
                hikeRepository.setAutoFollowEnabled(meadow, true)
                hikeRepository.setAutoFollowEnabled(ridge, false)
            }
            tracking.start()
            composeRule.waitUntilMainLooperShows { tracking.arming.value.isSwitchOn }
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(meadow))
            waitForHike("Meadow Trail")
            composeRule.waitUntilMainLooperShows { tracking.arming.value.armed?.hikeId == meadow }
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(ridge))
            waitForHike("Ridge Trail")
            composeRule.waitUntilMainLooperShows { trailWalkController.openedTrail.value?.hike?.id == ridge }
            assertThat(tracking.arming.value.armed?.hikeId).isEqualTo(meadow)
            scenario.moveToState(Lifecycle.State.CREATED)
            runBlocking {
                val hike = checkNotNull(hikeRepository.observeHike(meadow).first())
                assertThat(trailWalkController.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
            }
            val arrival = checkNotNull(trailWalkController.sessionState.value.arrivingTrail)
            val tap = shadowOf(notificationPoster.postedNotifications.last().second.contentIntent).savedIntent
            scenario.onActivity { activity ->
                activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
                    override fun onStart(owner: LifecycleOwner) {
                        owner.lifecycle.removeObserver(this)
                        val launch = activity.intent
                        activity.deliverNewIntent(tap)
                        activity.intent = launch
                    }
                })
            }
            scenario.moveToState(Lifecycle.State.RESUMED)

            waitForHike("Meadow Trail")
            composeRule.waitUntilMainLooperShows { trailWalkController.openedTrail.value?.hike?.id == meadow }
            assertThat(trailWalkController.sessionState.value.arrivingTrail).isEqualTo(arrival)
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(ridge))
            waitForHike("Ridge Trail")
            composeRule.waitUntilMainLooperShows { !trailWalkController.sessionState.value.isConfirmingArrival }
        }
    }

    @Test
    fun nearTrailOpensBeforeTheNewDetailExistsWhileAndroidStartsTheService() =
        openDuringRefresh(Detail.NEW, duringStart = true)

    @Test
    fun nearTrailReturnsBeforeTheCoveredDetailCanRefresh() = openDuringRefresh(Detail.COVERED, duringStart = false)

    @Test
    fun nearTrailOpensBeforeTheNewDetailExistsAfterServiceStart() = openDuringRefresh(Detail.NEW, duringStart = false)

    @Test
    fun nearTrailReturnsWhileAndroidStartsTheService() = openDuringRefresh(Detail.COVERED, duringStart = true)

    @Test
    fun nearTrailFindsTheTopDetailBeforeItsFirstFrameWhileAndroidStartsTheService() =
        openDuringRefresh(Detail.TOP, duringStart = true)

    @Test
    fun nearTrailClosesMapModesBeforeTheTopDetailHasClaimedTheMap() =
        openDuringRefresh(Detail.UNDER_MAP_MODES, duringStart = false)

    @Test
    fun backToARetainedTrailThenLeavingBeforeTheServiceRepliesCancelsTheArrival() =
        openDuringRefresh(Detail.PUBLISHED, duringStart = true)

    @Test
    fun rotatingAfterLandingThenGoingBackAndLeavingBeforeTheServiceRepliesCancelsTheArrival() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForScreen(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
            val meadow = saveTrail("Meadow Trail", latitude = 47.630)
            val ridge = saveTrail("Ridge Trail", latitude = 47.700)
            val hike = runBlocking {
                settings.setBackgroundTrailTrackingEnabled(true)
                hikeRepository.setAutoFollowEnabled(meadow, true)
                hikeRepository.setAutoFollowEnabled(ridge, false)
                checkNotNull(hikeRepository.observeHike(meadow).first())
            }
            tracking.start()
            composeRule.waitUntilMainLooperShows { tracking.arming.value.isSwitchOn }
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(ridge))
            waitForHike("Ridge Trail")
            composeRule.waitUntilMainLooperShows { trailWalkController.openedTrail.value?.hike?.id == ridge }
            scenario.moveToState(Lifecycle.State.CREATED)
            val started = CompletableDeferred<Unit>()
            val reply = CompletableDeferred<Unit>()
            service.onEnsureStarted = {
                started.complete(Unit)
                reply.await()
            }
            runBlocking {
                val result = async { trailWalkController.confirmArrival(hike) }
                try {
                    select<Unit> {
                        started.onAwait {}
                        result.onAwait { error("Service was never asked to start ($it)") }
                    }
                    val arrival = checkNotNull(trailWalkController.sessionState.value.arrivingTrail)
                    val tap = followNotificationIntent(meadow)
                        .putExtra(RecordingForegroundService.EXTRA_ARRIVAL_ID, arrival.arrivalId)
                    scenario.deliverNewIntentKeepingLaunchIntent(tap)
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    waitForHike("Meadow Trail")
                    scenario.recreate()
                    waitForHike("Meadow Trail")
                    Espresso.pressBack()
                    waitForHike("Ridge Trail")
                    scenario.moveToState(Lifecycle.State.CREATED)
                } finally {
                    service.onEnsureStarted = null
                    reply.complete(Unit)
                }
                assertThat(result.await()).isEqualTo(TrailArrivalStart.NOT_STARTED)
            }
            composeRule.waitUntilMainLooperShows { trailWalkController.openedTrail.value?.hike?.id == ridge }
        }
    }

    private enum class Detail { NEW, COVERED, TOP, UNDER_MAP_MODES, PUBLISHED }

    private fun openDuringRefresh(detail: Detail, duringStart: Boolean) {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForScreen(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
            val meadow = saveTrail("Meadow Trail", latitude = 47.630)
            val ridge = saveTrail("Ridge Trail", latitude = 47.700)
            runBlocking {
                settings.setBackgroundTrailTrackingEnabled(true)
                hikeRepository.setAutoFollowEnabled(meadow, true)
                hikeRepository.setAutoFollowEnabled(ridge, false)
            }
            tracking.start()
            composeRule.waitUntilMainLooperShows { tracking.arming.value.isSwitchOn }
            val arriving = checkNotNull(runBlocking { hikeRepository.observeHike(meadow).first() })
            val previous = checkNotNull(runBlocking { hikeRepository.observeHike(ridge).first() })
            val shell = shellControllersOn(MapHomeRoute)
            val claims = MapClaimCoordinator()
            val walks = trailWalkController
            fun register(hike: Hike): TrailFollowClaim {
                val route = HikeDetailRoute(hike.id)
                val profile = RouteProfile.from(hike.route)
                val follow = TrailFollowClaim(
                    publishIfPresent = {
                        walks.attachForegroundHike(hike, profile, hikeRepository.hikeGeneration(hike.id))
                        true
                    },
                    release = { walks.detachForegroundHike(hike.id) }
                )
                claims.registerClaim(MapClaim(route, shell.backStack.indexOf(route), trailFollow = follow))
                return follow
            }
            if (detail == Detail.COVERED) {
                shell.navigator.navigate(HikeDetailRoute(meadow))
                register(arriving)
            }
            shell.navigator.navigate(HikeDetailRoute(ridge))
            val old = register(previous)
            composeRule.waitUntilMainLooperShows { walks.openedTrail.value?.hike?.id == ridge }
            if (detail == Detail.PUBLISHED) {
                shell.navigator.navigate(HikeDetailRoute(meadow))
                register(arriving)
                composeRule.waitUntilMainLooperShows { walks.openedTrail.value?.hike?.id == meadow }
            }
            if (detail == Detail.TOP || detail == Detail.UNDER_MAP_MODES) {
                shell.navigator.navigate(HikeDetailRoute(meadow))
                if (detail == Detail.UNDER_MAP_MODES) {
                    shell.navigator.navigate(MapModesRoute)
                    claims.syncBackStack(shell.backStack.toList())
                }
            }
            scenario.moveToState(Lifecycle.State.CREATED)
            fun tap() {
                val requests = OpenHikeRequests(walks, claims)
                requests.onStart()
                requests.request(meadow, checkNotNull(walks.sessionState.value.arrivingTrail).arrivalId)
                requests.onResume()
                checkNotNull(requests.pending).land(shell) {}
                if (detail == Detail.PUBLISHED) {
                    check(shell.navigator.pop())
                    requests.onStop(recreating = false)
                    walks.onAppBackgrounded()
                    return
                }
                claims.refreshTrail(old)
                claims.syncBackStack(shell.backStack.toList())
                claims.refreshTrail(old)
                if (detail != Detail.COVERED) register(arriving)
            }
            try {
                if (duringStart) service.onEnsureStarted = { tap() }
                val result = runBlocking { walks.confirmArrival(arriving) }
                if (!duringStart) tap()
                if (detail == Detail.PUBLISHED) {
                    assertThat(result).isEqualTo(TrailArrivalStart.NOT_STARTED)
                    assertThat(walks.sessionState.value.isConfirmingArrival).isFalse()
                    composeRule.waitUntilMainLooperShows { walks.openedTrail.value?.hike?.id == ridge }
                    return@use
                }
                assertThat(result).isEqualTo(TrailArrivalStart.CONFIRMING)
                composeRule.waitUntilMainLooperShows { walks.openedTrail.value?.hike?.id == meadow }
                assertThat(walks.sessionState.value.isConfirmingArrival).isTrue()
                if (detail != Detail.COVERED) {
                    shell.navigator.pop()
                    composeRule.waitUntilMainLooperShows { walks.openedTrail.value?.hike?.id == ridge }
                    assertThat(walks.sessionState.value.isConfirmingArrival).isFalse()
                }
            } finally {
                service.onEnsureStarted = null
            }
        }
    }

    @Test
    fun theFollowNotificationReturnsToTheFollowedTrailUnderItsRouteStyle() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForScreen(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
            val trailId = saveTrail("Ridge Trail", latitude = 47.700)
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(trailId))
            waitForHike("Ridge Trail")
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("on_map")
            composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STYLE_ROW).performScrollTo().performClick()
            waitForScreen(OpenHikesTestTags.ROUTE_STYLE_SCREEN)
            trailWalkController.followOnceLaunched(trailId)
            composeRule.waitUntilMainLooperShows { trailWalkController.sessionState.value.isWalkActive }

            scenario.deliverNewIntentKeepingLaunchIntent(followNotificationIntent(trailId))

            waitForScreen(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            waitUntilGone(OpenHikesTestTags.ROUTE_STYLE_SCREEN)
            assertThat(trailWalkController.sessionState.value.isWalkActive).isTrue()
            assertBackLeadsToTheMap(from = OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        }
    }

    @Test
    fun aWidgetReturnsToTheHikeUnderItsOpenRouteEdit() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForScreen(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
            val trailId = saveTrail("Ridge Trail", latitude = 47.700)
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(trailId))
            waitForHike("Ridge Trail")
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("closing_actions")
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_EDIT_ROUTE).performClick()
            waitForScreen(OpenHikesTestTags.ROUTE_TRIM_SAVE)

            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(trailId))

            waitForScreen(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            waitUntilGone(OpenHikesTestTags.ROUTE_TRIM_SAVE)
            assertBackLeadsToTheMap(from = OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        }
    }

    @Test
    fun aWidgetOpensAnotherHikeOverTheOneOpenAndReturnsToOneAlreadyOpen() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForScreen(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
            val meadowId = saveTrail("Meadow Trail", latitude = 47.630)
            val ridgeId = saveTrail("Ridge Trail", latitude = 47.700)
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(meadowId))
            waitForHike("Meadow Trail")

            // Another hike opens over it, and Back returns to the first.
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(ridgeId))
            waitForHike("Ridge Trail")
            Espresso.pressBack()
            waitForHike("Meadow Trail")

            // The one underneath is returned to.
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(ridgeId))
            waitForHike("Ridge Trail")
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(meadowId))
            waitForHike("Meadow Trail")
            assertBackLeadsToTheMap(from = OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        }
    }

    @Test
    fun theMakeATrailShortcutReturnsToAnOpenTrailMaker() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForScreen(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
            val trailId = saveTrail("Ridge Trail", latitude = 47.700)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON).performClick()
            waitForScreen(OpenHikesTestTags.TRAIL_MAKER_SCREEN)
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(trailId))
            waitForScreen(OpenHikesTestTags.HIKE_DETAIL_SCREEN)

            quickSettingsCommandRelay.post(QuickSettingsCommand.OPEN_TRAIL_MAKER)

            waitForScreen(OpenHikesTestTags.TRAIL_MAKER_SCREEN)
            assertBackLeadsToTheMap(from = OpenHikesTestTags.TRAIL_MAKER_SCREEN)
        }
    }

    /** A drawing Trail Maker keeps is left without a question, as Back leaves it, and is still there. */
    @Test
    fun aRequestThatGoesBackPastTrailMakerKeepsItsDrawing() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForScreen(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
            val trailId = saveTrail("Ridge Trail", latitude = 47.700)
            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(trailId))
            waitForScreen(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            quickSettingsCommandRelay.post(QuickSettingsCommand.OPEN_TRAIL_MAKER)
            waitForScreen(OpenHikesTestTags.TRAIL_MAKER_SCREEN)
            addStop(firstStop)

            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(trailId))

            waitForScreen(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            waitUntilGone(OpenHikesTestTags.TRAIL_MAKER_SCREEN)
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_DIALOG).assertDoesNotExist()
            assertBackLeadsToTheMap(from = OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON).performClick()
            waitForScreen(OpenHikesTestTags.trailDraftPoint(1))
        }
    }

    @Test
    fun theMakeATrailShortcutGoesOnWithADrawingKeptMeanwhileAndFramesIt() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            drawATrail()
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE).performClick()
            finishUnderAnotherHike(scenario) {
                composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_KEEP_LATER).performClick()
            }

            quickSettingsCommandRelay.post(QuickSettingsCommand.OPEN_TRAIL_MAKER)

            waitForScreen(OpenHikesTestTags.trailDraftPoint(2))
            composeRule.waitForIdle()
            // The hike in between had moved the map to itself.
            val framed = renderer.handledCommands.value.filterIsInstance<MapCameraCommand.FitBounds>().last()
            assertThat(framed.bounds).isEqualTo(GeoBoundingBox.from(listOf(firstStop, secondStop)))
            assertBackLeadsToTheMap(from = OpenHikesTestTags.TRAIL_MAKER_SCREEN)
        }
    }

    @Test
    fun theMakeATrailShortcutStartsANewTrailOnceTheOpenOneWasSavedMeanwhile() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            drawATrail()
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE).performClick()
            waitForScreen(OpenHikesTestTags.TRAIL_DRAFT_NAME)
            finishUnderAnotherHike(scenario) {
                composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE).performClick()
            }

            quickSettingsCommandRelay.post(QuickSettingsCommand.OPEN_TRAIL_MAKER)

            waitForScreen(OpenHikesTestTags.TRAIL_MAKER_SCREEN)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPoint(1)).assertDoesNotExist()
            assertBackLeadsToTheMap(from = OpenHikesTestTags.TRAIL_MAKER_SCREEN)
        }
    }

    private fun drawATrail() {
        waitForScreen(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON).performClick()
        waitForScreen(OpenHikesTestTags.TRAIL_MAKER_SCREEN)
        addStop(firstStop)
        addStop(secondStop)
        waitForScreen(OpenHikesTestTags.trailDraftPoint(2))
    }

    private fun addStop(coordinate: GeoCoordinate) {
        composeRule.runOnIdle { renderer.simulateTrailDraftLongPress(coordinate) }
        waitForScreen(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
        waitUntilGone(OpenHikesTestTags.TRAIL_PLACE_SHEET)
    }

    /** [finish] writes only once a widget's hike is open over Trail Maker: a write before it is held until then. */
    private fun finishUnderAnotherHike(scenario: ActivityScenario<MainActivity>, finish: () -> Unit) {
        val gate = CompletableDeferred<Unit>()
        draftWriteCoordinator.enqueueSave(trailDraftRepository, StoredTrailDraft.Empty) {
            gate.await()
            Result.failure(IOException("Only here to be waited for"))
        }
        finish()
        scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(saveTrail("Meadow Trail", latitude = 47.630)))
        waitForHike("Meadow Trail")
        gate.complete(Unit)
        runBlocking { draftWriteCoordinator.awaitPendingWrites() }
        composeRule.waitForIdle()
    }

    private fun assertBackLeadsToTheMap(from: String) {
        Espresso.pressBack()
        waitUntilGone(from)
        // Only the home screen shows the chip that opens Trail Maker.
        waitForScreen(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON)
    }

    private fun startRecording() {
        waitForScreen(OpenHikesTestTags.RECORD_BUTTON)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        waitForScreen(OpenHikesTestTags.RECORDING_SCREEN)
        composeRule.waitUntilMainLooperShows {
            recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX
        }
        val fix = LocationFix(
            latitude = 47.71842,
            longitude = 12.83177,
            timestampEpochMillis = clock.nowEpochMillis(),
            horizontalAccuracyMeters = 4.0,
            elevationMeters = 540.0,
            verticalAccuracyMeters = 3.0,
            speedMps = 1.4
        )
        composeRule.emitFixAndWaitUntilHandled(locationFeed, fix)
    }

    private fun answerDiscardQuestion(action: String) {
        composeRule.waitUntilExactlyOneExists(hasText("Discard unsaved changes?"), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithText(action).performClick()
    }

    /** Opens Add Place over the recording and types a name into it. */
    private fun openAddPlace() {
        waitForScreen(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).performClick()
        waitForScreen(OpenHikesTestTags.RECORDING_PLACE_ADD_OWN)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PLACE_ADD_OWN).performClick()
        waitForScreen(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME).performTextReplacement("Old Spring")
    }

    private fun saveTrail(title: String, latitude: Double): HikeId = runBlocking {
        val route = listOf(
            RouteCoordinate(latitude, 12.860, elevationMeters = 520.0),
            RouteCoordinate(latitude + 0.004, 12.864, elevationMeters = 610.0)
        )
        hikeRepository.saveDrawnTrail(
            title = title,
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            route = route,
            madeOnEpochMillis = clock.nowEpochMillis()
        ).getOrThrow().id
    }

    private fun waitForHike(title: String) {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(title),
            JOURNEY_WAIT_MILLIS
        )
    }

    private fun waitForScreen(tag: String) = composeRule.waitUntilExactlyOneExists(hasTestTag(tag), JOURNEY_WAIT_MILLIS)

    private fun waitUntilGone(tag: String) = composeRule.waitUntilDoesNotExist(hasTestTag(tag), JOURNEY_WAIT_MILLIS)

    private fun recordingNotificationIntent(): Intent =
        mainIntent().putExtra(RecordingForegroundService.EXTRA_OPEN_RECORDING, true)

    private fun followNotificationIntent(hikeId: HikeId): Intent =
        mainIntent().putExtra(RecordingForegroundService.EXTRA_OPEN_WALK_HIKE_ID, hikeId.value)

    private fun widgetIntent(hikeId: HikeId): Intent =
        mainIntent().putExtra(EXTRA_WIDGET_DEEP_LINK, TrailWidgetDeepLink.hikeUri(hikeId))

    private fun mainIntent(): Intent = Intent(context, MainActivity::class.java)

    private fun launchIntent(): Intent = mainIntent()
        .putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        .putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        .putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        .putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        .putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        .putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
        .putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
}
