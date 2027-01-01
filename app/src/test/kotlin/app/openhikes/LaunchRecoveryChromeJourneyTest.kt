package app.openhikes

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.di.DatabaseModule
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.quicksettings.QuickSettingsCommand
import app.openhikes.quicksettings.QuickSettingsCommandRelay
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every launch looks for a recording the last one left unfinished. While it looks, the home map is
 * the one a launch with nothing to restore ends on: Record stays, nothing says that a session is
 * being restored, and on a short phone My Location does not take Record's place for a moment.
 *
 * Record tapped meanwhile shows that it works, and comes to what a tap after the look does: the
 * question about the walk the last launch left open, or else one recording. So does a Start from the
 * Quick Settings tile or the launcher shortcut, also when the phone is turned while it waits.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@UninstallModules(DatabaseModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class LaunchRecoveryChromeJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var quickSettingsCommandRelay: QuickSettingsCommandRelay

    @Before
    fun setUp() {
        lookStarted = CompletableDeferred()
        lookMayEnd = CompletableDeferred()
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        lookMayEnd.complete(Unit)
        quickSettingsCommandRelay.clear()
        trailWalkController.endWalk()
        recordingController.discard()
    }

    @Test
    fun recordTappedDuringTheLookAsksAboutTheWalkTheLastLaunchLeftOpen() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            waitForTheLook()
            leaveAWalkOpen()
            tapRecordAndSeeItWork()

            lookMayEnd.complete(Unit)

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WALK_RECORDING_CONFIRM_DIALOG),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()
            assertThat(trailWalkController.sessionState.value.isWalkActive).isTrue()
            assertThat(recordingController.state.value.sessionId).isNull()
        }
    }

    @Test
    fun recordTappedDuringTheLookStartsARecordingOnceNothingIsFound() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            waitForTheLook()
            tapRecordAndSeeItWork()

            lookMayEnd.complete(Unit)

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_SCREEN),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilMainLooperShows { recordingController.state.value.isCapturingFixes }
        }
    }

    @Test
    fun aStartFromTheTileDuringTheLookRecordsOnceNothingIsFound() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            waitForTheLook()
            startFromTheTile()

            lookMayEnd.complete(Unit)

            assertOneRecordingOnItsScreen()
        }
    }

    @Test
    fun aStartFromTheTileDuringTheLookSurvivesATurnedPhone() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForTheLook()
            startFromTheTile()
            scenario.recreate()
            composeRule.waitForIdle()
            assertThat(recordingController.state.value.sessionId).isNull()

            lookMayEnd.complete(Unit)

            assertOneRecordingOnItsScreen()
        }
    }

    @Test
    fun aSecondStartFromTheTileDuringTheLookIsTheSameRecording() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForTheLook()
            startFromTheTile()
            scenario.recreate()
            startFromTheTile()

            lookMayEnd.complete(Unit)

            assertOneRecordingOnItsScreen()
        }
    }

    @Test
    fun aStartFromTheTileDuringTheLookAsksAboutTheOpenWalkAfterATurnedPhone() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForTheLook()
            leaveAWalkOpen()
            startFromTheTile()
            scenario.recreate()

            lookMayEnd.complete(Unit)

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WALK_RECORDING_CONFIRM_DIALOG),
                JOURNEY_WAIT_MILLIS
            )
            assertThat(trailWalkController.sessionState.value.isWalkActive).isTrue()
            assertThat(recordingController.state.value.sessionId).isNull()
        }
    }

    /** An exported link starts nothing itself: what waits is the screen with the Start button. */
    @Test
    fun theAssistantsStartLinkDuringTheLookOnlyOpensTheScreenAfterATurnedPhone() {
        val link = launchIntent().setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse(TrailWidgetDeepLink.askToStartRecordingUri()))
        ActivityScenario.launch<MainActivity>(link).use { scenario ->
            waitForTheLook()
            scenario.recreate()

            lookMayEnd.complete(Unit)

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), JOURNEY_WAIT_MILLIS)
            composeRule.waitForIdle()
            assertThat(recordingController.isStartPending).isFalse()
            assertThat(recordingController.state.value.sessionId).isNull()
        }
    }

    /** As for the map's Record: the start neither runs on without the app nor waits for the next launch. */
    @Test
    fun aStartFromTheTileDuringTheLookEndsWithAnAppLeftByBack() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            waitForTheLook()
            startFromTheTile()
            leaveWithBack(scenario)
        }
        lookMayEnd.complete(Unit)

        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            composeRule.waitUntilMainLooperShows { recordingController.state.value.recoverySettled }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()
            assertThat(recordingController.isStartPending).isFalse()
            assertThat(recordingController.state.value.sessionId).isNull()
        }
    }

    @Test
    fun recordStaysWhileALaunchLooksForAnUnfinishedRecording() {
        assertSameWhileLookingAndAfter {
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS).assertDoesNotExist()
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h600dp-port")
    fun onAShortPhoneMyLocationNeverTakesRecordsPlace() {
        assertSameWhileLookingAndAfter {
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).assertIsNotDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).assertIsDisplayed()
        }
    }

    private fun startFromTheTile() {
        quickSettingsCommandRelay.post(QuickSettingsCommand.START_RECORDING)
        composeRule.waitUntilMainLooperShows { quickSettingsCommandRelay.pendingCommand.value == null }
    }

    /** Back lowers the raised sheet before it leaves, and each step has to be drawn before the next one. */
    private fun leaveWithBack(scenario: ActivityScenario<MainActivity>) {
        var hasLeft = false
        repeat(MOST_BACKS_TO_LEAVE) {
            if (hasLeft) return
            scenario.onActivity { activity ->
                activity.onBackPressedDispatcher.onBackPressed()
                hasLeft = activity.isFinishing
            }
            composeRule.waitForIdle()
        }
        assertWithMessage("Back left OpenHikes within $MOST_BACKS_TO_LEAVE presses").that(hasLeft).isTrue()
    }

    private fun assertOneRecordingOnItsScreen() {
        composeRule.waitUntilMainLooperShows { recordingController.state.value.isCapturingFixes }
        val sessionId = recordingController.state.value.sessionId
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), JOURNEY_WAIT_MILLIS)
        composeRule.waitForIdle()
        assertThat(recordingController.isStartPending).isFalse()
        assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
    }

    private fun assertSameWhileLookingAndAfter(assertHomeMap: () -> Unit) {
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            waitForTheLook()
            assertHomeMap()

            lookMayEnd.complete(Unit)
            composeRule.waitUntilMainLooperShows { recordingController.state.value.recoverySettled }
            composeRule.waitForIdle()
            assertHomeMap()
        }
    }

    private fun waitForTheLook() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_BUTTON), JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilMainLooperShows { lookStarted.isCompleted }
        composeRule.waitForIdle()
    }

    private fun tapRecordAndSeeItWork() {
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Record hike")
            .assert(hasStateDescription("Checking…"))
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()
    }

    /** As the last launch would have, had it ended while the hiker followed the seeded trail. */
    private fun leaveAWalkOpen() = runBlocking {
        val hike = hikeRepository.hikes.first().single()
        val now = clock.now().toEpochMilli()
        val walk = TrailWalkRecord(
            hikeId = hike.id.value,
            startedAtEpochMillis = now - 60_000L,
            routeDistanceMeters = hike.distanceMeters
        )
        hikeRepository.saveWalkInProgress(hike.id, walk)
    }

    private fun launchIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        }

    /**
     * A library in memory that keeps the recorder waiting. The recorder asks where the library is
     * once it has read its journal, so the launch stays at that point until the test lets it go on.
     */
    @Module
    @InstallIn(SingletonComponent::class)
    object HeldLibraryModule {
        @Provides
        @Singleton
        fun provideDatabases(@ApplicationContext context: Context): OpenHikesDatabases =
            OpenHikesDatabases.inMemory(context)

        @Provides
        fun provideDatabase(databases: OpenHikesDatabases): OpenHikesDatabase = databases.portable

        @Provides
        fun provideLocalDatabase(databases: OpenHikesDatabases): OpenHikesLocalDatabase = databases.local

        @Provides
        fun provideLibraryStorage(recordingController: Provider<RecordingController>): LibraryStorage = LibraryStorage {
            if (recordingController.get().state.value.phase == RecordingPhase.RECOVERING) {
                lookStarted.complete(Unit)
                lookMayEnd.await()
            }
            LibraryStorageState.DURABLE
        }
    }

    private companion object {
        const val MOST_BACKS_TO_LEAVE = 5

        /** Done once the recorder has read its journal and waits to go on. */
        var lookStarted = CompletableDeferred<Unit>()

        /** Lets the recorder go on. */
        var lookMayEnd = CompletableDeferred<Unit>()
    }
}
