package app.openhikes

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.di.DatabaseModule
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.ui.testing.LibraryStorageTestTags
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
import javax.inject.Singleton
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A launch that could not open the hike library, through the app's own graph: My Hikes, a hike opened
 * from the Trail widget, and Settings each say that the saved hikes could not be opened, never that
 * there are none or that the hike is gone.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@UninstallModules(DatabaseModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class SavedHikesUnavailableJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun theSavedHikesAreCalledNeitherGoneNorNone() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            awaitTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS)
            composeRule.onNodeWithTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS).performClick()

            awaitTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_EMPTY_STATE).assertDoesNotExist()

            scenario.deliverNewIntentKeepingLaunchIntent(widgetIntent(HikeId("kept-hike")))
            awaitTag(OpenHikesTestTags.HIKE_DETAIL_BACK)
            awaitTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE)
            composeRule.onNodeWithText("This hike is no longer in your library.").assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()

            awaitTag(OpenHikesTestTags.SETTINGS_BUTTON)
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
            awaitTag(OpenHikesTestTags.SETTINGS_SCREEN)
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACKUP).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(
                hasText("backing up and restoring are off for now", substring = true),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY).assertIsNotEnabled()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY).assertIsNotEnabled()
        }
    }

    private fun awaitTag(tag: String) = composeRule.waitUntilExactlyOneExists(hasTestTag(tag), JOURNEY_WAIT_MILLIS)

    private fun launchIntent(): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
    }

    private fun widgetIntent(hikeId: HikeId): Intent = Intent(
        Intent.ACTION_VIEW,
        Uri.parse(TrailWidgetDeepLink.hikeUri(hikeId)),
        context,
        MainActivity::class.java
    )

    /** A library in memory, as every journey's is, that says this launch could not open the saved one. */
    @Module
    @InstallIn(SingletonComponent::class)
    object UnopenedLibraryModule {
        @Provides
        @Singleton
        fun provideDatabases(@ApplicationContext context: Context): OpenHikesDatabases =
            OpenHikesDatabases.inMemory(context)

        @Provides
        fun provideDatabase(databases: OpenHikesDatabases): OpenHikesDatabase = databases.portable

        @Provides
        fun provideLocalDatabase(databases: OpenHikesDatabases): OpenHikesLocalDatabase = databases.local

        @Provides
        fun provideLibraryStorage(): LibraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY }
    }
}
