package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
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
import app.openhikes.core.location.TrackJournal
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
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
import javax.inject.Inject
import javax.inject.Singleton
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
 * A hike recorded on a launch that could not open the hike library, end to end: the recording
 * screen records, pauses and resumes as on any launch and says where the recording is kept; its
 * Stop and Save keep the hike rather than saving it into the stand-in; and the next launch that
 * opens the library adds it there once, with its name and its pause, without asking for a rating.
 *
 * The two launches share this test's process, so the library's [LibraryStorage] answers as each
 * launch's would: temporary for the first, on disk for the next. The recording engine's own tests
 * run each launch as a separate engine over the same journal.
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
    @RecordingJournalDir
    lateinit var journalDir: File

    @Before
    fun setUp() {
        libraryState = LibraryStorageState.TEMPORARY
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun aHikeRecordedWithoutTheLibraryIsAddedToItOnceByTheNextLaunchThatOpensIt() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS).performClick()

            startRecordingFromToolbar()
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
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(runBlocking { hikeRepository.hikes.first() }).isEmpty()
            assertThat(File(journalDir, TrackJournal.JOURNAL_FILE_NAME).exists()).isTrue()
        }

        libraryState = LibraryStorageState.DURABLE
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            // The launch's own recovery saves the kept hike, and lets its journal go once it has.
            composeRule.waitUntilMainLooperShows {
                !File(journalDir, TrackJournal.JOURNAL_FILE_NAME).exists() &&
                    recordingController.state.value.phase == RecordingPhase.IDLE
            }
            val saved = runBlocking { hikeRepository.hikes.first() }.single()
            assertThat(saved.displayTitle).isEqualTo(HIKE_NAME)
            assertThat(recordingController.state.value.keptRecording).isNull()
            val history = runBlocking {
                hikeRepository.computeLibraryHistory(clock.now().toEpochMilli(), ZoneOffset.UTC).getOrThrow()
            }
            assertThat(history.months.flatMap { month -> month.entries }.map { entry -> entry.key })
                .containsExactly("hike:${saved.id.value}")

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.hikeRow(saved.id.value)),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(saved.id.value)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN))
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("segments")
            // The pause is a break in the saved hike, as it is in any recording's.
            composeRule.onNodeWithTag(OpenHikesTestTags.hikeSegment(1)).performScrollTo()
            composeRule.onNodeWithTag(OpenHikesTestTags.hikeSegment(2)).performScrollTo()
            assertThat(reviewPrompt.asked).isEmpty()
        }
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

    private fun launchIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
        }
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
     * The library as both launches have it: in memory, as every journey's is, with the storage
     * state this test sets for the launch under way.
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

        @Volatile
        var libraryState: LibraryStorageState = LibraryStorageState.TEMPORARY
    }
}
