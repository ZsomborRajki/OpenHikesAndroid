package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.di.DatabaseModule
import app.openhikes.core.location.RecordingController
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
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

    @Before
    fun setUp() {
        lookStarted = CompletableDeferred()
        lookMayEnd = CompletableDeferred()
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        lookMayEnd.complete(Unit)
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

    private fun assertSameWhileLookingAndAfter(assertHomeMap: () -> Unit) {
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_BUTTON), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilMainLooperShows { lookStarted.isCompleted }
            composeRule.waitForIdle()
            assertHomeMap()

            lookMayEnd.complete(Unit)
            composeRule.waitUntilMainLooperShows { recordingController.state.value.recoverySettled }
            composeRule.waitForIdle()
            assertHomeMap()
        }
    }

    private fun launchIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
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
        /** Done once the recorder has read its journal and waits to go on. */
        var lookStarted = CompletableDeferred<Unit>()

        /** Lets the recorder go on. */
        var lookMayEnd = CompletableDeferred<Unit>()
    }
}
