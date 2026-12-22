package app.openhikes

import android.app.Application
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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.di.DatabaseModule
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingForegroundService
import app.openhikes.core.location.TrackJournal
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.quicksettings.QuickSettingsCommand
import app.openhikes.quicksettings.QuickSettingsCommandActivity
import app.openhikes.quicksettings.QuickSettingsCommandRelay
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.time.Duration
import java.time.ZoneOffset
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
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

/**
 * A hike recorded on a launch that could not open the hike library, end to end, over two
 * processes, each its own test and so its own app graph and recording engine.
 *
 * On the first, the recording screen records, pauses and resumes as on any launch and says where
 * the recording is kept; its Stop and Save keep the hike rather than saving it into the stand-in,
 * and the card that stands where Start would shows which hike waits, shares its GPX file and keeps
 * it, and asks before discarding it.
 *
 * The second is a cold launch that opens the library, reached through the *Record a hike* shortcut
 * with the kept hike's journal on disk: the hike is saved once, with its name and its pause and
 * without a rating question, before the shortcut's recording starts.
 *
 * A trail drawn on such a launch is kept nowhere either, so the recording notification asks about
 * it, as Back does, before it goes back past Trail Maker to the recording.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@UninstallModules(DatabaseModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class RecordingWithoutLibraryJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var reviewPrompt: FakeAppReviewPrompt

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var quickSettingsCommandRelay: QuickSettingsCommandRelay

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        libraryState = LibraryStorageState.TEMPORARY
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        quickSettingsCommandRelay.clear()
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun aHikeRecordedWithoutTheLibraryIsKeptAndCanBeSharedWithoutBeingLetGo() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS).performClick()

            startRecordingFromToolbar()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_LIBRARY_UNAVAILABLE_NOTICE),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_LIBRARY_UNAVAILABLE_NOTICE).performScrollTo()
            walk(47.71842, 47.71900)
            composeRule.waitUntilAtLeastOneExists(hasText("Recording"), timeoutMillis = WAIT_TIMEOUT_MILLIS)

            pauseForTwoMinutes()
            walk(47.72000, 47.72060)
            composeRule.waitUntilMainLooperShows { recordingController.stats.value.pointCount == 4 }

            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD))
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD).performTextReplacement(HIKE_NAME)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON).performClick()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_KEPT_NOTICE),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_START_BUTTON).assertDoesNotExist()
            composeRule.onNodeWithText(HIKE_NAME).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_SUMMARY, useUnmergedTree = true)
                .performScrollTo()
                .assertIsDisplayed()
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(runBlocking { hikeRepository.hikes.first() }).isEmpty()
            val kept = File(journalDir, TrackJournal.JOURNAL_FILE_NAME).readBytes()

            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_SHARE_BUTTON).performScrollTo().performClick()
            val shared = awaitSharedFile()
            assertThat(shared).contains("<name>$HIKE_NAME</name>")
            // The pause is a break between track segments, as in a saved hike's file.
            assertThat(Regex("<trkseg>").findAll(shared).count()).isEqualTo(2)
            assertThat(File(journalDir, TrackJournal.JOURNAL_FILE_NAME).readBytes()).isEqualTo(kept)

            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_BUTTON).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_DIALOG))
            composeRule.waitUntilAtLeastOneExists(hasText(HIKE_NAME, substring = true))
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_CANCEL_BUTTON).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_DIALOG))
            assertThat(recordingController.state.value.keptRecording).isNotNull()
            assertThat(File(journalDir, TrackJournal.JOURNAL_FILE_NAME).readBytes()).isEqualTo(kept)
        }
    }

    @Test
    fun aColdLaunchThatOpensTheLibrarySavesTheKeptHikeOnceBeforeTheShortcutStartsAnother() {
        val keptId = writeKeptJournal()
        libraryState = LibraryStorageState.DURABLE
        val mainIntent = launchTrampolineFromLauncher(RECORD_HIKE)

        ActivityScenario.launch<MainActivity>(mainIntent.withJourneyLaunchConfig()).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilMainLooperShows { recordingController.state.value.isCapturingFixes }

            val saved = runBlocking { hikeRepository.hikes.first() }.single()
            assertThat(saved.id.value).isEqualTo(keptId)
            assertThat(saved.displayTitle).isEqualTo(HIKE_NAME)
            assertThat(recordingController.state.value.keptRecording).isNull()
            assertThat(recordingController.state.value.sessionId).isNotEqualTo(keptId)
            val history = runBlocking {
                hikeRepository.computeLibraryHistory(clock.now().toEpochMilli(), ZoneOffset.UTC).getOrThrow()
            }
            assertThat(history.months.flatMap { month -> month.entries }.map { entry -> entry.key })
                .containsExactly("hike:$keptId")
            // The pause is a break in the saved hike, as it is in any recording's.
            val exported = runBlocking { hikeRepository.prepareShareFile(saved.id, HikeExportFormat.GPX).getOrThrow() }
            assertThat(Regex("<trkseg>").findAll(exported.file.readText()).count()).isEqualTo(2)
            assertThat(reviewPrompt.asked).isEmpty()
        }
    }

    @Test
    fun theRecordingNotificationAsksAboutATrailThatWouldBeLostBeforeGoingBackToTheRecording() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS).performClick()
            startRecordingFromToolbar()
            quickSettingsCommandRelay.post(QuickSettingsCommand.OPEN_TRAIL_MAKER)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_TEMPORARY_STORAGE_NOTICE),
                WAIT_TIMEOUT_MILLIS
            )
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            composeRule.runOnIdle { renderer.simulateTrailDraftLongPress(GeoCoordinate(47.71842, 12.83177)) }
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET), WAIT_TIMEOUT_MILLIS)

            // The hiker may stay: the drawing is as it was, and the recording goes on underneath.
            scenario.deliverNewIntentKeepingLaunchIntent(recordingNotificationIntent())
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            Espresso.pressBack()
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPoint(1)).performScrollTo().assertIsDisplayed()
            assertThat(recordingController.state.value.isActive).isTrue()

            // Or let it go, which leads to the recording itself, with the map one Back away.
            scenario.deliverNewIntentKeepingLaunchIntent(recordingNotificationIntent())
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_DISCARD),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_DISCARD).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN), WAIT_TIMEOUT_MILLIS)
            Espresso.pressBack()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
        }
    }

    /**
     * The journal a Stop on a launch that could not open the library leaves: a walk with a pause,
     * ended, named by the hiker, and named by the Stop. Written before this test's app opens it.
     */
    private fun writeKeptJournal(): String = runBlocking {
        val sessionId = UUID.randomUUID().toString()
        val journal = TrackJournal(journalDir, clock, ioDispatcher)
        val startedAt = clock.now().toEpochMilli()
        journal.start(sessionId = sessionId, startedAtEpochMillis = startedAt, title = "Morning Hike")
        listOf(47.71842, 47.71900, 47.71960).forEach { latitude -> journal.append(pointAt(latitude)) }
        journal.pause(atEpochMillis = clock.now().toEpochMilli())
        clock.advanceBy(Duration.ofMinutes(3))
        journal.resume(atEpochMillis = clock.now().toEpochMilli())
        // The first fix after a pause is marked as one, as the engine marks it.
        journal.append(pointAt(47.72100, flags = RecordingPointFlags.RESUMED))
        listOf(47.72160, 47.72220).forEach { latitude -> journal.append(pointAt(latitude)) }
        journal.finish(atEpochMillis = clock.now().toEpochMilli(), title = "Morning Hike", customName = HIKE_NAME)
        journal.close()
        clock.advanceBy(Duration.ofHours(1))
        sessionId
    }

    private fun pointAt(latitude: Double, flags: Int = RecordingPointFlags.NONE): RecordingPoint = RecordingPoint(
        latitude = latitude,
        longitude = 12.83177,
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 540.0,
        speedMps = 1.4,
        flags = flags
    ).also { clock.advanceBy(Duration.ofSeconds(10)) }

    /** The GPX file handed to the share sheet, read as the app picked there would read it. */
    private fun awaitSharedFile(): String {
        val application = Shadows.shadowOf(context as Application)
        composeRule.waitUntilMainLooperShows { application.peekNextStartedActivity()?.action == Intent.ACTION_CHOOSER }
        val chooser = checkNotNull(application.nextStartedActivity)
        val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(send.type).isEqualTo(HikeExportFormat.GPX.mimeType)
        val uri = checkNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        return checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes().decodeToString() }
    }

    /**
     * Starts [shortcutId]'s intent as a launcher does and returns the MainActivity intent the
     * trampoline hands off to.
     */
    private fun launchTrampolineFromLauncher(shortcutId: String): Intent {
        val shortcut = ShortcutsXml.staticShortcuts(context).single { it.id == shortcutId }
        val launch = Intent(shortcut.intent).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_TASK_ON_HOME
        )
        val controller = Robolectric.buildActivity(QuickSettingsCommandActivity::class.java, launch).create()
        val handedOff = checkNotNull(Shadows.shadowOf(controller.get()).nextStartedActivity)
        controller.destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return handedOff
    }

    private fun pauseForTwoMinutes() {
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PAUSE_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.RECORDING_RESUME_BUTTON),
            WAIT_TIMEOUT_MILLIS
        )
        clock.advanceBy(Duration.ofMinutes(2))
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_RESUME_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.RECORDING_PAUSE_BUTTON),
            WAIT_TIMEOUT_MILLIS
        )
    }

    private fun launchIntent(): Intent = Intent(context, MainActivity::class.java).withJourneyLaunchConfig()

    private fun recordingNotificationIntent(): Intent = Intent(context, MainActivity::class.java)
        .putExtra(RecordingForegroundService.EXTRA_OPEN_RECORDING, true)

    private fun Intent.withJourneyLaunchConfig(): Intent = apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
    }

    private fun startRecordingFromToolbar() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
        composeRule.waitUntilMainLooperShows { recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX }
    }

    /** Two fixes ten seconds apart, each handled before the next. */
    private fun walk(fromLatitude: Double, toLatitude: Double) {
        composeRule.emitFixAndWaitUntilHandled(locationFeed, fixAt(fromLatitude))
        clock.advanceBy(Duration.ofSeconds(10))
        composeRule.emitFixAndWaitUntilHandled(locationFeed, fixAt(toLatitude))
    }

    private fun fixAt(latitude: Double) = LocationFix(
        latitude = latitude,
        longitude = 12.83177,
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 540.0,
        verticalAccuracyMeters = 3.0,
        speedMps = 1.4
    )

    /**
     * The library as each launch has it: in memory, as every journey's is, with the storage state
     * the test sets for its launch.
     */
    @Module
    @InstallIn(SingletonComponent::class)
    object LaunchLibraryModule {
        @Provides
        @Singleton
        fun provideDatabases(@ApplicationContext context: Context): OpenHikesDatabases =
            OpenHikesDatabases.inMemory(context)

        @Provides
        fun provideDatabase(databases: OpenHikesDatabases): OpenHikesDatabase = databases.portable

        @Provides
        fun provideLocalDatabase(databases: OpenHikesDatabases): OpenHikesLocalDatabase = databases.local

        @Provides
        fun provideLibraryStorage(): LibraryStorage = LibraryStorage { libraryState }
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
        const val HIKE_NAME = "Ridge Loop"
        const val RECORD_HIKE = "record_hike"

        @Volatile
        var libraryState: LibraryStorageState = LibraryStorageState.TEMPORARY
    }
}
