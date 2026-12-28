package app.openhikes

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.location.QuickSettingsRecordingCoordinator
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeTrailWidgetPins
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.quicksettings.QuickSettingsCommand
import app.openhikes.quicksettings.QuickSettingsCommandActivity
import app.openhikes.quicksettings.QuickSettingsCommandRelay
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.widget.EXTRA_WIDGET_DEEP_LINK
import app.openhikes.widget.TrailStatsWidgetReceiver
import app.openhikes.widget.TrailWidgetConfigActivity
import app.openhikes.widget.TrailWidgetSnapshotCoordinator
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class TrailWidgetJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var mapFocusGate: MapFocusGate

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var widgetSnapshotStore: WidgetSnapshotStore

    @Inject
    lateinit var trailWidgetPins: FakeTrailWidgetPins

    @Inject
    lateinit var widgetSnapshotCoordinator: TrailWidgetSnapshotCoordinator

    @Inject
    lateinit var quickSettingsCommandRelay: QuickSettingsCommandRelay

    @Inject
    lateinit var quickSettingsCoordinator: QuickSettingsRecordingCoordinator

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        quickSettingsCommandRelay.clear()
        trailWalkController.endWalk()
        recordingController.discard()
        widgetSnapshotStore.clearSelectedTrail()
        widgetSnapshotStore.prunePinnedTrails(emptySet())
        widgetSnapshotStore.clearRecording()
        widgetSnapshotStore.clearWeather()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun widgetDeepLinkOpensHikeDetailAndUpdatesSelectedTrailSnapshot() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent(seedFixture = true)).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Loop", substring = true), WAIT_TIMEOUT_MILLIS)
            val seededId = runBlocking { hikeRepository.hikes.first { it.isNotEmpty() }.first().id }

            val deepLink = Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java).apply {
                putExtra(EXTRA_WIDGET_DEEP_LINK, TrailWidgetDeepLink.hikeUri(seededId))
            }
            scenario.onActivity { activity -> activity.deliverNewIntent(deepLink) }

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                runBlocking { widgetSnapshotStore.loadSelectedTrail()?.hikeId == seededId }
            }
        }
    }

    @Test
    fun exportedMainActivityIgnoresUntrustedRecordingStartAndStopUrls() {
        val coldStartAttack = buildLaunchIntent().apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse("openhikes://recording/start")
        }
        ActivityScenario.launch<MainActivity>(coldStartAttack).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)

            // Even with an active empty recording, an exported openhikes://recording/stop URL cannot discard it.
            runBlocking { recordingController.start() }
            assertThat(recordingController.state.value.isActive).isTrue()
            val stopAttack = Intent(coldStartAttack).apply {
                putExtra(EXTRA_WIDGET_DEEP_LINK, "openhikes://recording/stop")
            }
            scenario.onActivity { activity -> activity.deliverNewIntent(stopAttack) }
            composeRule.mainClock.advanceTimeByFrame()
            assertThat(recordingController.state.value.isActive).isTrue()
            runBlocking { recordingController.discard() }
        }
    }

    @Test
    fun trustedQuickSettingsStopCommandOpensRecordingScreenWithSaveDialogUp() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            recordTwoWalkedFixes()

            val waiting = mapFocusGate.claim(underWay = MapActivity.Recording)
            launchQuickSettingsTrampoline(QuickSettingsCommand.STOP_DISCARD_PROMPT)
            // A delayed question for a previous recording should not even open this one's screen.
            launchQuickSettingsTrampoline(
                QuickSettingsCommand.STOP_DISCARD_PROMPT,
                LiveUpdateActionTarget.Recording("previous")
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()

            assertThat(mapFocusGate.holds(waiting, underWay = MapActivity.Recording)).isTrue()

            // Launch non-exported trampoline Activity just like the Quick Settings PendingIntent does.
            launchQuickSettingsTrampoline(
                QuickSettingsCommand.STOP_DISCARD_PROMPT,
                LiveUpdateActionTarget.Recording(checkNotNull(recordingController.state.value.sessionId))
            )

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_STOP_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            assertThat(mapFocusGate.holds(waiting, underWay = MapActivity.Recording)).isFalse()
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_KEEP_BUTTON).performClick()
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        }
    }

    @Test
    fun failedQuickSettingsStopOpensRecordingScreenWhereRetrySaveFinishesHike() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent(failFirstSave = true)).use {
            recordTwoWalkedFixes()

            val target = LiveUpdateActionTarget.Recording(checkNotNull(recordingController.state.value.sessionId))
            launchQuickSettingsTrampoline(QuickSettingsCommand.OPEN_SAVE_RETRY, target)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()

            // The tile's Stop Hike fails the final save and keeps the recording for a retry.
            val outcome = runBlocking { quickSettingsCoordinator.toggleRecording() }
            assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.NeedsSaveRetry(target.sessionId))
            assertThat(recordingController.state.value.canRetrySave).isTrue()

            val waiting = mapFocusGate.claim(underWay = MapActivity.Recording)
            launchQuickSettingsTrampoline(QuickSettingsCommand.OPEN_SAVE_RETRY)
            launchQuickSettingsTrampoline(QuickSettingsCommand.OPEN_SAVE_RETRY, LiveUpdateActionTarget.Recording("old"))
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()
            assertThat(mapFocusGate.holds(waiting, underWay = MapActivity.Recording)).isTrue()

            launchQuickSettingsTrampoline(QuickSettingsCommand.OPEN_SAVE_RETRY, target)

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_RETRY_SAVE),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_RETRY_SAVE).performClick()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        }
    }

    @Test
    fun trustedQuickSettingsStartCommandStartsRecordingOnceMainActivityIsResumed() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
            launchQuickSettingsTrampoline(QuickSettingsCommand.START_RECORDING)

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                val state = recordingController.state.value
                state.isCapturingFixes && state.isActive && state.sessionId != null
            }
            val startedState = recordingController.state.value
            assertThat(startedState.isCapturingFixes).isTrue()
            assertThat(startedState.isActive).isTrue()
            assertThat(startedState.sessionId).isNotNull()
        }
    }

    @Test
    fun trustedQuickSettingsStartAndWalkConflictCommandsWorkInResumedForegroundActivity() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent(seedFixture = true)).use {
            composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Loop", substring = true), WAIT_TIMEOUT_MILLIS)
            val seededId = runBlocking { hikeRepository.hikes.first { it.isNotEmpty() }.first().id }
            trailWalkController.followOnceLaunched(seededId)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                trailWalkController.sessionState.value.isWalkActive
            }

            launchQuickSettingsTrampoline(QuickSettingsCommand.WALK_END_CONFLICT)

            composeRule.waitUntilAtLeastOneExists(hasText("End active hike to record?"), WAIT_TIMEOUT_MILLIS)
            composeRule.onNode(hasText("End active hike to record?")).assertIsDisplayed()
        }
    }

    @Test
    fun androidsTimeChangeBroadcastPutsAFollowedWalksWidgetOnTheNewClock() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent(seedFixture = true)).use {
            composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Loop", substring = true), WAIT_TIMEOUT_MILLIS)
            val seededId = runBlocking { hikeRepository.hikes.first { it.isNotEmpty() }.first().id }
            trailWalkController.followOnceLaunched(seededId)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                runBlocking { widgetSnapshotStore.loadSelectedTrail()?.walk != null }
            }

            clock.set(clock.now().plus(Duration.ofHours(1)))
            TrailStatsWidgetReceiver().onReceive(
                ApplicationProvider.getApplicationContext(),
                Intent(Intent.ACTION_TIME_CHANGED)
            )

            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                runBlocking { widgetSnapshotStore.loadSelectedTrail()?.updatedAtEpochMillis == clock.nowEpochMillis() }
            }
        }
    }

    @Test
    fun widgetConfigActivityPinsSelectedHikeIntoWidgetSnapshotStore() {
        val seededId = ActivityScenario.launch<MainActivity>(buildLaunchIntent(seedFixture = true)).use {
            composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Loop", substring = true), WAIT_TIMEOUT_MILLIS)
            runBlocking { hikeRepository.hikes.first { it.isNotEmpty() }.first().id }
        }

        val configIntent = Intent(ApplicationProvider.getApplicationContext(), TrailWidgetConfigActivity::class.java)
            .apply { putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID) }

        ActivityScenario.launch<TrailWidgetConfigActivity>(configIntent).use {
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WIDGET_CONFIG_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.WIDGET_CONFIG_SELECTED_TRAIL).assertIsDisplayed()
            val hikeOptionTag = OpenHikesTestTags.widgetConfigHikeOption(seededId.value)
            composeRule.waitUntilExactlyOneExists(hasTestTag(hikeOptionTag), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(hikeOptionTag).performClick()

            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                runBlocking { widgetSnapshotStore.loadPinnedTrail(seededId) != null }
            }
            val pinned = runBlocking { widgetSnapshotStore.loadPinnedTrail(seededId) }
            assertThat(pinned?.hikeId).isEqualTo(seededId)
            assertThat(pinned?.polyline).isNotEmpty()
        }
    }

    @Test
    fun pinnedTrailSnapshotRefreshesWhenItsSavedRouteChangesWhileAnotherHikeIsSelected() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use { scenario ->
            val routeA = listOf(
                RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
                RouteCoordinate(47.634, 12.864, elevationMeters = 610.0)
            )
            val routeB = listOf(
                RouteCoordinate(47.700, 12.900, elevationMeters = 800.0),
                RouteCoordinate(47.706, 12.908, elevationMeters = 940.0)
            )
            val (hikeA, hikeB) = runBlocking {
                val savedA = saveDrawnHike("Pinned Meadow Trail", routeA, clock.nowEpochMillis())
                val savedB = saveDrawnHike("Selected Ridge Trail", routeB, clock.nowEpochMillis() + 1_000L)
                widgetSnapshotStore.savePinnedTrail(
                    SharedTrailSnapshot.fromHike(savedA, updatedAtEpochMillis = clock.nowEpochMillis())
                )
                trailWidgetPins.savePinnedHikeId(PLACED_WIDGET_ID, savedA.id)
                widgetSnapshotCoordinator.onInstalledWidgetsChanged()
                savedA to savedB
            }

            val deepLinkB = Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java).apply {
                putExtra(EXTRA_WIDGET_DEEP_LINK, TrailWidgetDeepLink.hikeUri(hikeB.id))
            }
            scenario.onActivity { activity -> activity.deliverNewIntent(deepLinkB) }
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                runBlocking { widgetSnapshotStore.loadSelectedTrail()?.hikeId == hikeB.id }
            }

            // Edit hike A's route in Room while hike B is selected and title, tint, and library IDs stay unchanged.
            val editedRouteA = listOf(
                RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
                RouteCoordinate(47.638, 12.874, elevationMeters = 780.0),
                RouteCoordinate(47.646, 12.888, elevationMeters = 960.0)
            )
            val editedLine = editedLineFor(editedRouteA)
            val outcome = runBlocking { hikeRepository.applyRouteEdit(hikeA.id, routeA, editedLine) }
            assertThat(outcome).isInstanceOf(RouteEditOutcome.Saved::class.java)

            val expectedSnapshot = SharedTrailSnapshot.fromHike(
                hike = hikeA.copy(route = editedRouteA, distanceMeters = editedLine.lengthMeters),
                updatedAtEpochMillis = clock.nowEpochMillis()
            )
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                runBlocking {
                    widgetSnapshotStore.loadPinnedTrail(hikeA.id)?.polyline == expectedSnapshot.polyline
                }
            }
            val refreshedPinned = checkNotNull(runBlocking { widgetSnapshotStore.loadPinnedTrail(hikeA.id) })
            assertThat(refreshedPinned.hasSameTrailContent(expectedSnapshot)).isTrue()
            assertThat(runBlocking { widgetSnapshotStore.loadSelectedTrail()?.hikeId }).isEqualTo(hikeB.id)
        }
    }

    private suspend fun saveDrawnHike(title: String, route: List<RouteCoordinate>, madeOnEpochMillis: Long) =
        hikeRepository.saveDrawnTrail(
            title = title,
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            route = route,
            madeOnEpochMillis = madeOnEpochMillis
        ).getOrThrow()

    private fun editedLineFor(route: List<RouteCoordinate>): EditedLine = EditedLine(
        route = route,
        lengthMeters = RouteGeometry.routeLengthMeters(route),
        removedMeters = 0.0,
        removedSeconds = 0.0,
        revision = TrailWalkRecord.routeRevision(route),
        start = EditedLine.ClockEnd.Unchanged,
        end = EditedLine.ClockEnd.Unchanged,
        cuts = EditedLine.Cuts(range = null),
        steps = emptyList(),
        notOnFoot = RouteEdit.NotOnFoot(isChecked = true)
    )

    private fun recordTwoWalkedFixes() {
        runBlocking {
            recordingController.start()
            emitFix(latitude = 47.71842, elevationMeters = 540.0)
            clock.advanceBy(Duration.ofSeconds(10))
            emitFix(latitude = 47.71900, elevationMeters = 545.0)
        }
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { recordingController.stats.value.pointCount >= 2 }
    }

    private suspend fun emitFix(latitude: Double, elevationMeters: Double) {
        locationFeed.emitFix(
            LocationFix(
                latitude = latitude,
                longitude = 12.83177,
                timestampEpochMillis = clock.nowEpochMillis(),
                horizontalAccuracyMeters = 4.0,
                elevationMeters = elevationMeters,
                verticalAccuracyMeters = 3.0,
                speedMps = 1.4
            )
        )
    }

    private fun launchQuickSettingsTrampoline(command: QuickSettingsCommand, target: LiveUpdateActionTarget? = null) {
        val trampolineIntent = QuickSettingsCommandActivity.createIntent(
            ApplicationProvider.getApplicationContext(),
            command,
            target
        )
        val controller = Robolectric.buildActivity(QuickSettingsCommandActivity::class.java, trampolineIntent).create()
        val activity = controller.get()
        assertThat(activity.isFinishing).isTrue()
        assertThat(Shadows.shadowOf(activity).nextStartedActivity?.component?.className)
            .isEqualTo(MainActivity::class.java.name)
        controller.destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun buildLaunchIntent(seedFixture: Boolean = false, failFirstSave: Boolean = false): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
            putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
            if (seedFixture) {
                putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
            }
            if (failFirstSave) putExtra(LaunchConfigReader.EXTRA_FAIL_FIRST_SAVE, "true")
        }
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
        const val PLACED_WIDGET_ID = 7
    }
}
